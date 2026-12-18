package com.example.stemplekarte.controller;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.config.KundenLink;
import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.ScanResult;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.ShopOrtRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.service.AnzeigeStempelMeldung;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.KioskService;
import com.example.stemplekarte.service.KundenCookie;
import com.example.stemplekarte.service.QrPayload;
import com.example.stemplekarte.service.ScanNachrichten;
import com.example.stemplekarte.service.SelbstScanCode;
import com.example.stemplekarte.wallet.WalletNotifier;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Selbst-Scan (Spec docs/specs/2026-12-17-selbst-scan-design.md): Das
 * Scan-Display im Laden (Rolle ANZEIGE, AnzeigeController) zeigt einen
 * wechselnden QR-Code. Die Handy-Kamera oeffnet {@code /s/<code>}, hier
 * faellt der Stempel.
 *
 * <p>Wie der NFC-Weg (NfcController): der Kunde weist sich mit dem signierten
 * Cookie aus. Anders als dort traegt die Adresse keinen festen Schluessel,
 * sondern einen Code, der nach spaetestens 120 Sekunden wertlos ist. Die
 * Regeln sind die des Tablets (KioskService: nur Stempelkarten, kein offenes
 * Willkommensgeschenk, keine volle Karte - ausser mit dem Schalter "Darf
 * Prämien einlösen", dann loest der Scan ein -, Sperrzeit des Ladens) plus die
 * Sperren des NFC-Wegs (StempelSperren). Die Filiale kommt aus dem Zugang.
 *
 * <p>Bekanntes Restrisiko (Spec): wer den Link im Laden weiterschickt,
 * ermoeglicht anderen bis zu 2 Minuten lang einen Stempel, hoechstens einen
 * je Sperrzeit.
 */
@RestController
public class SelbstScanController {

    private static final Logger log = LoggerFactory.getLogger(SelbstScanController.class);
    private static final String QUELLE = "SELBSTSCAN";
    /** ScanLog.staffLabel hat 100 Zeichen. */
    private static final int PROTOKOLL_MAX = 100;

    private final CardRepository cardRepo;
    private final StaffTokenRepository staffTokens;
    private final CustomerService customerService;
    private final KioskService kioskService;
    private final WalletNotifier notifier;
    private final AppProperties props;
    private final ShopOrtRepository orte;
    private final AnzeigeStempelMeldung meldung;
    private final WalletKnopf walletKnopf;

    public SelbstScanController(CardRepository cardRepo, StaffTokenRepository staffTokens,
                                CustomerService customerService, KioskService kioskService,
                                WalletNotifier notifier, AppProperties props, ShopOrtRepository orte,
                                AnzeigeStempelMeldung meldung, WalletKnopf walletKnopf) {
        this.cardRepo = cardRepo;
        this.staffTokens = staffTokens;
        this.customerService = customerService;
        this.kioskService = kioskService;
        this.notifier = notifier;
        this.props = props;
        this.orte = orte;
        this.meldung = meldung;
        this.walletKnopf = walletKnopf;
    }

    // /S/: der kurze Code steht in einer Adresse ganz in Grossbuchstaben
    // (KundenLink.selbstScanKurz), damit der QR im Alphanumerik-Modus bleibt.
    @RequestMapping(value = {"/s/{code}", "/S/{code}"}, method = {RequestMethod.GET, RequestMethod.HEAD},
            produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> scannen(@PathVariable String code,
                                          HttpServletRequest request,
                                          HttpServletResponse response) {
        // Link-Vorschauen und Pruefer fragen per HEAD: nie stempeln.
        if ("HEAD".equalsIgnoreCase(request.getMethod())) {
            return ResponseEntity.ok()
                    .header(HttpHeaders.CACHE_CONTROL, "no-store, no-cache, must-revalidate")
                    .contentType(MediaType.TEXT_HTML)
                    .build();
        }

        // 1. Ohne Schalter oder eigenen Geheimwert ist Selbst-Scan aus (wie NFC).
        String geheim = geheimwert();
        if (geheim == null) {
            String lang = langParameter(request);
            return seite(lang, "selbst.off_title", Texts.t(lang, "selbst.off_text"), null, false, "");
        }

        // 2. Code, Karte und Zugang. Jeder Fehler hier sieht gleich aus -
        // die Seite verraet nicht, was genau nicht stimmt.
        Instant jetzt = Instant.now();
        // Kurzer Code: ohne Laden (kommt ueber die Karte), nur Anfang der
        // Kennung. Passen zwei Displays des Ladens, gilt keins - lieber
        // "nochmal scannen" als die falsche Filiale.
        // Der Code hat seinen eigenen Schluessel (Rueckfall: Cookie-Geheimwert),
        // das Kunden-Cookie unten bleibt beim Cookie-Geheimwert.
        String codeGeheim = props.nfc().selbstScanGeheimwert();
        Optional<SelbstScanCode.Ziel> inhalt = SelbstScanCode.lesen(code, codeGeheim, jetzt);
        Card card = inhalt.flatMap(i -> cardRepo.findById(i.cardId()))
                .filter(c -> c.getShop() != null
                        && (inhalt.get().shopId() == null || c.getShop().getId().equals(inhalt.get().shopId())))
                .orElse(null);
        List<StaffToken> treffer = card == null ? List.of() : staffTokens.findByShop(card.getShop()).stream()
                .filter(StaffToken::istAnzeige)
                .filter(t -> inhalt.get().passt(t.getKennung()))
                .toList();
        if (treffer.size() > 1) {
            log.warn("[{}] Code passt auf {} Displays des Ladens - abgelehnt", QUELLE, treffer.size());
        }
        StaffToken zugang = treffer.size() == 1 ? treffer.get(0) : null;
        if (zugang == null) {
            log.info("[{}] Code ungueltig oder abgelaufen (gueltig={}, karte={})",
                    QUELLE, inhalt.isPresent(), card != null);
            String lang = langParameter(request);
            return seite(lang, "selbst.expired_title", Texts.t(lang, "selbst.expired_text"), null, false, "");
        }

        Shop shop = card.getShop();
        String lang = sprache(request, card, geheim);
        String ortId = zugang.getOrtId();

        // 3. Nur Stempelkarten (der KioskService prueft es auch, aber erst
        // nach dem Cookie - so sieht kein Kunde "Karte anlegen" fuer eine
        // Karte, die hier gar nicht geht).
        if (!card.isStamp()) {
            return seite(lang, "nfc.not_here_title", Texts.t(lang, "nfc.show_card_text"), shop, false, "");
        }
        Optional<StempelSperren.Grund> sperre = StempelSperren.pruefe(shop, card, ortId, jetzt, orte, QUELLE);
        if (sperre.isPresent()) {
            return seite(lang, sperre.get().titelKey(), Texts.t(lang, sperre.get().textKey()), shop, false, "");
        }

        // 4. Wer ist das Handy? Ohne Cookie kein Stempel.
        Optional<String> kunde = KundenCookie.lesen(request, card.getId(), geheim);
        if (kunde.isEmpty()) {
            log.info("[{}] kein Kunden-Cookie, laden={} karte={}", QUELLE, shop.getId(), card.getId());
            return nichtErkannt(lang, shop, card);
        }
        String customerId = kunde.get();

        // Die Kundenkarte muss es geben, bevor der KioskService ihre Zeile
        // sperrt - sonst kaemen zwei gleichzeitige erste Scans beide durch.
        CustomerCard cc;
        try {
            cc = customerService.getOrCreateCustomerCard(customerId, card.getId());
        } catch (Exception e) {
            // Kunde geloescht (DSGVO) oder Cookie aus einer alten Datenbank.
            log.warn("[{}] Cookie zeigt auf unbekannten Kunden {} - wird geloescht", QUELLE, customerId);
            KundenCookie.loeschen(response, card.getId());
            return nichtErkannt(lang, shop, card);
        }

        // 5. Stempeln: Pruefung und Stempel in einer Transaktion mit Zeilensperre.
        String protokoll = "Scan-Display: " + zugang.getLabel();
        if (protokoll.length() > PROTOKOLL_MAX) protokoll = protokoll.substring(0, PROTOKOLL_MAX);
        ScanResult result;
        try {
            // Schalter "Darf Prämien einlösen" am Display: volle Karte = einloesen.
            result = kioskService.stempelnProCode(shop, QrPayload.fuer(cc), jetzt, protokoll, ortId,
                    SelbstScanCode.beginn(code, codeGeheim, jetzt).orElse(jetzt), zugang.selbstEinloesen());
        } catch (KioskService.Ablehnung a) {
            if (KioskService.FREMD.equals(a.getCode())) {
                log.warn("[{}] Kundenkarte weg, Cookie wird geloescht, kunde={}", QUELLE, customerId);
                KundenCookie.loeschen(response, card.getId());
                return nichtErkannt(lang, shop, card);
            }
            log.info("[{}] abgelehnt kunde={} karte={} grund={}", QUELLE, customerId, card.getId(), a.getMessage());
            // Erkannt, nur gerade gesperrt oder voll: das Jahr laeuft trotzdem neu.
            KundenCookie.verlaengern(response, card.getId(), customerId, geheim, props.baseUrl());
            // Ohne code ist der Text schon in der Sprache des Kunden.
            String text = a.getCode() == null ? a.getMessage() : Texts.t(lang, "nfc.show_card_text");
            return seite(lang, "selbst.denied_title", text, shop, false, "");
        } catch (RuntimeException e) {
            // Kundenseite: lieber "an der Kasse zeigen" als ein JSON-Fehler.
            log.error("[{}] Stempel fehlgeschlagen kunde={} karte={}: {}", QUELLE, customerId, card.getId(), e.toString());
            return seite(lang, "selbst.denied_title", Texts.t(lang, "nfc.show_card_text"), shop, false, "");
        }

        CustomerCard neu = result.customerCard();
        KundenCookie.verlaengern(response, card.getId(), customerId, geheim, props.baseUrl());
        log.info("[{}] gestempelt kunde={} karte={} laden={} zugang={} stempel={}",
                QUELLE, customerId, card.getId(), shop.getId(), zugang.getKennung(), neu.getStamps());
        // Push an Wallet, SSE an eine offene Kartenseite (im Notifier abgesichert).
        notifier.nachStempelAenderung(neu);
        boolean voll = result.rewardsEarnedThisScan() > 0;
        if (voll) notifier.googleKarteVoll(neu.getId(), card.getRewardText());
        // Das Display fuellt kurz seine Stempelreihe (GET /api/anzeige/stempel).
        // Nur Zahlen, kein Kunde; volle Karte = alle Kreise.
        // Eingeloest: das Display zeigt alle Kreise, gruen, mit Sternen.
        boolean eingeloest = result instanceof ScanResult.Redeemed;
        meldung.merken(shop.getId(), zugang.getKennung(), card.getId(),
                neu.getStamps(), card.getRewardThreshold(), voll, eingeloest, jetzt);
        // Karte noch nicht in der Wallet: Stempel trotzdem, darunter der Knopf.
        String knopf = walletKnopf.html(neu, lang, request.getHeader(HttpHeaders.USER_AGENT));
        return erfolgSeite(lang, card, shop, neu.getStamps(), voll, eingeloest, knopf);
    }

    /**
     * Seite nach einem Stempel. Vier Momente mit Texten des Ladens
     * (service.ScanNachrichten): noch 2 / noch 1 = normale Seite mit Zeile,
     * voll = Pokal + Konfetti, eingeloest = gruene Seite + Sterne. Sonst wie
     * bisher "Stempel erhalten, 4 von 10".
     */
    static ResponseEntity<String> erfolgSeite(String lang, Card card, Shop shop, int stempel,
                                              boolean voll, boolean eingeloest, String knopf) {
        int ziel = card.getRewardThreshold();
        ScanNachrichten.Moment m = ScanNachrichten.nachStempel(stempel, ziel, voll, eingeloest);
        boolean bewegung = card.isScanFeier();
        String praemie = card.getRewardText() != null && !card.getRewardText().isBlank()
                ? card.getRewardText() : Texts.t(lang, "selbst.praemie_wort");
        if (m == ScanNachrichten.Moment.EINGELOEST || m == ScanNachrichten.Moment.VOLL) {
            ScanNachrichten.Nachricht n = ScanNachrichten.fuer(card, m, lang);
            boolean einl = m == ScanNachrichten.Moment.EINGELOEST;
            String pill = einl
                    ? Texts.t(lang, "selbst.neu_pill", Math.max(0, Math.min(stempel, ziel)), ziel)
                    : Texts.t(lang, "selbst.praemie_pill", praemie);
            String extra = "<div class='" + (einl ? "bald" : "bald gold") + "' dir='auto'>"
                    + LandingController.escapeHtml(pill) + "</div>" + knopf;
            return antwort(HinweisSeite.html(lang, n.titel(), n.text(), shop, true, extra,
                    einl ? HinweisSeite.Feier.EINGELOEST : HinweisSeite.Feier.VOLL, bewegung));
        }
        String extra = "";
        if (m != null) {
            ScanNachrichten.Nachricht n = ScanNachrichten.fuer(card, m, lang);
            extra = "<div class='bald' dir='auto'>" + LandingController.escapeHtml(n.titel() + " " + n.text()) + "</div>";
        }
        return antwort(HinweisSeite.html(lang, Texts.t(lang, "nfc.stamped_title"),
                Texts.t(lang, "nfc.stamped_text", stempel, ziel), shop, true, extra + knopf));
    }

    /**
     * Wie NfcController.nichtErkannt, mit dem Hinweis auf den normalen Tab.
     * Laden mit "Karte ohne Anmeldung": kein Knopf, sonst entstuende bei
     * jedem Klick ein neuer Kunde mit leerer Karte.
     */
    private ResponseEntity<String> nichtErkannt(String lang, Shop shop, Card card) {
        if (shop.isAnmeldungOhneMail()) {
            return seite(lang, "nfc.unknown_customer_title", Texts.t(lang, "selbst.unknown_customer_text"),
                    shop, false, LandingController.browserHinweis(lang));
        }
        String mitLang = Texts.STANDARD.equals(lang) ? "" : "?lang=" + lang;
        String knopf = "<a class='knopf' href='"
                + LandingController.escapeHtml(KundenLink.anmeldung(props.baseUrl(), card.getId()) + mitLang)
                + "'>" + LandingController.escapeHtml(Texts.t(lang, "nfc.create_button")) + "</a>";
        return seite(lang, "nfc.no_card_title", Texts.t(lang, "selbst.no_card_text"), shop, false,
                knopf + LandingController.browserHinweis(lang));
    }

    private String geheimwert() {
        if (props.nfc() == null || !props.nfc().enabled()) return null;
        String g = props.nfc().cookieSecret();
        return g == null || g.isBlank() ? null : g;
    }

    /** Wie NfcController.sprache: gespeicherte Sprache des Kunden, dann ?lang=, sonst Deutsch. */
    private String sprache(HttpServletRequest request, Card card, String geheim) {
        try {
            Optional<String> kunde = KundenCookie.lesen(request, card.getId(), geheim);
            if (kunde.isPresent()) {
                String eigene = customerService.findById(kunde.get())
                        .map(com.example.stemplekarte.model.Customer::getLanguage)
                        .map(Texts::gewaehlt)
                        .orElse(null);
                if (eigene != null) return eigene;
            }
        } catch (Exception e) {
            log.debug("[{}] Sprache des Kunden nicht lesbar: {}", QUELLE, e.toString());
        }
        return langParameter(request);
    }

    private static String langParameter(HttpServletRequest request) {
        String l = Texts.gewaehlt(request.getParameter("lang"));
        return l != null ? l : Texts.STANDARD;
    }

    private ResponseEntity<String> seite(String lang, String titelSchluessel, String text, Shop shop,
                                         boolean erfolg, String extra) {
        return antwort(HinweisSeite.html(lang, Texts.t(lang, titelSchluessel), text, shop, erfolg, extra));
    }

    private static ResponseEntity<String> antwort(String html) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store, no-cache, must-revalidate")
                .header(HttpHeaders.PRAGMA, "no-cache")
                .contentType(MediaType.TEXT_HTML)
                .body(html);
    }
}
