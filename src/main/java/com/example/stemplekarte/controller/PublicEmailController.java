package com.example.stemplekarte.controller;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.EmailService;
import com.example.stemplekarte.service.Geld;
import com.example.stemplekarte.service.GuthabenService;
import com.example.stemplekarte.service.OrteService;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.net.URI;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Öffentliche Endpunkte für Links aus E-Mails (Kunde klickt im Mail-Programm).
 * Liefern kleine HTML-Seiten zurück — kein Login nötig.
 *
 * WICHTIG: /mail/** muss in der SecurityConfig mit permitAll() freigegeben werden:
 *   .requestMatchers("/mail/**").permitAll()
 */
@Tag(name = "Mail-Links", description = "Bestätigen, Löschen, Abmelden per E-Mail-Link")
@Controller
@RequestMapping("/mail")
public class PublicEmailController {

    private final CustomerRepository customerRepository;
    private final CustomerCardRepository customerCardRepository;
    private final CustomerService customerService;
    private final EmailService emailService;

    // Wer loescht, verliert auch sein Guthaben. Optional: Tests ohne Guthaben bauen den Controller von Hand.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private GuthabenService guthaben;

    public PublicEmailController(CustomerRepository customerRepository,
                                 CustomerCardRepository customerCardRepository,
                                 CustomerService customerService,
                                 EmailService emailService) {
        this.customerRepository = customerRepository;
        this.customerCardRepository = customerCardRepository;
        this.customerService = customerService;
        this.emailService = emailService;
    }

    // ── 1. E-Mail bestätigen (Double-Opt-In) ─────────────────────────────
    // Wenn customerId + cardId mitgegeben werden (kommt aus der
    // Bestätigungs-Mail), wird direkt zur Stempelkarte (Apple/Google
    // Wallet Buttons) weitergeleitet — der Link "bringt die Karte aufs Handy".
    @GetMapping("/confirm")
    public ResponseEntity<String> confirm(@RequestParam String token,
                                          @RequestParam(value = "customerId", required = false) String customerId,
                                          @RequestParam(value = "cardId", required = false) String cardId) {
        java.util.Optional<Customer> kunde = customerRepository.findByConfirmToken(token);
        kunde.ifPresent(c -> {
            c.confirmEmail();
            customerRepository.save(c);
        });
        String lang = Texts.sprache(kunde.orElse(null), null);

        if (customerId != null && !customerId.isBlank() && cardId != null && !cardId.isBlank()) {
            return ResponseEntity.status(302)
                    .location(URI.create("/karte/" + customerId + "/" + cardId))
                    .body("");
        }

        return page(lang, "✅", Texts.t(lang, "page.confirmed_title"), Texts.t(lang, "page.confirmed_text"));
    }

    // ── 2. Löschung anfordern (Schritt 1: löst die Sicherheits-Mail aus) ──
    /**
     * Der Link unten in jeder Mail zeigt nur einen Knopf. Frueher schickte schon
     * das Oeffnen die Mail - auch wenn nur ein Mail-Programm den Link vorab
     * pruefte, und jedes Mal wurde der Link davor ungueltig.
     *
     * s = Laden, aus dessen Mail der Link stammt. Aeltere Mails haben ihn nicht.
     */
    @GetMapping("/delete-request")
    public ResponseEntity<String> deleteRequest(@RequestParam("c") String customerId,
                                                @RequestParam(value = "s", required = false) String shopId) {
        String lang = Texts.sprache(customerRepository.findById(customerId).orElse(null), null);
        String knopf = "<form method=\"post\" action=\"/mail/delete-request\" style=\"margin:24px 0 0\">"
                + "<input type=\"hidden\" name=\"c\" value=\"" + attr(customerId) + "\">"
                + (shopId == null ? "" : "<input type=\"hidden\" name=\"s\" value=\"" + attr(shopId) + "\">")
                + absenden(Texts.t(lang, "page.delete_request_button"), "#1a1a1a") + "</form>";
        return page(lang, "🗑️", Texts.t(lang, "page.delete_request_title"),
                Texts.t(lang, "page.delete_request_text"), knopf);
    }

