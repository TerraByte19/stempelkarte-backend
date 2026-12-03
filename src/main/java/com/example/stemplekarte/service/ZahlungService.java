package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;

/**
 * Zahlung per SEPA-Lastschrift ueber Stripe.
 *
 * <p>Der Laden richtet die Zahlung einmal auf der Bezahlseite von Stripe ein
 * (checkout). Danach bucht Stripe selbst ab und meldet jedes Ergebnis an
 * /api/stripe/webhook (ereignis). Stampit sieht nie eine IBAN.
 *
 * <p>Ohne STRIPE_SECRET_KEY ist alles aus. Mit einem Testschluessel bekommen
 * nur die Laeden aus STRIPE_TEST_SHOPS den Knopf - sonst wuerde ein echter
 * Laden seine IBAN in eine Testseite tippen.
 *
 * <p>Den Preis bestimmt immer der Server (service.Preis), nie der Browser.
 */
@Service
public class ZahlungService {

    private static final Logger log = LoggerFactory.getLogger(ZahlungService.class);

    static final String PRODUKT_ABO = "stampit_abo";
    static final String PRODUKT_FILIALE = "stampit_filiale";

    /** Stripe verlangt, dass ein Gratis-Zeitraum mindestens 48 Stunden laeuft. */
    private static final Duration TEST_MINDESTENS = Duration.ofHours(49);