    @PostMapping("/delete-request")
    public ResponseEntity<String> deleteAnfordern(@RequestParam("c") String customerId,
                                                @RequestParam(value = "s", required = false) String shopId) {
        java.util.Optional<Customer> kunde = customerRepository.findById(customerId);
        kunde.ifPresent(c -> {
            // Nur ein Laden, bei dem der Kunde wirklich eine Karte hat, kommt
            // in die Mail: s steht in der Adresse und laesst sich aendern.
            boolean bekannt = laeden(c).stream().anyMatch(l -> l.getId().equals(shopId));
            String laden = bekannt ? shopId : null;
            c.startDeletion(laden);
            customerRepository.save(c);
            // Diese Seite antwortet jedem gleich und nennt deshalb keinen Betrag, die Mail schon:
            // je Laden, denn was geloescht wird, waehlt der Kunde erst danach.
            String sprache = Texts.sprache(c, null);
            String warnung = laeden(c).stream().filter(l -> guthaben(c, l.getId()) > 0)
                    .map(l -> Texts.t(sprache, "guthaben.delete_shop", name(l), betrag(sprache, guthaben(c, l.getId()))))
                    .collect(Collectors.joining("<br>"));
            if (warnung.isEmpty()) emailService.sendDeletionMail(c, laden);
            else emailService.sendDeletionMail(c, laden, warnung);
        });
        // Immer dieselbe Antwort — verrät nicht, ob das Konto existiert
        String lang = Texts.sprache(kunde.orElse(null), null);
        return page(lang, "📧", Texts.t(lang, "page.delete_sent_title"), Texts.t(lang, "page.delete_sent_text"));
    }

    // ── 3. Auswählen, was gelöscht wird (Schritt 2) ──────────────────────
    /**
     * Der Link aus der Sicherheits-Mail zeigt nur die Auswahl, geloescht wird
     * erst ueber einen Knopf (POST). Frueher loeschte schon das Oeffnen alles -
     * auch, wenn nur ein Mail-Programm den Link vorab pruefte.
     *
     * Mit bekanntem Laden: ein Knopf fuer diesen Laden, einer fuer alle. Der
     * Laden haengt am Link selbst (Customer.deleteTokenShopId), ein anderes s in
     * der Adresse aendert nichts. Alte Links nennen keinen Laden: dann steht
     * jeder Laden des Kunden einzeln da. Geraten wird nicht.
     *
     * Der Link gilt 7 Tage und loescht nur einmal (Customer.loeschLinkVerbraucht).
     * l = Sprache: nach dem Loeschen ist der Kunde nicht mehr zu finden, die
     * Seite soll ihn trotzdem in seiner Sprache ansprechen.
     */
    @GetMapping("/delete-confirm")
    public ResponseEntity<String> deleteConfirm(@RequestParam String token,
                                                @RequestParam(value = "s", required = false) String shopId,
                                                @RequestParam(value = "l", required = false) String sprache) {
        return customerRepository.findByDeleteToken(token)
                .map(c -> c.loeschLinkAbgelaufen(Instant.now()) ? loeschLinkAbgelaufen(c) : auswahl(c, token, shopId))
                .orElseGet(() -> loeschLinkUngueltig(sprache));
    }

    /** umfang: "laden" (dann mit s) oder "alle". Alles andere loescht nichts und zeigt wieder die Auswahl. */
    @PostMapping("/delete-confirm")
    public ResponseEntity<String> deleteAusgewaehltes(@RequestParam String token,
                                                      @RequestParam(value = "umfang", required = false) String umfang,
                                                      @RequestParam(value = "s", required = false) String shopId,
                                                      @RequestParam(value = "l", required = false) String sprache) {
        Customer c = customerRepository.findByDeleteToken(token).orElse(null);
        if (c == null) return loeschLinkUngueltig(sprache);
        if (c.loeschLinkAbgelaufen(Instant.now())) return loeschLinkAbgelaufen(c);
        String lang = Texts.sprache(c, null);

        // Geloescht wird erst nach einer zweiten Pruefung mit Zeilensperre
        // (loeschLinkEinloesen): beim Doppeltipp kommt nur einer durch.
        if ("alle".equals(umfang)) {
            return customerService.loeschLinkEinloesen(token, null).isPresent()
                    ? allesGeloescht(lang) : loeschLinkUngueltig(lang);
        }
        if ("laden".equals(umfang)) {
            Shop laden = laeden(c).stream().filter(l -> l.getId().equals(shopId)).findFirst().orElse(null);
            if (laden != null) {
                CustomerService.LadenLoeschErgebnis ergebnis =
                        customerService.loeschLinkEinloesen(token, shopId).orElse(null);
                if (ergebnis == null) return loeschLinkUngueltig(lang);
                if (ergebnis == CustomerService.LadenLoeschErgebnis.ALLES) return allesGeloescht(lang);
                if (ergebnis == CustomerService.LadenLoeschErgebnis.NICHTS) return auswahl(c, token, null);
                return page(lang, "🗑️", Texts.t(lang, "page.deleted_shop_title"),
                        Texts.t(lang, "page.deleted_shop_text", name(laden)));
            }
        }
        return auswahl(c, token, null);
    }

    private ResponseEntity<String> allesGeloescht(String lang) {
        return page(lang, "🗑️", Texts.t(lang, "page.deleted_title"), Texts.t(lang, "page.deleted_text"));
    }

    /**
     * Link schon benutzt, ersetzt oder nie echt. Hier landet auch, wer doppelt
     * getippt oder nach dem Loeschen neu geladen hat - deshalb kein Fehlerton.
     */
    private ResponseEntity<String> loeschLinkUngueltig(String sprache) {
        String lang = Texts.norm(sprache);
        return page(lang, "ℹ️", Texts.t(lang, "page.delete_invalid_title"),
                Texts.t(lang, "page.delete_invalid_text") + neuerLink(lang));
    }

    private ResponseEntity<String> loeschLinkAbgelaufen(Customer c) {
        String lang = Texts.sprache(c, null);
        return page(lang, "ℹ️", Texts.t(lang, "page.delete_expired_title"),
                Texts.t(lang, "page.delete_expired_text") + neuerLink(lang));
    }

    /** Der Link steht unten in jeder Mail eines Ladens an den Kunden (delete-request). */
    private String neuerLink(String lang) {
        return "<br><br>" + Texts.t(lang, "page.delete_new_link", Texts.t(lang, "mail.footer_delete"));
    }