    private static final DateTimeFormatter DATUM =
            DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.of("Europe/Berlin"));

    private final StripeApi api;
    private final ZahlungBuchung buchung;
    private final ShopRepository shops;
    private final EmailService mail;
    private final BetreiberHinweisService hinweise;
    private final ObjectMapper json;
    private final String webhookGeheimnis;
    private final String steuersatz;
    private final Set<String> testLaeden;
    private final String dashboardUrl;
    /**
     * Rueckkehr von Stripe (Bezahlseite, Kundenportal). Eigene Seite ohne
     * Login-Pflicht: Auf dem iPhone oeffnet Stripe ausserhalb der PWA, das
     * Fenster dort kennt den Login der App nicht.
     */
    private final String rueckkehrUrl;
    private final Set<String> produkteDa = ConcurrentHashMap.newKeySet();

    // Mails gehen nach der Antwort an Stripe raus. Tests setzen Runnable::run.
    private Executor nachher = aufgabe -> Thread.startVirtualThread(aufgabe);

    public ZahlungService(StripeApi api, ZahlungBuchung buchung, ShopRepository shops,
                          EmailService mail, BetreiberHinweisService hinweise, ObjectMapper json,
                          @Value("${stempelkarte.stripe.webhook-secret:}") String webhookGeheimnis,
                          @Value("${stempelkarte.stripe.tax-rate:}") String steuersatz,
                          @Value("${stempelkarte.stripe.test-shops:}") String testLaeden,
                          @Value("${FRONTEND_URL:https://stempelkarte-frontend.vercel.app}") String frontendUrl) {
        this.api = api;
        this.buchung = buchung;
        this.shops = shops;
        this.mail = mail;
        this.hinweise = hinweise;
        this.json = json;
        this.webhookGeheimnis = webhookGeheimnis == null ? "" : webhookGeheimnis.strip();
        this.steuersatz = steuersatz == null ? "" : steuersatz.strip();
        this.testLaeden = Arrays.stream((testLaeden == null ? "" : testLaeden).split(","))
                .map(String::strip).filter(s -> !s.isEmpty()).collect(Collectors.toUnmodifiableSet());
        // FRONTEND_URL kann eine Liste sein (CORS); die erste ist die App.
        String erste = frontendUrl.split(",")[0].strip();
        String app = erste.endsWith("/") ? erste.substring(0, erste.length() - 1) : erste;
        this.dashboardUrl = app + "/dashboard";
        this.rueckkehrUrl = app + "/zahlung/fertig";
    }

    void setNachher(Executor nachher) { this.nachher = nachher; }

    // ── Wer darf ────────────────────────────────────────────────────────

    /** Der Laden kann seine Zahlung selbst einrichten. */
    public boolean moeglich(Shop shop) {
        if (!api.bereit()) return false;
        if (!api.live() && !testLaeden.contains(shop.getId())) return false;
        Preis.Art art = Preis.fuer(shop).art();
        return art == Preis.Art.NORMAL || art == Preis.Art.FILIALEN;
    }

    // ── Bezahlseite ─────────────────────────────────────────────────────

    /** Legt die Bezahlseite bei Stripe an und gibt ihre Adresse zurueck. */
    public String checkout(Shop angemeldet, Preis.Zahlweise zahlweise) {
        return checkout(angemeldet, zahlweise, Instant.now());
    }

    String checkout(Shop angemeldet, Preis.Zahlweise zahlweise, Instant jetzt) {
        if (zahlweise == null) throw new IllegalArgumentException("Zahlweise fehlt");
        Shop shop = shops.findById(angemeldet.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Laden nicht gefunden"));
        if (!moeglich(shop)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Die Zahlung lässt sich für diesen Laden nicht online einrichten. Schreib uns bitte.");
        }
        if (shop.hatLaufendesAbo()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Die Zahlung ist schon eingerichtet. Ändern kannst du sie unter „Zahlung verwalten“.");
        }

        produkt(PRODUKT_ABO, "Stampit");
        int weitere = Preis.fuer(shop).art() == Preis.Art.FILIALEN ? Math.max(0, shop.getMaxOrte()) : 0;
        if (weitere > 0) produkt(PRODUKT_FILIALE, "Stampit weitere Filiale");

        String kunde = buchung.kunde(shop.getId());

        Map<String, String> f = new LinkedHashMap<>();
        f.put("mode", "subscription");
        f.put("customer", kunde);
        f.put("client_reference_id", shop.getId());
        f.put("payment_method_types[0]", "sepa_debit");
        f.put("locale", sprache(shop));
        f.put("success_url", rueckkehrUrl + "?ergebnis=ok");
        f.put("cancel_url", rueckkehrUrl + "?ergebnis=abbruch");
        // Rechnungsanschrift und USt-IdNr. fuer die Rechnung des Ladens.
        f.put("billing_address_collection", "required");
        f.put("tax_id_collection[enabled]", "true");
        f.put("customer_update[name]", "auto");
        f.put("customer_update[address]", "auto");
        f.put("metadata[shopId]", shop.getId());
        zeile(f, "line_items[0]", PRODUKT_ABO, Preis.GRUND_CENT, zahlweise, 1);
        if (weitere > 0) zeile(f, "line_items[1]", PRODUKT_FILIALE, Preis.FILIALE_CENT, zahlweise, weitere);
        f.put("subscription_data[metadata][shopId]", shop.getId());
        f.put("subscription_data[metadata][zahlweise]", zahlweise.name());
        if (!steuersatz.isEmpty()) f.put("subscription_data[default_tax_rates][0]", steuersatz);
        Instant start = ersteAbbuchung(shop);
        if (start != null && start.isAfter(jetzt.plus(TEST_MINDESTENS))) {
            f.put("subscription_data[trial_end]", Long.toString(start.getEpochSecond()));
        }

        JsonNode sitzung = api.post("/v1/checkout/sessions", f);
        String url = ZahlungBuchung.text(sitzung.path("url"));
        if (url == null) throw new StripeFehler(0, "keine_adresse", "Stripe hat keine Bezahlseite geliefert");
        log.info("[ZAHLUNG] Bezahlseite angelegt: laden={} zahlweise={} weitereFilialen={}",
                shop.getId(), zahlweise, weitere);
        return url;
    }

    /**
     * Bis hierhin ist schon bezahlt oder gratis: Ende der Testphase oder der
     * Tag nach "bezahlt bis". Null = sofort abbuchen.
     */
    static Instant ersteAbbuchung(Shop shop) {
        Instant start = shop.getTestBis();
        if (shop.getPaidUntil() != null) {
            Instant bezahlt = shop.getPaidUntil().plusDays(1).atStartOfDay(AboService.BERLIN).toInstant();
            if (start == null || bezahlt.isAfter(start)) start = bezahlt;
        }
        return start;
    }

    private static void zeile(Map<String, String> f, String vor, String produkt, int listenCent,
                              Preis.Zahlweise z, int anzahl) {
        f.put(vor + "[price_data][currency]", "eur");
        f.put(vor + "[price_data][product]", produkt);
        f.put(vor + "[price_data][unit_amount]", Integer.toString(Preis.zeitraumCent(listenCent, z)));
        f.put(vor + "[price_data][recurring][interval]", z == Preis.Zahlweise.MONAT ? "month" : "year");
        f.put(vor + "[price_data][recurring][interval_count]", z == Preis.Zahlweise.ZWEI_JAHRE ? "2" : "1");
        f.put(vor + "[quantity]", Integer.toString(anzahl));
    }

    /** Unsere zwei Produkte mit fester Kennung, beim ersten Gebrauch angelegt. */
    private void produkt(String id, String name) {
        if (produkteDa.contains(id)) return;
        try {
            api.get("/v1/products/" + id);
        } catch (StripeFehler e) {
            if (!e.nichtGefunden()) throw e;
            Map<String, String> f = new LinkedHashMap<>();
            f.put("id", id);
            f.put("name", name);
            try {
                api.post("/v1/products", f);
            } catch (StripeFehler doppelt) {
                // Ein zweiter Aufruf war schneller: das Produkt gibt es jetzt.
                if (!"resource_already_exists".equals(doppelt.getCode())) throw doppelt;
            }
        }
        produkteDa.add(id);
    }

    /** Stripe kennt kein Arabisch auf der Bezahlseite; dann waehlt der Browser. */
    private static String sprache(Shop shop) {
        String s = shop.getLanguageOrDefault();
        return "de".equals(s) || "en".equals(s) || "tr".equals(s) ? s : "auto";
    }

    // ── Kundenportal ────────────────────────────────────────────────────

    /** IBAN aendern, Rechnungen ansehen, kuendigen - auf der Seite von Stripe. */
    public String portal(Shop angemeldet) {
        Shop shop = shops.findById(angemeldet.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Laden nicht gefunden"));
        if (!api.bereit() || shop.getStripeCustomerId() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Für diesen Laden ist keine Zahlung eingerichtet.");
        }
        Map<String, String> f = new LinkedHashMap<>();
        f.put("customer", shop.getStripeCustomerId());
        f.put("return_url", rueckkehrUrl + "?ergebnis=portal");
        String url = ZahlungBuchung.text(api.post("/v1/billing_portal/sessions", f).path("url"));
        if (url == null) throw new StripeFehler(0, "keine_adresse", "Stripe hat kein Kundenportal geliefert");
        return url;
    }

    // ── Rechnungen ──────────────────────────────────────────────────────

    /** Eine Rechnung von Stripe, so schlank wie die App sie braucht. */
    public record Rechnung(String nummer, String datum, long betragCent, String waehrung,
                           String status, String pdfUrl, String ansehenUrl) {}

    /** So viele Rechnungen holt die App (2 Jahre monatlich). */
    static final int RECHNUNGEN_MAX = 24;

    /**
     * Die letzten Rechnungen des Ladens bei Stripe, neueste zuerst. Leer, wenn
     * Stripe aus ist oder der Laden nie eine Zahlung eingerichtet hat.
     * Entwuerfe zeigt Stripe dem Laden nicht, die App auch nicht.
     */
    public List<Rechnung> rechnungen(Shop angemeldet) {
        Shop shop = shops.findById(angemeldet.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Laden nicht gefunden"));
        String kunde = shop.getStripeCustomerId();
        // Die Kennung geht in die Adresse: nur, was wie eine Kennung von Stripe aussieht.
        if (!api.bereit() || kunde == null || !kunde.matches("[A-Za-z0-9_]+")) return List.of();
        JsonNode antwort;
        try {
            antwort = api.get("/v1/invoices?customer=" + kunde + "&limit=" + RECHNUNGEN_MAX);
        } catch (StripeFehler e) {
            if (e.nichtGefunden() || "resource_missing".equals(e.getCode())) {
                // Kunde bei Stripe geloescht (oder anderer Modus): nichts zu zeigen.
                log.warn("[ZAHLUNG] Rechnungen: Kunde bei Stripe unbekannt: laden={} kunde={}", shop.getId(), kunde);
                return List.of();
            }
            log.warn("[ZAHLUNG] Rechnungen nicht geladen: laden={} status={} code={} meldung={}",
                    shop.getId(), e.getStatus(), e.getCode(), e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Die Rechnungen lassen sich gerade nicht laden. Bitte versuch es später nochmal.");
        }
        List<Rechnung> liste = new java.util.ArrayList<>();
        for (JsonNode r : antwort.path("data")) {
            String status = ZahlungBuchung.text(r.path("status"));
            if (status == null || "draft".equals(status)) continue;
            String datum = r.path("created").canConvertToLong()
                    ? Instant.ofEpochSecond(r.path("created").asLong()).atZone(AboService.BERLIN).toLocalDate().toString()
                    : null;
            liste.add(new Rechnung(
                    ZahlungBuchung.text(r.path("number")),
                    datum,
                    r.path("total").asLong(0),
                    ZahlungBuchung.text(r.path("currency")),
                    status,
                    ZahlungBuchung.text(r.path("invoice_pdf")),
                    ZahlungBuchung.text(r.path("hosted_invoice_url"))));
        }
        return liste;
    }

    // ── Filialen ────────────────────────────────────────────────────────

    /**
     * Der Admin hat die Zahl der Filialen geaendert: Anzahl im Abo nachziehen.
     * Gibt einen Hinweis fuer das Admin-Panel zurueck, null = nichts zu sagen.
     * Wirft nie - die Aenderung im Admin-Panel soll an Stripe nicht scheitern.
     */
    public String filialenNachziehen(Shop shop) {
        if (!api.bereit() || !shop.hatLaufendesAbo()) return null;
        Preis.Art art = Preis.fuer(shop).art();
        if (art != Preis.Art.NORMAL && art != Preis.Art.FILIALEN) {
            return "Der Laden zahlt per Stripe. Der Preis ist jetzt auf Anfrage oder fest: "
                    + "bitte das Abo in Stripe von Hand anpassen.";
        }
        int weitere = art == Preis.Art.FILIALEN ? Math.max(0, shop.getMaxOrte()) : 0;
        Preis.Zahlweise z = Preis.Zahlweise.von(shop.getZahlweise());
        if (z == null) z = Preis.Zahlweise.MONAT;
        try {
            JsonNode abo = api.get("/v1/subscriptions/" + shop.getStripeSubscriptionId());
            String zeileId = null;
            for (JsonNode zeile : abo.path("items").path("data")) {
                if (PRODUKT_FILIALE.equals(ZahlungBuchung.kennung(zeile.path("price").path("product")))) {
                    zeileId = ZahlungBuchung.text(zeile.path("id"));
                }
            }
            if (weitere > 0 && zeileId != null) {
                Map<String, String> f = new LinkedHashMap<>();
                f.put("quantity", Integer.toString(weitere));
                api.post("/v1/subscription_items/" + zeileId, f);
            } else if (weitere > 0) {
                produkt(PRODUKT_FILIALE, "Stampit weitere Filiale");
                Map<String, String> f = new LinkedHashMap<>();
                f.put("subscription", shop.getStripeSubscriptionId());
                f.put("price_data[currency]", "eur");
                f.put("price_data[product]", PRODUKT_FILIALE);
                f.put("price_data[unit_amount]", Integer.toString(Preis.zeitraumCent(Preis.FILIALE_CENT, z)));
                f.put("price_data[recurring][interval]", z == Preis.Zahlweise.MONAT ? "month" : "year");
                f.put("price_data[recurring][interval_count]", z == Preis.Zahlweise.ZWEI_JAHRE ? "2" : "1");
                f.put("quantity", Integer.toString(weitere));
                api.post("/v1/subscription_items", f);
            } else if (zeileId != null) {
                api.delete("/v1/subscription_items/" + zeileId);
            } else {
                return null;
            }
            log.info("[ZAHLUNG] Filialen im Abo nachgezogen: laden={} weitere={}", shop.getId(), weitere);
            return "Das Abo bei Stripe ist angepasst. Der Unterschied steht auf der nächsten Rechnung.";
        } catch (StripeFehler e) {
            log.warn("[ZAHLUNG] Filialen nachziehen fehlgeschlagen: laden={} fehler={}", shop.getId(), e.getMessage());
            return "Stripe hat die Änderung nicht angenommen. Bitte das Abo in Stripe von Hand anpassen.";
        }
    }

    // ── Meldungen von Stripe ────────────────────────────────────────────

    /**
     * Eine Meldung von Stripe verarbeiten. text ist der unveraenderte Inhalt
     * der Anfrage; die Signatur wird ueber genau diese Bytes geprueft.
     */
    public void ereignis(byte[] text, String signatur) {
        ereignis(text, signatur, Instant.now());
    }

    void ereignis(byte[] text, String signatur, Instant jetzt) {
        if (webhookGeheimnis.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Stripe ist nicht eingerichtet");
        }
        if (!StripeSignatur.gueltig(text, signatur, webhookGeheimnis, jetzt.getEpochSecond())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ungültige Signatur");
        }
        JsonNode e;
        try {
            e = json.readTree(text);
        } catch (java.io.IOException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ungültige Meldung");
        }
        String id = ZahlungBuchung.text(e.path("id"));
        String typ = ZahlungBuchung.text(e.path("type"));
        JsonNode obj = e.path("data").path("object");
        if (typ == null) return;

        List<ZahlungBuchung.Nachricht> nachrichten;
        try {
            nachrichten = switch (typ) {
                case "checkout.session.completed" -> {
                    String aboId = ZahlungBuchung.kennung(obj.path("subscription"));
                    if (aboId == null) yield List.of();
                    String shopId = ZahlungBuchung.text(obj.path("client_reference_id"));
                    if (shopId == null) shopId = ZahlungBuchung.text(obj.path("metadata").path("shopId"));
                    yield buchung.aboStand(id, typ, new ZahlungBuchung.Hinweis(shopId, aboId,
                            ZahlungBuchung.kennung(obj.path("customer"))), jetzt);
                }
                case "customer.subscription.created", "customer.subscription.updated",
                     "customer.subscription.deleted" -> {
                    String aboId = ZahlungBuchung.text(obj.path("id"));
                    if (aboId == null) yield List.of();
                    yield buchung.aboStand(id, typ, new ZahlungBuchung.Hinweis(
                            ZahlungBuchung.text(obj.path("metadata").path("shopId")), aboId,
                            ZahlungBuchung.kennung(obj.path("customer"))), jetzt);
                }
                case "invoice.paid" -> {
                    String aboId = ZahlungBuchung.aboDerRechnung(obj);
                    if (aboId == null) yield List.of();
                    yield buchung.bezahlt(id, typ, new ZahlungBuchung.Hinweis(null, aboId,
                            ZahlungBuchung.kennung(obj.path("customer"))), ZahlungBuchung.text(obj.path("id")), jetzt);
                }
                case "invoice.payment_failed" -> {
                    String aboId = ZahlungBuchung.aboDerRechnung(obj);
                    if (aboId == null) yield List.of();
                    yield buchung.fehlgeschlagen(id, typ, new ZahlungBuchung.Hinweis(null, aboId,
                            ZahlungBuchung.kennung(obj.path("customer"))), ZahlungBuchung.text(obj.path("id")), jetzt);
                }
                case "charge.dispute.created" -> {
                    String abbuchung = ZahlungBuchung.kennung(obj.path("charge"));
                    if (abbuchung == null) yield List.of();
                    String kunde = ZahlungBuchung.kennung(api.get("/v1/charges/" + abbuchung).path("customer"));
                    yield buchung.zurueckgeholt(id, typ, kunde, jetzt);
                }
                default -> List.of();
            };
        } catch (StripeFehler ex) {
            // Gehoert nicht zu uns (z. B. geloeschtes Testobjekt): nicht endlos wiederholen lassen.
            if (ex.nichtGefunden()) {
                log.warn("[ZAHLUNG] Ereignis {} verweist auf etwas, das es bei Stripe nicht gibt", id);
                return;
            }
            throw ex;
        }
        for (ZahlungBuchung.Nachricht n : nachrichten) {
            nachher.execute(() -> schicken(n));
        }
    }

    private void schicken(ZahlungBuchung.Nachricht n) {
        try {
            String frist = n.gesperrtAb() == null ? "" : DATUM.format(n.gesperrtAb());
            String naechste = n.naechsteAbbuchung() == null ? "" : DATUM.format(n.naechsteAbbuchung());
            switch (n.art()) {
                case EINGERICHTET -> mail.sendZahlungMail(n.email(), n.name(),
                        "trialing".equals(n.stripeStatus())
                                ? EmailService.ZahlungMail.EINGERICHTET_SPAETER
                                : EmailService.ZahlungMail.EINGERICHTET_SOFORT,
                        naechste, dashboardUrl);
                // Erst der Hinweis (wirft nie), dann die Mail an den Laden.
                case FEHLGESCHLAGEN -> {
                    hinweis(n, "Abbuchung fehlgeschlagen: " + n.name(),
                            "Bei " + n.name() + " (" + n.shopId() + ") ist eine Abbuchung fehlgeschlagen. "
                                    + "Der Laden hat eine Mail bekommen. Gesperrt wird am " + frist + ".");
                    mail.sendZahlungMail(n.email(), n.name(), EmailService.ZahlungMail.FEHLGESCHLAGEN, frist, dashboardUrl);
                }
                case ZURUECKGEHOLT -> {
                    hinweis(n, "Lastschrift zurückgeholt: " + n.name(),
                            n.name() + " (" + n.shopId() + ") hat eine Lastschrift bei der Bank zurückgeholt. "
                                    + "Gesperrt wird am " + frist + ". Bitte in Stripe prüfen: zahlt der Laden "
                                    + "im nächsten Monat wieder, wird die Frist automatisch gelöscht.");
                    mail.sendZahlungMail(n.email(), n.name(), EmailService.ZahlungMail.ZURUECKGEHOLT, frist, dashboardUrl);
                }
                case BEENDET -> hinweis(n, "Abo beendet: " + n.name(),
                        "Das Abo von " + n.name() + " (" + n.shopId() + ") ist bei Stripe beendet. "
                                + "Gesperrt wird am " + frist + ".");
            }
        } catch (RuntimeException e) {
            log.warn("[ZAHLUNG] Mail '{}' an Laden {} nicht verschickt: {}", n.art(), n.shopId(), e.getMessage());
        }
    }

    private void hinweis(ZahlungBuchung.Nachricht n, String betreff, String text) {
        hinweise.melden(n.art().name(), n.shopId(), n.name(), betreff, text);
    }
}