    private ResponseEntity<String> auswahl(Customer c, String token, String shopId) {
        String lang = Texts.sprache(c, null);
        List<Shop> alle = laeden(c);
        String gebunden = c.getDeleteTokenShopId();
        String gesucht = gebunden != null ? gebunden : shopId;
        List<Shop> gemeint = alle.stream().filter(l -> l.getId().equals(gesucht)).toList();
        // Alter Link ohne Laden: alle zeigen. Ein Link fuer einen Laden, bei dem
        // der Kunde nichts mehr hat, loescht einzeln nichts: nur "alle" bleibt.
        if (gemeint.isEmpty() && gebunden == null) gemeint = alle;
        boolean einziger = alle.size() == 1;

        StringBuilder html = new StringBuilder();
        for (Shop laden : gemeint) {
            String text = Texts.t(lang, "page.delete_shop_text", name(laden))
                    + (OrteService.kette(laden) ? " " + Texts.t(lang, "page.delete_shop_chain") : "")
                    + " " + Texts.t(lang, einziger ? "page.delete_shop_last" : "page.delete_shop_others")
                    + warnung(lang, guthaben(c, laden.getId()), "guthaben.delete_shop", name(laden));
            html.append(loeschKnopf(token, lang, "laden", laden.getId(), text,
                    Texts.t(lang, "page.delete_shop_button", name(laden))));
        }
        if (alle.isEmpty()) {
            html.append(loeschKnopf(token, lang, "alle", null, Texts.t(lang, "page.delete_person_text")
                            + warnung(lang, guthaben(c, null), "guthaben.delete_all"),
                    Texts.t(lang, "page.delete_person_button")));
        } else if (!einziger || gemeint.isEmpty()) {
            // Bei nur einem Laden waere der zweite Knopf dasselbe wie der erste.
            String namen = alle.stream().map(this::name).collect(Collectors.joining(", "));
            html.append(loeschKnopf(token, lang, "alle", null, Texts.t(lang, "page.delete_all_text", namen)
                            + warnung(lang, guthaben(c, null), "guthaben.delete_all"),
                    Texts.t(lang, "page.delete_all_button")));
        }
        return page(lang, "🗑️", Texts.t(lang, "page.delete_choice_title"),
                Texts.t(lang, "page.delete_choice_final"), html.toString());
    }

    /** Guthaben des Kunden in Cent, shopId null = bei allen Laeden. */
    private long guthaben(Customer c, String shopId) {
        return guthaben == null ? 0 : guthaben.guthabenVonKunde(c.getId(), shopId);
    }

    /** Direkt ueber dem Loesch-Knopf: wie viel Geld dabei verloren geht. Leer ohne Guthaben. */
    private static String warnung(String lang, long cents, String schluessel, String... davor) {
        if (cents <= 0) return "";
        Object[] werte = java.util.Arrays.copyOf(davor, davor.length + 1, Object[].class);
        werte[davor.length] = betrag(lang, cents);
        return "</p><p style=\"font-size:15px;font-weight:600;color:#8c1d13;background:#fdecea;border-radius:10px;"
                + "padding:12px 14px;line-height:1.5;margin:0 0 12px\">" + Texts.t(lang, schluessel, werte);
    }

    private static String betrag(String lang, long cents) {
        return "<bdi dir=\"ltr\">" + Geld.text(lang, cents) + "</bdi>";
    }

    /** Laeden, bei denen der Kunde eine Karte hat (auch eine abgeschaltete), jeder einmal, nach Name. */
    private List<Shop> laeden(Customer c) {
        Map<String, Shop> je = new LinkedHashMap<>();
        for (CustomerCard cc : customerCardRepository.findByCustomer_Id(c.getId())) {
            Shop l = cc.getCard().getShop();
            je.putIfAbsent(l.getId(), l);
        }
        return je.values().stream()
                .sorted(Comparator.comparing(l -> l.getName() == null ? "" : l.getName(), String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    /** bdi: ein lateinischer Name bringt den arabischen Satz sonst durcheinander. */
    private String name(Shop laden) {
        return "<bdi>" + esc(laden.getName()) + "</bdi>";
    }

    private String loeschKnopf(String token, String lang, String umfang, String shopId, String text, String knopf) {
        return "<form method=\"post\" action=\"/mail/delete-confirm\" style=\"margin:24px 0 0;padding-top:20px;"
                + "border-top:1px solid #eee\">"
                + "<input type=\"hidden\" name=\"token\" value=\"" + attr(token) + "\">"
                + "<input type=\"hidden\" name=\"l\" value=\"" + lang + "\">"
                + "<input type=\"hidden\" name=\"umfang\" value=\"" + umfang + "\">"
                + (shopId == null ? "" : "<input type=\"hidden\" name=\"s\" value=\"" + attr(shopId) + "\">")
                + "<p style=\"font-size:14px;color:#444;line-height:1.5;margin:0 0 12px\">" + text + "</p>"
                + absenden(knopf, "#c0392b") + "</form>";
    }

    private String absenden(String knopf, String farbe) {
        return "<button type=\"submit\" style=\"width:100%;min-height:44px;padding:12px 16px;border:0;border-radius:10px;"
                + "background:" + farbe + ";color:#fff;font-size:15px;font-weight:600;cursor:pointer;overflow-wrap:anywhere\">"
                + knopf + "</button>";
    }

    // ── 4. Vom Newsletter eines Ladens abmelden ──────────────────────────
    // GET: Link in der Mail. POST: Ein-Klick-Abmeldung des Mailanbieters
    // (Kopf List-Unsubscribe-Post, RFC 8058, EmailService#abmeldeKoepfe) -
    // dieselbe Adresse, cc und t stehen in der URL, ohne Rueckfrage.
    @RequestMapping(value = "/unsubscribe", method = {
            org.springframework.web.bind.annotation.RequestMethod.GET,
            org.springframework.web.bind.annotation.RequestMethod.POST})
    public ResponseEntity<String> unsubscribe(@RequestParam("cc") String customerCardId,
                                              @RequestParam("t") String authToken) {
        return customerCardRepository.findById(customerCardId)
                .filter(cc -> cc.getAuthToken().equals(authToken))
                .map(cc -> {
                    // Abmelden gilt fuer den LADEN, nicht fuer eine einzelne Karte.
                    // Wer zwei Karten desselben Ladens hat, bekaeme sonst weiter
                    // Post - obwohl auf dieser Seite das Gegenteil steht.
                    String shopId = cc.getCard().getShop().getId();
                    customerCardRepository.findByCustomer_Id(cc.getCustomer().getId()).stream()
                            .filter(k -> k.getCard().getShop().getId().equals(shopId))
                            .filter(CustomerCard::isMarketingConsent)
                            .forEach(k -> {
                                k.revokeMarketingConsent();
                                customerCardRepository.save(k);
                            });
                    String lang = Texts.sprache(cc.getCustomer(), cc.getCard().getShop());
                    return page(lang, "✅", Texts.t(lang, "page.unsub_title"),
                            Texts.t(lang, "page.unsub_text", esc(cc.getCard().getShop().getName())));
                })
                .orElseGet(() -> page(Texts.STANDARD, "⚠️", Texts.t(Texts.STANDARD, "page.invalid_title"),
                        Texts.t(Texts.STANDARD, "page.unsub_invalid_text")));
    }

    // ── kleine HTML-Antwortseite ─────────────────────────────────────────
    private ResponseEntity<String> page(String lang, String icon, String title, String text) {
        return page(lang, icon, title, text, "");
    }

    /** mehr: fertiges HTML unter dem Text (Knoepfe), alles darin ist schon entschaerft. */
    private ResponseEntity<String> page(String lang, String icon, String title, String text, String mehr) {
        String html = "<!doctype html><html" + Texts.htmlAttrs(lang) + "><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>" + esc(title) + " – Stampit</title></head>"
                + "<body style=\"margin:0;min-height:100vh;display:flex;align-items:center;"
                + "justify-content:center;background:#f5f5f7;font-family:-apple-system,Segoe UI,sans-serif\">"
                + "<div style=\"background:white;border-radius:16px;padding:40px;max-width:380px;"
                + "text-align:center;box-shadow:0 4px 24px rgba(0,0,0,0.08);margin:16px\">"
                + "<div style=\"font-size:48px;margin-bottom:12px\">" + icon + "</div>"
                + "<h1 style=\"font-size:22px;margin:0 0 8px;color:#1a1a1a\">" + esc(title) + "</h1>"
                + "<p style=\"font-size:14px;color:#666;line-height:1.5;margin:0\">" + text + "</p>"
                + mehr
                + "</div></body></html>";
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(html);
    }

    private String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private String attr(String s) {
        return esc(s).replace("\"", "&quot;");
    }
}