package com.example.stemplekarte.controller;

import com.example.stemplekarte.security.ClientIp;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.Reward;
import com.example.stemplekarte.service.PaketService;
import com.example.stemplekarte.service.PointsMath;
import com.example.stemplekarte.service.RewardService;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.KundenCookie;
import com.example.stemplekarte.wallet.GoogleWalletService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.example.stemplekarte.i18n.Texts;

import java.util.List;
import java.util.Map;

@RestController
public class LandingController {

    private static final Logger log = LoggerFactory.getLogger(LandingController.class);

    /** Baut aus einem Text einen sicheren JS-String-Literal (inkl. Anfuehrungszeichen). */
    static String toJsString(String s) {
        if (s == null) return "\"\"";
        String escaped = s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", " ")
                .replace("\r", " ")
                .replace("<", "\\u003c");
        return "\"" + escaped + "\"";
    }

    private final CustomerService customerService;
    private final CardService cardService;
    private final GoogleWalletService googleWalletService;
    private final RewardService rewardService;

    // "Mit Google anmelden" auf der Anmeldeseite. Optional: ohne Bean (Tests)
    // oder ohne GOOGLE_CLIENT_ID gibt es den Knopf nicht.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.GoogleAnmeldung googleAnmeldung;

    // "Mit Apple anmelden", genauso optional (APPLE_LOGIN_CLIENT_ID).
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.AppleAnmeldung appleAnmeldung;


    @Value("${stempelkarte.base-url:http://localhost:8080}")
    private String baseUrl;

    @Value("${stempelkarte.nfc.cookie-secret:}")
    private String nfcCookieSecret;

    // Nur fuer den Hinweis "normaler Tab" auf der Anmeldeseite (Selbst-Scan, NFC).
    @Value("${stempelkarte.nfc.enabled:false}")
    private boolean nfcEnabled;

    public LandingController(CustomerService customerService, CardService cardService,
                             GoogleWalletService googleWalletService,
                             RewardService rewardService) {
        this.customerService = customerService;
        this.cardService = cardService;
        this.googleWalletService = googleWalletService;
        this.rewardService = rewardService;
    }

    // ── Karten-Anmeldung mit Werbe-Einwilligung (von /karte-neu/ aufgerufen) ──
    // Ersetzt den alten Aufruf POST /api/customer, weil wir hier zusätzlich
    // - die Karte direkt verknüpfen
    // - die Marketing-Einwilligung pro Karte speichern
    // - die Bestätigungs-Mail (Double-Opt-In) auslösen.
    // birthday (JJJJ-MM-TT) und phone sind optional; ob sie Pflicht sind,
    // sagt der Laden (Shop.signup*). Ein aelteres Formular schickt sie nicht.
    /** Kurzform fuer die Texttabelle der Kundenseiten. */
    private static String t(String lang, String key, Object... vars) {
        return Texts.t(lang, key, vars);
    }

    public record RegisterRequest(String name, String email, String cardId,
                                  boolean marketingConsent, String birthday, String phone,
                                  String language) {}

    /** Geburtstag und Telefon je nach Ladeneinstellung: aus = ignoriert, Pflicht = muss da sein. */
    private record Zusatz(java.time.LocalDate geburtstag, String telefon) {}

    private Zusatz zusatz(com.example.stemplekarte.model.Shop shop, String birthday, String phone) {
        return zusatz(shop, birthday, phone, Texts.STANDARD);
    }

    private Zusatz zusatz(com.example.stemplekarte.model.Shop shop, String birthday, String phone, String lang) {
        // Ausgeschaltete Felder werden ignoriert, auch wenn ein alter Tab sie schickt.
        java.time.LocalDate geburtstag = com.example.stemplekarte.model.Shop.FELD_AUS.equals(shop.getSignupBirthday())
                ? null : com.example.stemplekarte.service.Anmeldedaten.geburtstag(birthday);
        String telefon = com.example.stemplekarte.model.Shop.FELD_AUS.equals(shop.getSignupPhone())
                ? null : com.example.stemplekarte.service.Anmeldedaten.telefon(phone);
        if (com.example.stemplekarte.model.Shop.FELD_PFLICHT.equals(shop.getSignupBirthday()) && geburtstag == null) {
            throw new IllegalArgumentException(t(lang, "signup.err_birthday"));
        }
        if (com.example.stemplekarte.model.Shop.FELD_PFLICHT.equals(shop.getSignupPhone()) && telefon == null) {
            throw new IllegalArgumentException(t(lang, "signup.err_phone"));
        }
        return new Zusatz(geburtstag, telefon);
    }

    @PostMapping("/karte-neu/register")
    public Map<String, Object> registerForCard(@RequestBody RegisterRequest req) {
        com.example.stemplekarte.model.Shop shop = cardService.getById(req.cardId()).getShop();
        String lang = seitenSprache(req.language());
        Zusatz z = zusatz(shop, req.birthday(), req.phone(), lang);
        customerService.registerForCard(
                req.name(), req.email(), req.cardId(), req.marketingConsent(), z.geburtstag(), z.telefon(),
                Texts.gewaehlt(req.language()));
        // Jede Anmeldung verlangt jetzt IMMER eine Mail-Bestätigung.
        // Das Frontend zeigt daher immer den "Check deine Mails"-Screen;
        // die Weiterleitung zur Karte passiert erst über den Link in der Mail.
        return Map.of("status", "confirmation_sent");
    }

    public record GoogleRegisterRequest(String credential, String cardId, boolean marketingConsent,
                                        String birthday, String phone, String language) {}

    /**
     * Anmeldung mit Google: Google hat die Adresse bestaetigt, also keine
     * Mail - die Antwort traegt gleich den Link zur Karte.
     */
    @PostMapping("/karte-neu/register-google")
    public Map<String, Object> registerMitGoogle(@RequestBody GoogleRegisterRequest req,
                                                 jakarta.servlet.http.HttpServletRequest http) {
        if (googleAnmeldung == null || !googleAnmeldung.aktiv()) {
            throw new IllegalArgumentException("Anmeldung mit Google ist nicht eingerichtet");
        }
        // Offener Endpunkt mit einer Anfrage an Google dahinter: je Adresse begrenzen.
        googleAnmeldung.drossel(ClientIp.schluessel(http), java.time.Instant.now());
        com.example.stemplekarte.model.Shop shop = cardService.getById(req.cardId()).getShop();
        Zusatz z = zusatz(shop, req.birthday(), req.phone(), seitenSprache(req.language()));
        com.example.stemplekarte.service.GoogleAnmeldung.Profil p = googleAnmeldung.pruefe(req.credential());
        CustomerCard cc = customerService.registerForCardBestaetigt(
                p.name(), p.email(), req.cardId(), req.marketingConsent(), z.geburtstag(), z.telefon(),
                Texts.gewaehlt(req.language()));
        log.info("[GOOGLE] Anmeldung karte={} kunde={}", req.cardId(), cc.getCustomer().getId());
        return Map.of("status", "ok", "url", "/karte/" + cc.getCustomer().getId() + "/" + req.cardId());
    }

    public record DirektRequest(String cardId, String language) {}

    // Offener Endpunkt, der bei jedem Aufruf einen Kunden anlegt: je Adresse
    // begrenzen. Grosszuegiger als bei Google/Apple, weil im Laden viele
    // Kunden ueber dasselbe WLAN (eine Adresse) kommen koennen.
    private static final com.example.stemplekarte.service.Drossel DIREKT_DROSSEL =
            new com.example.stemplekarte.service.Drossel(60, java.time.Duration.ofMinutes(10));

    /**
     * Karte ohne Anmeldung: nur wenn der Laden es eingeschaltet hat. Kein
     * Name, keine E-Mail, keine Mail - die Antwort traegt den Link zur Karte
     * und die Kunden-ID, die sich die Anmeldeseite im Browser merkt.
     */
    @PostMapping("/karte-neu/register-direkt")
    public Map<String, Object> registerDirekt(@RequestBody DirektRequest req,
                                              jakarta.servlet.http.HttpServletRequest http) {
        if (req == null || req.cardId() == null || req.cardId().isBlank()) {
            throw new IllegalArgumentException("cardId fehlt");
        }
        DIREKT_DROSSEL.pruefe(ClientIp.schluessel(http), java.time.Instant.now());
        CustomerCard cc = customerService.registerOhneMail(req.cardId(), Texts.gewaehlt(req.language()));
        String customerId = cc.getCustomer().getId();
        log.info("[DIREKT] Anmeldung ohne E-Mail karte={} kunde={}", req.cardId(), customerId);
        return Map.of("status", "ok", "customerId", customerId,
                "url", "/karte/" + customerId + "/" + req.cardId());
    }

    /**
     * Fragt die Anmeldeseite, bevor sie auf eine gemerkte Karte weiterleitet:
     * gibt es die Karte noch? Ohne diese Frage landete ein Kunde, dessen
     * Karte geloescht wurde, fuer immer auf "Karte nicht gefunden".
     */
    @GetMapping("/karte-neu/vorhanden/{customerId}/{cardId}")
    public Map<String, Object> karteVorhanden(@PathVariable String customerId, @PathVariable String cardId) {
        return Map.of("vorhanden", customerService.hatKarte(customerId, cardId));
    }

    public record AppleRegisterRequest(String credential, String name, String cardId, boolean marketingConsent,
                                       String birthday, String phone, String language) {}

    /**
     * Anmeldung mit Apple: wie Google, nur steckt der Name nicht im Token,
     * sondern kommt aus Apples Fenster (nur beim ersten Mal) - deshalb
     * schickt ihn die Seite mit.
     */
    @PostMapping("/karte-neu/register-apple")
    public Map<String, Object> registerMitApple(@RequestBody AppleRegisterRequest req,
                                                jakarta.servlet.http.HttpServletRequest http) {
        if (appleAnmeldung == null || !appleAnmeldung.aktiv()) {
            throw new IllegalArgumentException("Anmeldung mit Apple ist nicht eingerichtet");
        }
        appleAnmeldung.drossel(ClientIp.schluessel(http), java.time.Instant.now());
        com.example.stemplekarte.model.Shop shop = cardService.getById(req.cardId()).getShop();
        Zusatz z = zusatz(shop, req.birthday(), req.phone(), seitenSprache(req.language()));
        com.example.stemplekarte.service.AppleAnmeldung.Profil p = appleAnmeldung.pruefe(req.credential(), req.name());
        CustomerCard cc = customerService.registerForCardBestaetigt(
                p.name(), p.email(), req.cardId(), req.marketingConsent(), z.geburtstag(), z.telefon(),
                Texts.gewaehlt(req.language()));
        log.info("[APPLE] Anmeldung karte={} kunde={}", req.cardId(), cc.getCustomer().getId());
        return Map.of("status", "ok", "url", "/karte/" + cc.getCustomer().getId() + "/" + req.cardId());
    }

    /**
     * Bei Apple eingetragene Ruecksprung-Adresse. Im Popup-Ablauf kommt das
     * Ergebnis per Ereignis in die Anmeldeseite; landet ein Browser doch
     * hier, steht nur "Fenster schliessen".
     */
    @RequestMapping(value = "/karte-neu/apple", method = {RequestMethod.GET, RequestMethod.POST},
            produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> appleRueckkehr(@RequestParam(required = false) String lang) {
        String l = seitenSprache(lang);
        return ResponseEntity.ok("<!DOCTYPE html><html" + Texts.htmlAttrs(l) + "><head><meta charset='UTF-8'>"
                + "<meta name='viewport' content='width=device-width, initial-scale=1'><title>Stampit</title></head>"
                + "<body style='font-family:-apple-system,sans-serif;padding:40px;text-align:center'>"
                + "<p>" + t(l, "signup.apple_close") + "</p>"
                + "<script>setTimeout(function () { window.close() }, 800)</script></body></html>");
    }

    /**
     * Link hinter "Zu Google Wallet", leer = kein Knopf. Fuehrt auf unseren
     * Server: das Anzeigen der Seite schickt nichts an Google.
     */
    private String googleLink(String customerId, String cardId) {
        return googleWalletService.istBereit()
                ? GoogleWalletService.holLink(baseUrl, customerId, cardId) : "";
    }

    // Bestehende Kunden-Landing-Page (mit Stempeln)
    /**
     * Kundenseite einer Punktekarte.
     *
     * Zeigt Stand, naechstes Ziel und darunter den ganzen Katalog mit
     * Fortschrittsbalken - dieselbe Aufteilung wie auf der Wallet-Karte,
     * damit der Kunde nicht zwei Darstellungen derselben Sache lernen muss.
     *
     * Deutsch, wie die Stempelseite: das Backend hat noch keine
     * Uebersetzungstabelle (siehe docs/specs/2026-08-30-arabisch-rtl-...).
     *
     * Das CSS ist bewusst eine eigene Kopie und nicht mit der Stempelseite
     * geteilt. Geteilt haette geheissen, die Stempelseite anzufassen, und die
     * liegt gerade auf echten Handys. Wenn beide Seiten sich eingespielt
     * haben, lohnt das Zusammenlegen - vorher nicht.
     */
    private ResponseEntity<String> punkteSeite(CustomerCard cc, Card card, Customer customer,
                                               String customerId, String cardId) {
        String shopName = card.getShop().getName();
        String bgColor = farbeVon(card);
        String logoUrl = logoVon(card);

        String googleLink = googleLink(customerId, cardId);

        String applePassUrl = baseUrl + "/api/customer/" + customerId
                + "/card/" + cardId + "/apple-pass";

        long stand = cc.getPointsX100();
        List<Reward> katalog = rewardService.list(card);
        Reward ziel = RewardService.naechstesZiel(katalog, stand);

        String lang = Texts.sprache(customer, card.getShop());
        String zielZeile = zielZeileText(lang, ziel, stand);
        String katalogHtml = katalogHtml(lang, katalog, stand);

        String html = """
                <!DOCTYPE html>
                <html%s>
                <head>
                    <meta charset="UTF-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <title>%s \u2014 %s</title>
                    <style>
                        * { margin: 0; padding: 0; box-sizing: border-box; }
                        body {
                            font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
                            background: #f5f5f7;
                            min-height: 100vh;
                            display: flex;
                            align-items: center;
                            justify-content: center;
                            padding: 20px;
                        }
                        .card {
                            background: %s;
                            border-radius: 20px;
                            padding: 28px;
                            width: 100%%;
                            max-width: 380px;
                            color: rgb(var(--ink));
                            box-shadow: 0 20px 60px rgba(0,0,0,0.3);
                        }
                        .shop-header { display: flex; align-items: center; gap: 12px; margin-bottom: 24px; }
                        .shop-logo {
                            width: 50px; height: 50px; border-radius: 12px;
                            object-fit: cover; background: rgba(var(--ink),0.2);
                        }
                        .shop-name { font-size: 20px; font-weight: 600; }
                        .card-name { font-size: 13px; opacity: 0.75; margin-top: 2px; }
                        .customer-name { font-size: 14px; opacity: 0.8; margin-bottom: 20px; }
                        .stand-label {
                            font-size: 13px; opacity: 0.75; text-transform: uppercase;
                            letter-spacing: 0.5px;
                        }
                        .stand { font-size: 44px; font-weight: 800; line-height: 1.1; margin: 2px 0 4px; }
                        .ziel { font-size: 14px; opacity: 0.9; margin-bottom: 22px; }
                        .katalog-titel {
                            font-size: 12px; opacity: 0.7; text-transform: uppercase;
                            letter-spacing: 0.5px; margin-bottom: 10px;
                        }
                        .reward {
                            background: rgba(var(--ink),0.12);
                            border-radius: 12px; padding: 12px; margin-bottom: 8px;
                        }
                        .reward.ready { background: rgba(var(--ink),0.28); }
                        .reward-head {
                            display: flex; justify-content: space-between;
                            align-items: baseline; gap: 8px; margin-bottom: 8px;
                        }
                        .reward-name { font-size: 15px; font-weight: 600; }
                        .reward-cost { font-size: 13px; opacity: 0.85; }
                        .bar { height: 6px; border-radius: 3px; background: rgba(var(--ink),0.25); overflow: hidden; }
                        .bar-fill { height: 100%%; background: rgba(var(--ink),0.95); border-radius: 3px; }
                        .leer {
                            font-size: 14px; opacity: 0.85; padding: 12px;
                            background: rgba(var(--ink),0.15); border-radius: 10px;
                        }
                        .wallet-buttons { display: flex; flex-direction: column; gap: 12px; margin-top: 24px; }
                        .btn-apple {
                            display: block; background: black; color: white; text-decoration: none;
                            padding: 14px; border-radius: 12px; text-align: center;
                            font-size: 15px; font-weight: 500;
                        }
                        .btn-google {
                            display: block; background: white; color: #333; text-decoration: none;
                            padding: 14px; border-radius: 12px; text-align: center;
                            font-size: 15px; font-weight: 500;
                        }
                        .hidden { display: none; }
                    </style>
                </head>
                <body>
                    <div class="card">
                        <div class="shop-header">
                            %s
                            <div>
                                <div class="shop-name">%s</div>
                            </div>
                        </div>
                        <div class="customer-name">\uD83D\uDC64 %s</div>
                        <div class="stand-label">%s</div>
                        <div class="stand" id="stand">%s</div>
                        <div class="ziel" id="ziel">%s</div>
                        <div class="katalog-titel">%s</div>
                        <div id="katalog">%s</div>
                        <div class="wallet-buttons">
                            <a href="%s" class="btn-apple" id="apple-btn">
                                %s
                            </a>
                            %s
                            %s
                        </div>
                    </div>
                    <script>
                        // Live-Aktualisierung OHNE Seiten-Reload - genau wie auf der
                        // Stempelseite. Ein location.reload() holte auf iOS Safari
                        // zeitweise die alte Seite aus dem Cache, und der Stand blieb
                        // stehen. Deshalb wird hier nur der DOM ausgetauscht.
                        const custId = %s;
                        const cId = %s;
                        const nextTpl = %s;
                        const noneText = %s;
                        const unitText = %s;

                        function zeichne(d) {
                            var stand = document.getElementById('stand');
                            if (stand && d.pointsText) stand.textContent = d.pointsText;
                            var ziel = document.getElementById('ziel');
                            if (ziel) {
                                ziel.textContent = d.zielName
                                    ? nextTpl.replace('{0}', d.zielName).replace('{1}', d.fehlendText)
                                    : noneText;
                            }
                            if (Array.isArray(d.katalog)) {
                                // Aufbau ueber die DOM-Schnittstelle, NICHT ueber
                                // innerHTML: Praemiennamen kommen vom Laden, und
                                // mit innerHTML waere jeder Name ausfuehrbares
                                // HTML auf der Kartenseite jedes seiner Kunden.
                                var k = document.getElementById('katalog');
                                if (k) {
                                    var frag = document.createDocumentFragment();
                                    for (var i = 0; i < d.katalog.length; i++) {
                                        var r = d.katalog[i];
                                        var pct = r.costPointsX100 > 0
                                            ? Math.min(100, Math.round(d.pointsX100 * 100 / r.costPointsX100))
                                            : 100;

                                        var box = document.createElement('div');
                                        box.className = 'reward' + (r.bezahlbar ? ' ready' : '');

                                        var head = document.createElement('div');
                                        head.className = 'reward-head';
                                        var name = document.createElement('span');
                                        name.className = 'reward-name';
                                        name.textContent = r.name;
                                        var cost = document.createElement('span');
                                        cost.className = 'reward-cost';
                                        cost.textContent = r.costText + ' ' + unitText;
                                        head.appendChild(name);
                                        head.appendChild(cost);

                                        var bar = document.createElement('div');
                                        bar.className = 'bar';
                                        var fill = document.createElement('div');
                                        fill.className = 'bar-fill';
                                        fill.style.width = pct + '%%';
                                        bar.appendChild(fill);

                                        box.appendChild(head);
                                        box.appendChild(bar);
                                        frag.appendChild(box);
                                    }
                                    k.replaceChildren(frag);
                                }
                            }
                        }

                        async function check() {
                            try {
                                const url = '/api/customer/' + custId + '/card/' + cId + '/points';
                                const res = await fetch(url, { cache: 'no-store' });
                                if (!res.ok) return;
                                zeichne(await res.json());
                            } catch (e) {}
                        }

                        // Live-Push per SSE. Faellt der Stream aus, laeuft das Polling weiter.
                        try {
                            var es = new EventSource('/api/customer/' + custId + '/card/' + cId + '/stream');
                            es.addEventListener('points', function (ev) {
                                try { check(); } catch (e) {}
                            });
                        } catch (e) {}

                        setInterval(check, 3000);
                        document.addEventListener('visibilitychange', function () { if (!document.hidden) check(); });
                        window.addEventListener('pageshow', check);
                        window.addEventListener('online', check);

                        // iPad mit iPadOS 13+ meldet sich als Mac und gilt hier vorerst als
                        // Rechner: ob der Pass dort sauber in die Wallet geht, ist nicht
                        // geprueft. Einschalten: || (/Macintosh/.test(navigator.userAgent)
                        // && navigator.maxTouchPoints > 1) anhaengen (auch weiter unten).
                        const isIOS = /iPad|iPhone|iPod/.test(navigator.userAgent);
                        const isAndroid = /Android/.test(navigator.userAgent);
                        const appleBtn = document.getElementById('apple-btn');
                        const googleBtn = document.getElementById('google-btn');
                        if (!isIOS && appleBtn) appleBtn.classList.add('hidden');
                        if (!isAndroid && googleBtn) googleBtn.classList.add('hidden');
                    </script>
                </body>
                </html>
                """.formatted(
                Texts.htmlAttrs(lang), escapeHtml(shopName), t(lang, "points.title"), safeCssColor(bgColor),
                // Logo-URL steht in einem Attribut mit einfachen
                // Anfuehrungszeichen - ein Apostroph darin bricht daraus aus.
                // escapeHtml ersetzt ihn durch &#39;.
                logoUrl.isBlank() ? ""
                        : "<img src='" + escapeHtml(logoUrl) + "' class='shop-logo' alt='Logo'>",
                escapeHtml(shopName),
                escapeHtml(customer.getName()),
                t(lang, "points.balance"),
                PointsMath.formatiere(stand),
                zielZeile,
                t(lang, "points.rewards"),
                katalogHtml,
                escapeHtml(applePassUrl), t(lang, "card.apple"),
                googleLink.isBlank() ? ""
                        : "<a href='" + escapeHtml(googleLink) + "' class='btn-google' id='google-btn'>" +
                                t(lang, "card.google") + "</a>",
                stufenZeile(lang, card, cc) + bewertungsLink(lang, card.getShop())
                        + demoBlock(lang, card, customerId, cardId)
                        + rechtsZeile(lang) + sprachenLeiste(lang, "/karte/" + customerId + "/" + cardId),
                // Die beiden IDs stehen in JS-Zeichenketten. toJsString
                // liefert sie inklusive Anfuehrungszeichen - im Vorlagentext
                // stehen an dieser Stelle deshalb KEINE.
                toJsString(customerId), toJsString(cardId),
                toJsString(t(lang, "points.next")), toJsString(t(lang, "points.none")), toJsString(t(lang, "points.unit"))
        );

        log.info("Landing-Punktekarte geladen: customerCard={} card={} punkte={}",
                cc.getId(), cardId, stand);

        return ResponseEntity.ok()
                .header("Cache-Control", "no-store, no-cache, must-revalidate")
                .header("Pragma", "no-cache")
                .body(kundenSeite(html, lang, bgColor, card.getShop().getNameColor()));
    }

    /** Die Zeile unter dem Punktestand. Ohne Praemie steht dort kein
     *  erfundenes Ziel, sondern der ehrliche Hinweis. */
    private String zielZeileText(String lang, Reward ziel, long stand) {
        if (ziel == null) return t(lang, "points.none");
        long fehlend = Math.max(0, ziel.getCostPointsX100() - stand);
        // Der Name kommt vom Laden und landet roh im HTML. Im Katalog
        // darunter wird er escaped - hier fehlte es, und genau diese
        // Asymmetrie ist die Luecke.
        String name = escapeHtml(ziel.getName());
        return fehlend == 0
                ? t(lang, "points.ready", name)
                : t(lang, "points.next", name, PointsMath.formatiere(fehlend));
    }

    /** Katalog mit Fortschrittsbalken. Der Balken zeigt, wie weit der Stand
     *  auf die jeweilige Praemie zugelaufen ist. */
    private String katalogHtml(String lang, List<Reward> katalog, long stand) {
        if (katalog.isEmpty()) {
            return "<div class='leer'>" + t(lang, "points.empty") + "</div>";
        }
        StringBuilder sb = new StringBuilder();
        for (Reward r : katalog) {
            boolean bezahlbar = r.getCostPointsX100() <= stand;
            long prozent = r.getCostPointsX100() > 0
                    ? Math.min(100, stand * 100 / r.getCostPointsX100())
                    : 100;
            sb.append("<div class='reward")
              .append(bezahlbar ? " ready" : "")
              .append("'><div class='reward-head'><span class='reward-name'>")
              .append(escapeHtml(r.getName()))
              .append("</span><span class='reward-cost'>")
              .append(PointsMath.formatiere(r.getCostPointsX100()))
              .append(" ").append(t(lang, "points.unit"))
              .append("</span></div><div class='bar'><div class='bar-fill' style='width:")
              .append(prozent)
              .append("%'></div></div></div>");
        }
        return sb.toString();
    }

    /** Praemiennamen kommen vom Laden und landen roh im HTML. */
    /**
     * Eine Farbe, die gefahrlos in eine CSS-Regel darf.
     *
     * escapeHtml reicht hier NICHT: es ersetzt spitze Klammern und
     * Anfuehrungszeichen, aber im CSS-Kontext braucht es Semikolon und
     * geschweifte Klammern. Die Ladenfarbe wird nirgends validiert -
     * ein Laden koennte sie auf "red;}body{opacity:0" setzen und damit
     * die Kartenseite seiner Kunden umgestalten.
     *
     * Deshalb keine Filterung, sondern eine Pruefung: entweder es ist
     * eine Hex-Farbe, oder es gilt der Standardwert.
     */
    static String safeCssColor(String c) {
        // Getrimmt: alte Werte wie ' #8C0A0D' (siehe model.Farbe) faerbten sonst die Seite lila.
        String f = c != null ? c.strip() : null;
        return (f != null && f.matches("#[0-9A-Fa-f]{3,8}")) ? f : "#3C3489";
    }

    static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    /** Ohne Anfrage (Tests, alte Aufrufer): kein Cookie. */
    public ResponseEntity<String> landingPage(String customerId, String cardId, String langParam) {
        return landingPage(customerId, cardId, langParam, null, null);
    }

    @GetMapping(value = "/karte/{customerId}/{cardId}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> landingPage(@PathVariable String customerId,
                                              @PathVariable String cardId,
                                              @RequestParam(value = "lang", required = false) String langParam,
                                              HttpServletRequest request,
                                              HttpServletResponse response) {
        try {
            CustomerCard cc = customerService.getOrCreateCustomerCard(customerId, cardId);
            Card card = cc.getCard();
            Customer customer = cc.getCustomer();

            // Hier - und nur hier - erfaehrt das Handy, wem es gehoert. Beim
            // NFC-Tippen am Tresen traegt die Karte des Ladens keine Kunden-ID
            // mit sich; sie kommt dann aus diesem Cookie. Jeder Kunde landet
            // nach der Anmeldung auf dieser Seite, also ist das die Stelle.
            //
            // Wer diese Adresse hat, hat ohnehin volle Gewalt ueber die Karte:
            // die Seite zeigt den Stand und laedt den Wallet-Pass herunter,
            // beides ohne Anmeldung. Das Cookie gibt also nichts her, was der
            // Link nicht schon gibt. Es darf nur nicht STILL gesetzt werden -
            // siehe KundenCookie#darfSetzen.
            //
            // Guthabenkarten kommen hier nie an (getOrCreateCustomerCard): ihre
            // Seite ist /g/karte/..., und die setzt kein Cookie.
            if (nfcCookieSecret != null && !nfcCookieSecret.isBlank()
                    && request != null && response != null
                    && KundenCookie.darfSetzen(request)) {
                String bisher = KundenCookie.lesen(request, cardId, nfcCookieSecret).orElse(null);
                boolean wechsel = bisher != null && !bisher.equals(customerId);
                if (wechsel && !KundenCookie.darfWechseln(request)) {
                    // Von einer fremden Seite hierher geschickt: die bestehende
                    // Zuordnung bleibt, siehe KundenCookie#darfWechseln.
                    log.warn("[NFC] Kunden-Cookie bleibt bei {} (Aufruf von fremder Seite fuer {})",
                            bisher, customerId);
                } else {
                    if (wechsel) log.warn("[NFC] Kunden-Cookie wechselt von {} auf {}", bisher, customerId);
                    KundenCookie.setzen(response, cardId, customerId, nfcCookieSecret,
                            baseUrl.startsWith("https://"));
                }
            }

            // Sprachleiste: die Wahl bleibt beim Kunden, auch fuer Wallet und Mails.
            if (Texts.gewaehlt(langParam) != null) customerService.spracheSetzen(customer, langParam);
            String lang = Texts.sprache(customer, card.getShop());

            // Punktekarten haben eine eigene Seite. Der Stempel-Weg darunter
            // bleibt unangetastet - er laeuft in echten Laeden.
            if (card.isPoints()) {
                return punkteSeite(cc, card, customer, customerId, cardId);
            }
            if (card.isMember()) {
                return mitgliedSeite(cc, card, customer, customerId, cardId);
            }
            if (card.isPackage()) {
                return paketSeite(cc, card, customer, customerId, cardId);
            }


            String shopName = card.getShop().getName();
            String bgColor = farbeVon(card);
            String logoUrl = logoVon(card);

            String googleLink = googleLink(customerId, cardId);

            String applePassUrl = baseUrl + "/api/customer/" + customerId
                    + "/card/" + cardId + "/apple-pass";

            int stamps = cc.getStamps();
            int threshold = card.getRewardThreshold();
            // Fuer die Anzeige gedeckelt: hat der Laden die Stempelzahl
            // nachtraeglich gesenkt, liegt der echte Stand ueber der Schwelle -
            // "10 von 5" waere verwirrend. Der rohe Stand geht trotzdem ins JS,
            // damit der ?shown=-Abgleich weiter mit dem Server-Stand vergleicht.
            int stampsShown = Math.min(stamps, threshold);

            List<String> stempel = stempelInhalte(card);
            StringBuilder stampsHtml = new StringBuilder();
            for (int i = 1; i <= threshold; i++) {
                if (i <= stampsShown) {
                    stampsHtml.append("<div class='stamp filled'>")
                            .append(stempel.get((i - 1) % stempel.size())).append("</div>");
                } else {
                    stampsHtml.append("<div class='stamp empty'>").append(i).append("</div>");
                }
            }

            String html = """
                    <!DOCTYPE html>
                    <html%s>
                    <head>
                        <meta charset="UTF-8">
                        <meta name="viewport" content="width=device-width, initial-scale=1.0">
                        <title>%s — %s</title>
                        <style>
                            * { margin: 0; padding: 0; box-sizing: border-box; }
                            body {
                                font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
                                background: #f5f5f7;
                                min-height: 100vh;
                                display: flex;
                                align-items: center;
                                justify-content: center;
                                padding: 20px;
                            }
                            .card {
                                background: %s;
                                border-radius: 20px;
                                padding: 28px;
                                width: 100%%;
                                max-width: 380px;
                                color: rgb(var(--ink));
                                box-shadow: 0 20px 60px rgba(0,0,0,0.3);
                            }
                            .shop-header {
                                display: flex;
                                align-items: center;
                                gap: 12px;
                                margin-bottom: 24px;
                            }
                            .shop-logo {
                                width: 50px;
                                height: 50px;
                                border-radius: 12px;
                                object-fit: cover;
                                background: rgba(var(--ink),0.2);
                            }
                            .shop-name { font-size: 20px; font-weight: 600; }
                            .card-name { font-size: 13px; opacity: 0.75; margin-top: 2px; }
                            .customer-name { font-size: 14px; opacity: 0.8; margin-bottom: 20px; }
                            .progress {
                                font-size: 13px;
                                opacity: 0.75;
                                margin-bottom: 12px;
                                text-transform: uppercase;
                                letter-spacing: 0.5px;
                            }
                            .stamps-grid {
                                display: grid;
                                grid-template-columns: repeat(5, 1fr);
                                gap: 8px;
                                margin-bottom: 24px;
                            }
                            .stamp {
                                aspect-ratio: 1;
                                border-radius: 50%%;
                                display: flex;
                                align-items: center;
                                justify-content: center;
                                font-size: 18px;
                            }
                            .stamp.filled { background: rgba(var(--ink),0.9); color: %s; overflow: hidden; }
                            .stamp.filled svg { width: 58%%; height: 58%%; fill: currentColor; }
                            .stamp.filled img { width: 100%%; height: 100%%; object-fit: cover; }
                            .stamp.empty {
                                border: 1.5px dashed rgba(var(--ink),0.4);
                                font-size: 12px;
                                opacity: 0.6;
                            }
                            .reward-text {
                                font-size: 14px;
                                opacity: 0.9;
                                margin-bottom: 28px;
                                padding: 12px;
                                background: rgba(var(--ink),0.15);
                                border-radius: 10px;
                                text-align: center;
                            }
                            .wallet-buttons { display: flex; flex-direction: column; gap: 12px; }
                            .btn-apple {
                                display: block;
                                background: black;
                                color: white;
                                text-decoration: none;
                                padding: 14px;
                                border-radius: 12px;
                                text-align: center;
                                font-size: 15px;
                                font-weight: 500;
                            }
                            .btn-google {
                                display: block;
                                background: white;
                                color: #333;
                                text-decoration: none;
                                padding: 14px;
                                border-radius: 12px;
                                text-align: center;
                                font-size: 15px;
                                font-weight: 500;
                            }
                            .hidden { display: none; }
                            .welcome-box {
                                text-align: center;
                                padding: 20px 16px;
                                margin-bottom: 24px;
                                background: rgba(var(--ink),0.15);
                                border-radius: 14px;
                            }
                            .welcome-icon { font-size: 44px; margin-bottom: 8px; }
                            .welcome-title { font-size: 19px; font-weight: 700; margin-bottom: 6px; }
                            .welcome-text { font-size: 14px; opacity: 0.9; line-height: 1.5; }
                        </style>
                    </head>
                    <body>
                        <div class="card">
                            <div class="shop-header">
                                %s
                                <div>
                                    <div class="shop-name">%s</div>
                                </div>
                            </div>
                            <div class="customer-name">👤 %s</div>
                            %s
                            <div id="stempel-teil"%s>
                            <div class="progress">%s</div>
                            <div class="stamps-grid">%s</div>
                            <div class="reward-text">%s</div>
                            </div>
                            <div class="wallet-buttons">
                                <a href="%s" class="btn-apple" id="apple-btn">
                                    %s
                                </a>
                                %s
                                %s
                            </div>
                        </div>
                        <script>
                            // Live-Aktualisierung OHNE Seiten-Reload: der Zaehler wird direkt
                            // im DOM ersetzt. So haengt nichts mehr am HTML-Cache des Handys
                            // (frueher: location.reload() konnte die alte Seite aus dem Cache
                            // holen -> Zaehler blieb stehen / Reload-Schleife).
                            const custId = %s;
                            const cId = %s;
                            const threshold = %d;
                            const rewardText = %s;
                            let shownStamps = %d;
                            // Willkommensgeschenk offen: Stempel sind versteckt, bis
                            // das Personal freischaltet. Der Stempelstand bleibt dabei
                            // 0 - ein Vergleich nur ueber stamps saehe die Freischaltung
                            // nie. Deshalb das eigene Feld willkommenOffen.
                            let gesperrt = %s;
                            const progressTpl = %s;
                            const readyTpl = %s;
                            const leftTpl = %s;
                            // Fertiges HTML vom Server, mehrere eigene Bilder wechseln sich ab.
                            const stempel = [%s];

                            function freischalten() {
                                gesperrt = false;
                                var box = document.getElementById('welcome-box');
                                if (box) box.classList.add('hidden');
                                var teil = document.getElementById('stempel-teil');
                                if (teil) teil.classList.remove('hidden');
                            }

                            function renderStamps(n) {
                                // shownStamps bleibt der ROHE Server-Stand (fuer ?shown=),
                                // angezeigt wird hoechstens die Schwelle.
                                shownStamps = n;
                                var shown = Math.min(n, threshold);
                                var h = '';
                                for (var i = 1; i <= threshold; i++) {
                                    h += (i <= shown)
                                        ? "<div class='stamp filled'>" + stempel[(i - 1) %% stempel.length] + "</div>"
                                        : "<div class='stamp empty'>" + i + "</div>";
                                }
                                var grid = document.querySelector('.stamps-grid');
                                if (grid) grid.innerHTML = h;
                                var prog = document.querySelector('.progress');
                                if (prog) prog.textContent = progressTpl.replace('{0}', shown).replace('{1}', threshold);
                                var rw = document.querySelector('.reward-text');
                                if (rw) rw.textContent = (n >= threshold)
                                    ? readyTpl.replace('{0}', rewardText)
                                    : leftTpl.replace('{0}', threshold - n).replace('{1}', rewardText);
                            }

                            async function check() {
                                try {
                                    const url = '/api/customer/' + custId + '/card/' + cId + '?shown=' + shownStamps;
                                    const res = await fetch(url, { cache: 'no-store' });
                                    if (!res.ok) return;
                                    const data = await res.json();
                                    if (gesperrt && data.willkommenOffen === false) {
                                        freischalten();
                                        if (typeof data.stamps === 'number') renderStamps(data.stamps);
                                        return;
                                    }
                                    if (typeof data.stamps === 'number' && data.stamps !== shownStamps) {
                                        renderStamps(data.stamps);
                                    }
                                } catch (e) {}
                            }

                            // Live-Push per SSE: neuer Stempel erscheint sofort, ohne aufs
                            // Polling zu warten. Faellt der Stream aus, laeuft das Polling weiter.
                            try {
                                var es = new EventSource('/api/customer/' + custId + '/card/' + cId + '/stream');
                                es.addEventListener('stamps', function (ev) {
                                    // Gesperrt: das Ereignis traegt nur den Stand (0), nicht
                                    // die Freischaltung - also nachfragen.
                                    if (gesperrt) { check(); return; }
                                    try {
                                        var d = JSON.parse(ev.data);
                                        if (typeof d.stamps === 'number' && d.stamps !== shownStamps) renderStamps(d.stamps);
                                    } catch (e) {}
                                });
                            } catch (e) {}

                            setInterval(check, 3000);
                            document.addEventListener('visibilitychange', function () { if (!document.hidden) check(); });
                            window.addEventListener('pageshow', check);
                            window.addEventListener('online', check);

                            // iPad (meldet sich als Mac) vorerst wie ein Rechner, siehe oben.
                            const isIOS = /iPad|iPhone|iPod/.test(navigator.userAgent);
                            const isAndroid = /Android/.test(navigator.userAgent);
                            const appleBtn = document.getElementById('apple-btn');
                            const googleBtn = document.getElementById('google-btn');
                            if (!isIOS && appleBtn) appleBtn.classList.add('hidden');
                            if (!isAndroid && googleBtn) googleBtn.classList.add('hidden');
                        </script>
                    </body>
                    </html>
                    """.formatted(
                    Texts.htmlAttrs(lang), escapeHtml(shopName), t(lang, "stamp.title"), safeCssColor(bgColor),
                    stempelFarbe(card.getStampColor(), bgColor),
                    logoUrl.isBlank() ? ""
                            : "<img src='" + escapeHtml(logoUrl) + "' class='shop-logo' alt='Logo'>",
                    escapeHtml(shopName),
                    escapeHtml(customer.getName()),
                    willkommenBox(lang, cc),
                    cc.isWillkommenOffen() ? " class=\"hidden\"" : "",
                    t(lang, "stamp.progress", stampsShown, threshold),
                    stampsHtml,
                    stamps >= threshold ? t(lang, "stamp.reward_ready", escapeHtml(card.getRewardText()))
                            : t(lang, "stamp.reward_left", threshold - stamps, escapeHtml(card.getRewardText())),
                    escapeHtml(applePassUrl), t(lang, "card.apple"),
                    googleLink.isBlank() ? ""
                            : "<a href='" + escapeHtml(googleLink) + "' class='btn-google' id='google-btn'>" +
                                    t(lang, "card.google") + "</a>",
                    stufenZeile(lang, card, cc) + bewertungsLink(lang, card.getShop())
                        + demoBlock(lang, card, customerId, cardId)
                        + rechtsZeile(lang) + sprachenLeiste(lang, "/karte/" + customerId + "/" + cardId),
                    // Parameter fuer das JS: custId, cId, threshold, rewardText (als JS-String), stamps
                    toJsString(customerId), toJsString(cardId), threshold,
                    toJsString(card.getRewardText()), stamps,
                    // Nur true oder false - nichts vom Laden landet hier im JS.
                    String.valueOf(cc.isWillkommenOffen()),
                    toJsString(t(lang, "stamp.progress")), toJsString(t(lang, "stamp.reward_ready")),
                    toJsString(t(lang, "stamp.reward_left")),
                    stempel.stream().map(LandingController::toJsString)
                            .collect(java.util.stream.Collectors.joining(","))
            );

            log.info("Landing-Karte geladen: customerCard={} card={} stamps={} threshold={}",
                    cc.getId(), cardId, stamps, threshold);

            // no-cache (NICHT no-store): der Browser darf die Seite im
            // Back-Forward-Cache halten, muss sie aber vor Benutzung neu
            // pruefen. "no-store" verbietet den bfcache komplett -> auf dem
            // iPhone wird die Seite bei jedem App-Wechsel voll neu geladen ->
            // kurzes weisses Aufblitzen ("Design verschwindet, kommt wieder").
            // Ein veralteter Zaehler ist kein Problem mehr: renderStamps() +
            // der pageshow/visibilitychange-Handler ziehen den Stand live nach.
            return ResponseEntity.ok()
                    .header(org.springframework.http.HttpHeaders.CACHE_CONTROL, "no-cache")
                    .body(kundenSeite(html, lang, bgColor, card.getShop().getNameColor()));

        } catch (Exception e) {
            return karteNichtGefunden(langParam, e);
        }
    }

    /**
     * Unbekannte Karte (oder unbekannter Kunde) auf der Kundenadresse:
     * dieselbe Hinweisseite wie beim NFC-Tippen, Sprache aus ?lang=, sonst
     * Deutsch - den Kunden kennt hier niemand. Die Fehlermeldung bleibt im
     * Log; frueher stand sie roh auf der Seite (samt IDs).
     *
     * 404 statt 200: Suchmaschinen und Link-Vorschauen sollen die Seite nicht
     * als Inhalt fuehren. Nichts im Frontend fragt diese Seiten ab - die
     * Anmeldeseite prueft eine gemerkte Karte ueber /karte-neu/vorhanden.
     * Unerwartete Fehler (kein NoSuchElementException) kommen als 500 und
     * mit Stacktrace ins Log, damit sie nicht als "nicht gefunden" untergehen.
     */
    static ResponseEntity<String> karteNichtGefunden(String langParam, Exception e) {
        // Guthabenkarte, die dieser Kunde nicht hat: sie entsteht nie durch einen Aufruf, also "gibt es nicht".
        boolean unbekannt = e instanceof java.util.NoSuchElementException
                || com.example.stemplekarte.service.GuthabenRegeln.NUR_AN_DER_KASSE.equals(e.getMessage());
        if (unbekannt) {
            log.info("Kundenseite: {}", e.getMessage());
        } else {
            log.error("Kundenseite: unerwarteter Fehler", e);
        }
        String lang = Texts.gewaehlt(langParam) != null ? Texts.gewaehlt(langParam) : Texts.STANDARD;
        // Bei 500 nicht "Karte gibt es nicht" sagen: sonst meldet sich ein Kunde mit
        // gueltiger Karte neu an und es entstehen doppelte Karten.
        String html = unbekannt
                ? HinweisSeite.html(lang, t(lang, "card.not_found"), t(lang, "card.not_found_text"), null, false, "")
                : HinweisSeite.html(lang, t(lang, "signup.err_generic"), t(lang, "card.server_error_text"), null, false, "");
        return ResponseEntity.status(unbekannt ? 404 : 500)
                .header(org.springframework.http.HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(MediaType.TEXT_HTML)
                .body(html);
    }

    // Neue Landing-Page für Kunden ohne ID
    // Zweite, kurze Adresse "/CARD-..." fuer die eigene Kundenadresse (config.KundenLink).
    @GetMapping(value = {"/karte-neu/{cardId}", "/{cardId:" + com.example.stemplekarte.config.KundenLink.KURZ_MUSTER + "}"},
            produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> newCustomerPage(@PathVariable String cardId,
                                                  @RequestParam(value = "lang", required = false) String langParam) {
        try {
            Card card = cardService.getById(cardId);
            // Standard Deutsch; die Leiste oben schaltet um (?lang=), und nur
            // eine ausdrueckliche Wahl wird beim Kunden gespeichert.
            String explizit = Texts.gewaehlt(langParam);
            String lang = explizit != null ? explizit : Texts.STANDARD;
            String shopName = card.getShop().getName();
            String bgColor = farbeVon(card);
            String logoUrl = logoVon(card);

            // Guthabenkarte: gibt es nur an der Kasse, hier kann sich niemand anmelden.
            if (card.isBalance()) {
                return GuthabenSeiten.nurAnDerKasse(new GuthabenSeiten.Sprache(lang, explizit),
                        com.example.stemplekarte.service.GutscheinService.LadenAnsicht.von(card));
            }

            // Laden gibt Karten ohne Anmeldung aus: eigene, kleine Seite mit
            // einem Knopf. Die Seite darunter bleibt fuer alle anderen Laeden
            // Zeichen fuer Zeichen wie bisher.
            if (card.getShop().isAnmeldungOhneMail()) {
                return ResponseEntity.ok()
                        .header(org.springframework.http.HttpHeaders.CACHE_CONTROL, "no-cache")
                        .body(kundenSeite(direktSeite(lang, explizit, card, cardId, shopName, bgColor, logoUrl)
                                // Auch ohne Anmeldung gehoert das Cookie in den normalen Tab.
                                .replace("<div class=\"error\" id=\"error\"></div>",
                                        normalerTabZeile(lang) + "<div class=\"error\" id=\"error\"></div>"), lang,
                                bgColor, card.getShop().getNameColor()));
            }

            String html = """
                    <!DOCTYPE html>
                    <html%s>
                    <head>
                        <meta charset="UTF-8">
                        <meta name="viewport" content="width=device-width, initial-scale=1.0">
                        <title>%s — %s</title>
                        <style>
                            * { margin: 0; padding: 0; box-sizing: border-box; }
                            body {
                                font-family: -apple-system, BlinkMacSystemFont, sans-serif;
                                background: #f5f5f7;
                                min-height: 100vh;
                                display: flex;
                                align-items: center;
                                justify-content: center;
                                padding: 20px;
                            }
                            .card {
                                background: %s;
                                border-radius: 20px;
                                padding: 28px;
                                width: 100%%;
                                max-width: 380px;
                                color: rgb(var(--ink));
                                box-shadow: 0 20px 60px rgba(0,0,0,0.3);
                            }
                            .header { display: flex; align-items: center; gap: 12px; margin-bottom: 24px; }
                            .logo { width: 50px; height: 50px; border-radius: 12px; object-fit: cover; }
                            .shop-name { font-size: 20px; font-weight: 600; }
                            .card-name { font-size: 13px; opacity: 0.75; margin-top: 2px; }
                            .info {
                                background: rgba(var(--ink),0.15);
                                border-radius: 12px;
                                padding: 16px;
                                margin-bottom: 20px;
                                text-align: center;
                            }
                            .info-title { font-size: 16px; font-weight: 600; margin-bottom: 6px; }
                            .info-text { font-size: 13px; opacity: 0.85; line-height: 1.5; }
                            .form { display: flex; flex-direction: column; gap: 12px; }
                            input[type=text], input[type=email], input[type=date], input[type=tel] {
                                padding: 12px 16px;
                                border-radius: 10px;
                                border: 1px solid rgba(var(--ink),0.25);
                                font-size: 15px;
                                outline: none;
                                width: 100%%;
                                color: inherit;
                                background: rgba(255,255,255,0.9);
                                color: #1a1a1a;
                            }
                            /* Zusatzfeld mit Beschriftung (ein date-Feld hat keinen Platzhalter) */
                            .feld { display: flex; flex-direction: column; gap: 6px; font-size: 13px; opacity: 0.95; }
                            /* Werbe-Checkbox: gut sicht- und bedienbar, aber unaufdringlich */
                            .consent {
                                display: flex;
                                gap: 10px;
                                align-items: flex-start;
                                font-size: 13px;
                                opacity: 0.95;
                                padding: 10px 4px;
                                line-height: 1.45;
                                cursor: pointer;
                            }
                            .consent input { width: 18px; height: 18px; margin-top: 2px; flex-shrink: 0; }
                            .btn {
                                padding: 14px;
                                border-radius: 12px;
                                border: none;
                                background: rgb(var(--ink));
                                color: rgb(var(--ink-gegen));
                                font-size: 15px;
                                font-weight: 600;
                                cursor: pointer;
                            }
                            /* "Karte holen" als zweite Wahl unter Google/Apple: nur Rahmen */
                            .btn.zweit {
                                background: transparent;
                                border: 1.5px solid rgb(var(--ink));
                                color: rgb(var(--ink));
                            }
                            .error {
                                background: rgba(255,0,0,0.2);
                                padding: 10px;
                                border-radius: 8px;
                                font-size: 13px;
                                text-align: center;
                                display: none;
                            }
                            .success {
                                display: none;
                                text-align: center;
                                padding: 8px 0 4px;
                            }
                            .success-icon { font-size: 48px; margin-bottom: 12px; }
                            /* Google und Apple: gross, volle Breite, ueber dem E-Mail-Weg */
                            .sozial { display: flex; flex-direction: column; align-items: center; gap: 12px; width: 100%%; }
                            .sozial-knoepfe { position: relative; display: flex; flex-direction: column; align-items: center; gap: 12px; width: 100%%; }
                            /* liegt ueber Google/Apple, solange ein Pflichtfeld fehlt */
                            .sperre { position: absolute; inset: 0; z-index: 5; cursor: pointer; display: none; }
                            input.fehlt { border: 2px solid #e5484d; box-shadow: 0 0 0 3px rgba(229,72,77,0.3); }
                            #appleid-signin { width: 100%%; max-width: 375px; height: 40px; cursor: pointer; }
                            .oder {
                                display: flex;
                                align-items: center;
                                gap: 12px;
                                width: 100%%;
                                margin-top: 4px;
                                font-size: 13px;
                                opacity: 0.8;
                                text-align: center;
                            }
                            .oder::before, .oder::after {
                                content: "";
                                flex: 1;
                                height: 1px;
                                background: rgba(var(--ink),0.3);
                            }
                            .success-title { font-size: 18px; font-weight: 700; margin-bottom: 8px; }
                            .success-text { font-size: 14px; opacity: 0.9; line-height: 1.6; }
                        </style>
                    </head>
                    <body>
                        <div class="card">
                            <div class="header">
                                %s
                                <div>
                                    <div class="shop-name">%s</div>
                                </div>
                            </div>
                            <div class="info">
                                <div class="info-title">%s</div>
                                <div class="info-text">%s</div>
                            </div>
                            <div class="error" id="error"></div>
                            <div class="form" id="form">
                                %s
                            </div>
                            <div class="success" id="success">
                                <div class="success-icon">📧</div>
                                <div class="success-title">%s</div>
                                <div class="success-text">%s</div>
                            </div>
                            %s
                            %s
                        </div>
                        <script>
                            const errFields = %s;
                            const errBirthday = %s;
                            const errPhone = %s;
                            const errGeneric = %s;
                            const CARD_ID = %s;
                            const GOOGLE_ERR = %s;
                            const APPLE_ERR = %s;
                            const LANG = %s;
                            // Google- und Apple-Knopf (nur wenn eingerichtet): der Anbieter liefert
                            // ein Token, der Server prueft es und schickt den Link zur Karte.
                            // Fehlt ein Pflichtfeld? Ein Geburtstag aus den letzten zwoelf Monaten
                            // zaehlt als leer (das iPhone setzt beim Antippen "heute" ein).
                            function pflichtFehlt() {
                                const bEl = document.getElementById('birthday')
                                const pEl = document.getElementById('phone')
                                if (bEl && bEl.dataset.required === '1') {
                                    const grenze = new Date()
                                    grenze.setFullYear(grenze.getFullYear() - 1)
                                    if (!bEl.value || new Date(bEl.value) > grenze) return { el: bEl, text: errBirthday }
                                }
                                if (pEl && pEl.dataset.required === '1' && !pEl.value.trim()) return { el: pEl, text: errPhone }
                                return null
                            }
                            // Zeigt auf das fehlende Feld: rot, in Sicht, mit Meldung. true = es fehlt etwas.
                            function pflichtZeigen() {
                                const errorEl = document.getElementById('error')
                                document.querySelectorAll('input.fehlt').forEach(function (el) { el.classList.remove('fehlt') })
                                const f = pflichtFehlt()
                                if (!f) return false
                                errorEl.style.display = 'block'
                                errorEl.textContent = f.text
                                f.el.classList.add('fehlt')
                                if (f.el.scrollIntoView) f.el.scrollIntoView({ behavior: 'smooth', block: 'center' })
                                return true
                            }
                            function sperreSetzen() {
                                const s = document.getElementById('sperre')
                                if (s) s.style.display = pflichtFehlt() ? 'block' : 'none'
                            }
                            function feldBeobachten(id) {
                                const el = document.getElementById(id)
                                if (!el) return
                                const neu = function () {
                                    el.classList.remove('fehlt')
                                    if (!pflichtFehlt()) document.getElementById('error').style.display = 'none'
                                    sperreSetzen()
                                }
                                el.addEventListener('input', neu)
                                el.addEventListener('change', neu)
                            }
                            feldBeobachten('birthday');
                            feldBeobachten('phone');
                            sperreSetzen();
                            async function sozialAnmeldung(url, daten, fehlerText) {
                                if (pflichtZeigen()) return
                                const errorEl = document.getElementById('error')
                                errorEl.style.display = 'none'
                                const bEl = document.getElementById('birthday')
                                const pEl = document.getElementById('phone')
                                try {
                                    const res = await fetch(url, {
                                        method: 'POST',
                                        headers: { 'Content-Type': 'application/json' },
                                        body: JSON.stringify(Object.assign({
                                            cardId: CARD_ID,
                                            language: LANG,
                                            marketingConsent: document.getElementById('consent').checked,
                                            birthday: bEl ? bEl.value : null,
                                            phone: pEl ? pEl.value.trim() : null
                                        }, daten))
                                    })
                                    const j = await res.json().catch(function () { return {} })
                                    if (!res.ok || !j.url) throw new Error(j.error || fehlerText)
                                    location.href = j.url
                                } catch (e) {
                                    errorEl.style.display = 'block'
                                    errorEl.textContent = (e && e.message) ? e.message : fehlerText
                                }
                            }
                            window.onGoogleCredential = function (r) {
                                return sozialAnmeldung('/karte-neu/register-google', { credential: r && r.credential }, GOOGLE_ERR)
                            }
                            // Apple nennt den Namen nur beim allerersten Mal, danach kommt nur das Token.
                            window.onAppleCredential = function (d) {
                                const a = d && d.authorization
                                const n = d && d.user && d.user.name
                                const name = n ? [n.firstName, n.lastName].filter(Boolean).join(' ') : null
                                return sozialAnmeldung('/karte-neu/register-apple', { credential: a && a.id_token, name: name }, APPLE_ERR)
                            }
                            window.appleFehler = function () {
                                const errorEl = document.getElementById('error')
                                errorEl.style.display = 'block'
                                errorEl.textContent = APPLE_ERR
                            };
                            async function getCard() {
                                const name = document.getElementById('name').value.trim()
                                const email = document.getElementById('email').value.trim()
                                const consent = document.getElementById('consent').checked
                                const errorEl = document.getElementById('error')
                                // Zusatzfelder nur, wenn der Laden sie abfragt (dann sind sie im Formular).
                                const bEl = document.getElementById('birthday')
                                const pEl = document.getElementById('phone')
                                const birthday = bEl ? bEl.value : null
                                const phone = pEl ? pEl.value.trim() : null

                                if (!name || !email) {
                                    errorEl.style.display = 'block'
                                    errorEl.textContent = errFields
                                    return
                                }
                                if (pflichtZeigen()) return

                                try {
                                    const res = await fetch('/karte-neu/register', {
                                        method: 'POST',
                                        headers: { 'Content-Type': 'application/json' },
                                        body: JSON.stringify({
                                            name, email,
                                            cardId: %s,
                                            language: LANG,
                                            marketingConsent: consent,
                                            birthday, phone
                                        })
                                    })
                                    if (!res.ok) {
                                        // Der Server sagt, was fehlt (Geburtstag, Nummer) - das anzeigen.
                                        let msg = errGeneric
                                        try { const j = await res.json(); if (j && j.error) msg = j.error } catch (e2) {}
                                        throw new Error(msg)
                                    }

                                    // Jede Anmeldung verlangt jetzt eine Mail-Bestätigung.
                                    // Immer den "Check deine Mails"-Screen zeigen — die
                                    // Weiterleitung zur Karte passiert über den Mail-Link.
                                    document.getElementById('form').style.display = 'none'
                                    document.getElementById('success').style.display = 'block'
                                } catch(e) {
                                    errorEl.style.display = 'block'
                                    errorEl.textContent = (e && e.message) ? e.message : errGeneric
                                }
                            }
                        </script>
                    </body>
                    </html>
                    """.formatted(
                    Texts.htmlAttrs(lang), escapeHtml(shopName), t(lang, "signup.title"), safeCssColor(bgColor),
                    logoUrl.isBlank() ? ""
                            : "<img src='" + escapeHtml(logoUrl) + "' class='logo' alt='Logo'>",
                    escapeHtml(shopName),
                    anmeldeTitel(lang, card),
                    anmeldeText(lang, card, sozialAktiv()),
                    anmeldeFormular(lang, card, shopName),
                    t(lang, "signup.sent_title"), t(lang, "signup.sent_text"),
                    bewertungsLink(lang, card.getShop()),
                    sprachenLeiste(lang, com.example.stemplekarte.config.KundenLink.anmeldePfad(cardId)),
                    toJsString(t(lang, "signup.err_fields")), toJsString(t(lang, "signup.err_birthday")),
                    toJsString(t(lang, "signup.err_phone")), toJsString(t(lang, "signup.err_generic")),
                    toJsString(cardId), toJsString(t(lang, "signup.google_error")),
                    toJsString(t(lang, "signup.apple_error")),
                    explizit != null ? toJsString(explizit) : "null",
                    // cardId steht in einer JS-Zeichenkette - toJsString
                    // liefert die Anfuehrungszeichen mit.
                    toJsString(cardId)
            );

            return ResponseEntity.ok(kundenSeite(html, lang, bgColor, card.getShop().getNameColor()));
        } catch (Exception e) {
            return karteNichtGefunden(langParam, e);
        }
    }

    /**
     * Anmeldeseite ohne Formular: ein Knopf "Karte holen".
     *
     * Ohne E-Mail erkennt der Server niemanden wieder. Deshalb merkt sich
     * die Seite die Kunden-ID im Browser (localStorage, je Karte) und leitet
     * beim naechsten Aufruf auf die vorhandene Karte weiter, statt eine
     * zweite, leere auszugeben. Vorher fragt sie den Server, ob es die Karte
     * noch gibt. Ist der Speicher gesperrt (privates Fenster) oder geleert,
     * gibt es eine neue Karte - das laesst sich ohne Anmeldung nicht aendern.
     *
     * Der Knopf ist Absicht: legte schon der Seitenaufruf eine Karte an,
     * erzeugte jede Link-Vorschau (WhatsApp, Suchmaschine) einen Kunden.
     */
    static String direktSeite(String lang, String explizit, Card card, String cardId,
                              String shopName, String bgColor, String logoUrl) {
        return """
                <!DOCTYPE html>
                <html%s>
                <head>
                    <meta charset="UTF-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <title>%s - %s</title>
                    <style>
                        * { margin: 0; padding: 0; box-sizing: border-box; }
                        body { font-family: -apple-system, BlinkMacSystemFont, sans-serif; background: #f5f5f7;
                               min-height: 100vh; display: flex; align-items: center; justify-content: center; padding: 20px; }
                        .card { background: %s; border-radius: 20px; padding: 28px; width: 100%%; max-width: 380px;
                                color: rgb(var(--ink)); box-shadow: 0 20px 60px rgba(0,0,0,0.3); }
                        .header { display: flex; align-items: center; gap: 12px; margin-bottom: 24px; }
                        .logo { width: 50px; height: 50px; border-radius: 12px; object-fit: cover; }
                        .shop-name { font-size: 20px; font-weight: 600; }
                        .info { background: rgba(var(--ink),0.15); border-radius: 12px; padding: 16px;
                                margin-bottom: 20px; text-align: center; }
                        .info-title { font-size: 16px; font-weight: 600; margin-bottom: 6px; }
                        .info-text { font-size: 13px; opacity: 0.85; line-height: 1.5; }
                        .form { display: none; flex-direction: column; gap: 12px; }
                        .btn { padding: 16px; border-radius: 12px; border: none; background: rgb(var(--ink));
                               color: rgb(var(--ink-gegen)); font-size: 16px; font-weight: 600; cursor: pointer; width: 100%%; }
                        .btn:disabled { opacity: 0.6; }
                        .error { background: rgba(255,0,0,0.2); padding: 10px; border-radius: 8px; font-size: 13px;
                                 text-align: center; display: none; margin-bottom: 12px; }
                    </style>
                </head>
                <body>
                    <div class="card">
                        <div class="header">
                            %s
                            <div><div class="shop-name">%s</div></div>
                        </div>
                        <div class="info">
                            <div class="info-title">%s</div>
                            <div class="info-text">%s</div>
                        </div>
                        <div class="error" id="error"></div>
                        <div class="form" id="form">
                            <button class="btn" id="btn" onclick="karteHolen()">%s</button>
                        </div>
                        %s
                        %s
                    </div>
                    <script>
                        const CARD_ID = %s;
                        const LANG = %s;
                        const ERR = %s;
                        const MERK = 'stampit_karte_' + CARD_ID;
                        function zeigKnopf() { document.getElementById('form').style.display = 'flex' }
                        function gemerkt() { try { return localStorage.getItem(MERK) } catch (e) { return null } }
                        // Zurueck-Taste: der Browser zeigt die Seite aus dem Zwischenspeicher,
                        // mit gesperrtem Knopf. Neu laden, dann greift die Weiterleitung.
                        window.addEventListener('pageshow', function (e) { if (e.persisted) location.reload() });
                        (async function () {
                            const alt = gemerkt()
                            if (!alt) { zeigKnopf(); return }
                            try {
                                const r = await fetch('/karte-neu/vorhanden/' + encodeURIComponent(alt) + '/' + encodeURIComponent(CARD_ID))
                                const j = await r.json()
                                if (r.ok && j.vorhanden === true) {
                                    location.replace('/karte/' + encodeURIComponent(alt) + '/' + encodeURIComponent(CARD_ID))
                                    return
                                }
                                // Nur bei einem klaren Nein vergessen - nicht bei einem Netzfehler.
                                if (r.ok && j.vorhanden === false) { try { localStorage.removeItem(MERK) } catch (e) {} }
                            } catch (e) {}
                            zeigKnopf()
                        })()
                        async function karteHolen() {
                            const knopf = document.getElementById('btn')
                            const errorEl = document.getElementById('error')
                            // Doppeltipp darf keine zwei Karten anlegen.
                            if (knopf.disabled) return
                            knopf.disabled = true
                            errorEl.style.display = 'none'
                            try {
                                const res = await fetch('/karte-neu/register-direkt', {
                                    method: 'POST',
                                    headers: { 'Content-Type': 'application/json' },
                                    body: JSON.stringify({
                                        cardId: CARD_ID,
                                        language: LANG
                                    })
                                })
                                const j = await res.json().catch(function () { return {} })
                                if (!res.ok || !j.url || !j.customerId) throw new Error(j.error || ERR)
                                try { localStorage.setItem(MERK, j.customerId) } catch (e) {}
                                location.href = j.url
                            } catch (e) {
                                errorEl.style.display = 'block'
                                errorEl.textContent = (e && e.message) ? e.message : ERR
                                knopf.disabled = false
                            }
                        }
                    </script>
                </body>
                </html>
                """.formatted(
                Texts.htmlAttrs(lang), escapeHtml(shopName), t(lang, "signup.title"), safeCssColor(bgColor),
                logoUrl.isBlank() ? "" : "<img src='" + escapeHtml(logoUrl) + "' class='logo' alt='Logo'>",
                escapeHtml(shopName),
                t(lang, "signup.headline"), t(lang, "signup.direct_text"),
                t(lang, "signup.button"),
                bewertungsLink(lang, card.getShop()) + rechtsZeile(lang),
                sprachenLeiste(lang, com.example.stemplekarte.config.KundenLink.anmeldePfad(cardId)),
                toJsString(cardId), explizit != null ? toJsString(explizit) : "null",
                toJsString(t(lang, "signup.err_generic")));
    }

    /**
     * "Bewerte uns bei Google", wenn der Laden einen Link hinterlegt hat,
     * sonst leer. Der Link kommt vom Laden und steht in einem Attribut -
     * deshalb escapeHtml; dass er mit https:// beginnt, prueft der
     * ShopService beim Speichern. Inline-Stil, damit die drei Seiten mit
     * ihren eigenen CSS-Bloecken nichts Neues lernen muessen.
     */
    static String bewertungsLink(com.example.stemplekarte.model.Shop shop) {
        return bewertungsLink(Texts.STANDARD, shop);
    }

    static String bewertungsLink(String lang, com.example.stemplekarte.model.Shop shop) {
        String url = shop != null ? shop.getGoogleReviewUrl() : null;
        if (url == null || url.isBlank()) return "";
        return "<a href='" + escapeHtml(url) + "' target='_blank' rel='noopener' class='review-link' "
                + "style='display:block;margin-top:14px;text-align:center;font-size:14px;"
                + "color:inherit;opacity:.85;text-decoration:underline'>"
                + t(lang, "card.review_google") + "</a>";
    }


    /**
     * Kundenseite einer Mitgliedskarte: Name, Mitglied seit, Besuche, die
     * Wallet-Knoepfe. Eigene, kleine Vorlage - die Stempel- und Punkteseiten
     * bleiben unangetastet.
     */
    private ResponseEntity<String> mitgliedSeite(CustomerCard cc, Card card, Customer customer,
                                                 String customerId, String cardId) {
        String shopName = card.getShop().getName();
        String bgColor = farbeVon(card);
        String logoUrl = logoVon(card);
        String googleLink = googleLink(customerId, cardId);
        String applePassUrl = baseUrl + "/api/customer/" + customerId + "/card/" + cardId + "/apple-pass";
        String seit = cc.getCreatedAt() != null
                ? java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")
                        .format(cc.getCreatedAt().atZone(java.time.ZoneId.of("Europe/Berlin")))
                : "";
        int besuche = cc.getStamps();
        String lang = Texts.sprache(customer, card.getShop());

        String html = """
                <!DOCTYPE html>
                <html%s>
                <head>
                    <meta charset="UTF-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <title>%s — %s</title>
                    <style>
                        * { margin: 0; padding: 0; box-sizing: border-box; }
                        body { font-family: -apple-system, BlinkMacSystemFont, sans-serif; background: #f5f5f7;
                               min-height: 100vh; display: flex; align-items: center; justify-content: center; padding: 20px; }
                        .card { background: %s; border-radius: 20px; padding: 28px; width: 100%%; max-width: 380px;
                                color: rgb(var(--ink)); box-shadow: 0 20px 60px rgba(0,0,0,0.3); }
                        .shop-header { display: flex; align-items: center; gap: 12px; margin-bottom: 24px; }
                        .shop-logo { width: 50px; height: 50px; border-radius: 12px; object-fit: cover; background: rgba(var(--ink),0.2); }
                        .shop-name { font-size: 20px; font-weight: 600; }
                        .card-name { font-size: 13px; opacity: 0.75; margin-top: 2px; }
                        .mitglied-label { font-size: 12px; opacity: 0.7; text-transform: uppercase; letter-spacing: 0.5px; }
                        .mitglied-name { font-size: 28px; font-weight: 800; line-height: 1.15; margin: 2px 0 18px; }
                        .zeile { display: flex; justify-content: space-between; font-size: 14px; padding: 8px 0;
                                 border-top: 1px solid rgba(var(--ink),0.15); }
                        .zeile b { font-weight: 700; }
                        .btn { display: block; text-align: center; padding: 14px; border-radius: 12px; font-weight: 600;
                               font-size: 15px; text-decoration: none; margin-top: 12px; }
                        .btn-apple { background: #000; color: #fff; }
                        .btn-google { background: #fff; color: #222; }
                    </style>
                </head>
                <body>
                    <div class="card">
                        <div class="shop-header">
                            %s
                            <div>
                                <div class="shop-name">%s</div>
                                <div class="card-name">%s</div>
                            </div>
                        </div>
                        <div class="mitglied-label">%s</div>
                        <div class="mitglied-name">%s</div>
                        <div class="zeile"><span>%s</span><b>%s</b></div>
                        <div class="zeile"><span>%s</span><b id="besuche">%d</b></div>
                        <a href="%s" class="btn btn-apple">%s</a>
                        %s
                        %s
                    </div>
                </body>
                </html>
                """.formatted(
                Texts.htmlAttrs(lang), escapeHtml(shopName), t(lang, "member.title"), safeCssColor(bgColor),
                logoUrl.isBlank() ? ""
                        : "<img src='" + escapeHtml(logoUrl) + "' class='shop-logo' alt='Logo'>",
                escapeHtml(shopName), escapeHtml(card.getName()), ohneName(customer) ? "" : t(lang, "member.label"),
                escapeHtml(customer.getName()), t(lang, "member.since"), seit, t(lang, "member.visits"), besuche,
                escapeHtml(applePassUrl), t(lang, "card.apple"),
                googleLink.isBlank() ? ""
                        : "<a href='" + escapeHtml(googleLink) + "' class='btn btn-google' id='google-btn'>" +
                                t(lang, "card.google") + "</a>",
                stufenZeile(lang, card, cc) + bewertungsLink(lang, card.getShop())
                        + demoBlock(lang, card, customerId, cardId)
                        + rechtsZeile(lang) + sprachenLeiste(lang, "/karte/" + customerId + "/" + cardId)
        );
        log.info("Landing-Mitgliedskarte geladen: customerCard={} card={} besuche={}", cc.getId(), cardId, besuche);
        return ResponseEntity.ok(kundenSeite(html, lang, bgColor, card.getShop().getNameColor()));
    }

    /**
     * Kundenseite einer 10er-Karte: Rest gross, Paketgroesse, genutzte
     * Besuche, Wallet-Knoepfe. Leer = Hinweis auf die Kasse.
     */
    private ResponseEntity<String> paketSeite(CustomerCard cc, Card card, Customer customer,
                                              String customerId, String cardId) {
        String shopName = card.getShop().getName();
        String bgColor = farbeVon(card);
        String logoUrl = logoVon(card);
        String googleLink = googleLink(customerId, cardId);
        String applePassUrl = baseUrl + "/api/customer/" + customerId + "/card/" + cardId + "/apple-pass";
        int rest = cc.getPaketRest();
        String lang = Texts.sprache(customer, card.getShop());
        String hinweis = rest > 0
                ? ""
                : "<div class='leer'>" + t(lang, cc.getPaketeGekauft() > 0 ? "package.used_up" : "package.none") + "</div>";

        String html = """
                <!DOCTYPE html>
                <html%s>
                <head>
                    <meta charset="UTF-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <title>%s — %s</title>
                    <style>
                        * { margin: 0; padding: 0; box-sizing: border-box; }
                        body { font-family: -apple-system, BlinkMacSystemFont, sans-serif; background: #f5f5f7;
                               min-height: 100vh; display: flex; align-items: center; justify-content: center; padding: 20px; }
                        .card { background: %s; border-radius: 20px; padding: 28px; width: 100%%; max-width: 380px;
                                color: rgb(var(--ink)); box-shadow: 0 20px 60px rgba(0,0,0,0.3); }
                        .shop-header { display: flex; align-items: center; gap: 12px; margin-bottom: 24px; }
                        .shop-logo { width: 50px; height: 50px; border-radius: 12px; object-fit: cover; background: rgba(var(--ink),0.2); }
                        .shop-name { font-size: 20px; font-weight: 600; }
                        .card-name { font-size: 13px; opacity: 0.75; margin-top: 2px; }
                        .rest-label { font-size: 12px; opacity: 0.7; text-transform: uppercase; letter-spacing: 0.5px; text-align: center; }
                        .rest { font-size: 64px; font-weight: 800; line-height: 1.05; text-align: center; margin: 4px 0 2px; }
                        .rest-einheit { font-size: 14px; opacity: 0.8; text-align: center; margin-bottom: 18px; }
                        .leer { background: rgba(var(--ink),0.12); border-radius: 12px; padding: 12px; font-size: 14px;
                                text-align: center; margin-bottom: 14px; }
                        .zeile { display: flex; justify-content: space-between; font-size: 14px; padding: 8px 0;
                                 border-top: 1px solid rgba(var(--ink),0.15); }
                        .zeile b { font-weight: 700; }
                        .btn { display: block; text-align: center; padding: 14px; border-radius: 12px; font-weight: 600;
                               font-size: 15px; text-decoration: none; margin-top: 12px; }
                        .btn-apple { background: #000; color: #fff; }
                        .btn-google { background: #fff; color: #222; }
                    </style>
                </head>
                <body>
                    <div class="card">
                        <div class="shop-header">
                            %s
                            <div>
                                <div class="shop-name">%s</div>
                                <div class="card-name">%s</div>
                            </div>
                        </div>
                        <div class="rest-label">%s</div>
                        <div class="rest" id="rest">%d</div>
                        <div class="rest-einheit">%s</div>
                        %s
                        <div class="zeile"><span>%s</span><b>%s</b></div>
                        <div class="zeile"><span>%s</span><b id="besuche">%d</b></div>
                        <div class="zeile"><span>%s</span><b>%s</b></div>
                        <a href="%s" class="btn btn-apple">%s</a>
                        %s
                        %s
                    </div>
                </body>
                </html>
                """.formatted(
                Texts.htmlAttrs(lang), escapeHtml(shopName), t(lang, "package.title"), safeCssColor(bgColor),
                logoUrl.isBlank() ? ""
                        : "<img src='" + escapeHtml(logoUrl) + "' class='shop-logo' alt='Logo'>",
                escapeHtml(shopName), escapeHtml(card.getName()), t(lang, "package.left"),
                rest, escapeHtml(PaketService.einheit(lang, card, rest)),
                hinweis,
                t(lang, "package.package"), escapeHtml(PaketService.paketText(lang, card)), t(lang, "package.used"), cc.getStamps(),
                ohneName(customer) ? "" : t(lang, "package.name"), escapeHtml(customer.getName()),
                escapeHtml(applePassUrl), t(lang, "card.apple"),
                googleLink.isBlank() ? ""
                        : "<a href='" + escapeHtml(googleLink) + "' class='btn btn-google' id='google-btn'>" +
                                t(lang, "card.google") + "</a>",
                stufenZeile(lang, card, cc) + bewertungsLink(lang, card.getShop())
                        + demoBlock(lang, card, customerId, cardId)
                        + rechtsZeile(lang) + sprachenLeiste(lang, "/karte/" + customerId + "/" + cardId)
        );
        log.info("Landing-10er-Karte geladen: customerCard={} card={} rest={}", cc.getId(), cardId, rest);
        return ResponseEntity.ok(kundenSeite(html, lang, bgColor, card.getShop().getNameColor()));
    }

    /**
     * Demo-Laden: Knopf "Nächster Schritt" auf der Kartenseite. Macht per
     * /api/public/demo/stempel, was an der Kasse passieren wuerde, zeigt die
     * Meldung und laedt die Seite neu. Nur bei Demo-Laeden im Markup.
     */
    static String demoBlock(String lang, Card card, String customerId, String cardId) {
        if (card == null || card.getShop() == null || !card.getShop().isDemo()) return "";
        // Knopftext und Fehlermeldung als data-Attribute: so landet kein
        // uebersetzter Text (mit Apostroph) roh im Inline-JS.
        String next = escapeHtml(t(lang, "card.demo_next"));
        return "<div class='demo' style='margin-top:18px;padding:14px;border-radius:12px;"
                + "background:rgba(255,255,255,.14);text-align:center;font-size:14px'>"
                + "<div style='font-weight:600;margin-bottom:6px'>" + t(lang, "card.demo_title") + "</div>"
                + "<div style='opacity:.9;margin-bottom:10px'>" + t(lang, "card.demo_text") + "</div>"
                + "<button type='button' id='demo-btn' data-cid='" + escapeHtml(customerId) + "' data-card='"
                + escapeHtml(cardId) + "' data-next='" + next + "' data-err='" + escapeHtml(t(lang, "card.demo_error")) + "' "
                + "onclick=\"var b=this;b.disabled=true;b.textContent='…';"
                + "fetch('/api/public/demo/stempel',{method:'POST',headers:{'Content-Type':'application/json'},"
                + "body:JSON.stringify({customerId:b.dataset.cid,cardId:b.dataset.card})})"
                + ".then(function(r){return r.json()}).then(function(j){"
                + "var m=document.getElementById('demo-msg');m.textContent=j.message||j.error||b.dataset.err;"
                + "if(j.action){setTimeout(function(){location.reload()},1500)}else{b.disabled=false;b.textContent=b.dataset.next}"
                + "}).catch(function(){b.disabled=false;b.textContent=b.dataset.next})\" "
                + "style='border:0;border-radius:8px;padding:9px 14px;font-size:14px;font-weight:600;"
                + "cursor:pointer;background:rgba(255,255,255,.92);color:#222'>" + next + "</button>"
                + "<div id='demo-msg' style='margin-top:8px;font-size:13px;opacity:.9'></div>"
                + "</div>";
    }

    /** Status-Zeile (Bronze, Silber, Gold) auf der Kartenseite, nur bei Karten mit Stufen. */
    static String stufenZeile(String lang, Card card, CustomerCard cc) {
        com.example.stemplekarte.service.Stufen.Stufe s = com.example.stemplekarte.service.Stufen.von(lang, card, cc);
        if (s == null) return "";
        return "<div class='stufe' style='margin-top:14px;text-align:center;font-size:14px;opacity:.9'>"
                + t(lang, "card.status") + "<b>"
                + escapeHtml(com.example.stemplekarte.service.Stufen.text(
                        lang, s, com.example.stemplekarte.service.Stufen.besuche(card, cc)))
                + "</b></div>";
    }


    /**
     * Zusatzfelder des Anmeldeformulars, je nach Ladeneinstellung. Aus = kein
     * Markup, das Formular bleibt wie bisher. data-required liest das JS der
     * Seite; der Server prueft es trotzdem noch einmal.
     */
    public static String anmeldeFelder(com.example.stemplekarte.model.Shop shop) {
        return anmeldeFelder(Texts.STANDARD, shop);
    }

    public static String anmeldeFelder(String lang, com.example.stemplekarte.model.Shop shop) {
        if (shop == null) return "";
        String optional = t(lang, "signup.optional");
        StringBuilder sb = new StringBuilder();
        String geb = shop.getSignupBirthday();
        if (!com.example.stemplekarte.model.Shop.FELD_AUS.equals(geb)) {
            boolean pflicht = com.example.stemplekarte.model.Shop.FELD_PFLICHT.equals(geb);
            sb.append("<label class='feld'><span>").append(t(lang, "signup.birthday")).append(pflicht ? "" : optional).append("</span>")
              .append("<input type='date' id='birthday' max='")
              .append(java.time.LocalDate.now(java.time.ZoneId.of("Europe/Berlin")))
              .append("' data-required='").append(pflicht ? "1" : "0").append("' /></label>");
        }
        String tel = shop.getSignupPhone();
        if (!com.example.stemplekarte.model.Shop.FELD_AUS.equals(tel)) {
            boolean pflicht = com.example.stemplekarte.model.Shop.FELD_PFLICHT.equals(tel);
            sb.append("<input type='tel' id='phone' maxlength='30' placeholder='")
              .append(escapeHtml(t(lang, "signup.phone"))).append(pflicht ? "" : optional)
              .append("' data-required='").append(pflicht ? "1" : "0").append("' />");
        }
        return sb.toString();
    }

    /** Sprache aus dem Formular, sonst Deutsch (fuer Fehlertexte beim Anmelden). */
    private static String seitenSprache(String language) {
        String l = Texts.gewaehlt(language);
        return l != null ? l : Texts.STANDARD;
    }

    /**
     * Leiste DE · EN · AR · TR. Jeder Link laedt dieselbe Seite mit ?lang=.
     * Inline-Stil, damit die fuenf Seiten mit ihren eigenen CSS-Bloecken
     * nichts Neues brauchen.
     */
    static String sprachenLeiste(String lang, String pfad) {
        String aktiv = Texts.norm(lang);
        StringBuilder sb = new StringBuilder("<div class='sprachen' style='display:flex;gap:14px;justify-content:center;"
                + "font-size:13px;margin-top:16px;opacity:.9'>");
        for (String l : Texts.LEISTE) {
            String url = pfad + "?lang=" + l;

            boolean ist = l.equals(aktiv);
            sb.append("<a href='").append(escapeHtml(url)).append("' hreflang='").append(l)
              .append("' style='color:inherit;text-decoration:").append(ist ? "none;font-weight:700" : "underline")
              .append("'>").append(l.toUpperCase(java.util.Locale.ROOT)).append("</a>");
        }
        return sb.append("</div>").toString();
    }

    /** Website mit Datenschutz und Impressum. Die Rechtstexte gibt es nur dort und nur auf Deutsch. */
    static final String WEBSITE = "https://www.stampit-app.de";

    private static String rechtsLinks(String lang) {
        String stil = "color:inherit;text-decoration:underline";
        return "<a href='" + WEBSITE + "/datenschutz' target='_blank' rel='noopener' hreflang='de' style='" + stil + "'>"
                + t(lang, "legal.privacy") + "</a> · "
                + "<a href='" + WEBSITE + "/impressum' target='_blank' rel='noopener' hreflang='de' style='" + stil + "'>"
                + t(lang, "legal.imprint") + "</a>";
    }

    /** "Datenschutz · Impressum" unten auf den Kundenseiten. */
    static String rechtsZeile(String lang) {
        return "<div class='recht' style='margin-top:14px;text-align:center;font-size:12px;opacity:.8'>"
                + rechtsLinks(lang) + "</div>";
    }

    /** Unter dem Knopf der Anmeldung: "Infos zu deinen Daten: Datenschutz · Impressum". */
    static String datenZeile(String lang) {
        return "<div class='recht' style='text-align:center;font-size:12px;opacity:.85;line-height:1.5'>"
                + t(lang, "legal.signup_hint") + " " + rechtsLinks(lang) + "</div>";
    }

    /** Kundenseite fertig machen: Hinweis fuer In-App-Browser, dann Farben (mitKontrast). */
    static String kundenSeite(String html, String lang, String bgColor, String nameColor) {
        return mitKontrast(html.replaceFirst("<div class=\"card\">",
                java.util.regex.Matcher.quoteReplacement("<div class=\"card\">" + inAppHinweis(lang))),
                bgColor, nameColor);
    }

    /**
     * Instagram, Facebook, WhatsApp oeffnen Links im eigenen Fenster (WebView).
     * Dort geht weder Apple Wallet (pkpass) noch "Weiter mit Google" (Google
     * sperrt eingebettete Fenster). Live-Fund 12.12.: Kunden tippten und es
     * passierte nichts. Die Erkennung laeuft im Browser (navigator.userAgent),
     * damit die Seite fuer alle gleich aus dem Server kommt. Im In-App-Fenster:
     * Hinweis oben, Google-Knopf weg, "Karte holen" per E-Mail wird der
     * Hauptknopf. Android bekommt zusaetzlich einen Link "In Chrome oeffnen".
     */
    static String inAppHinweis(String lang) {
        return inAppHinweisHtml(lang);
    }

    /**
     * Kennungen eingebauter Browser in navigator.userAgent: Instagram, Facebook,
     * WhatsApp, TikTok (BytedanceWebview, musical_ly), Snapchat, LinkedIn, LINE,
     * Twitter/X. Gilt gleich im Browser (JS-Regex) und im Test (Java-Regex);
     * "\\/" ist in beiden ein Schraegstrich. Chrome, Safari und Samsung Internet
     * tragen keine davon (InAppErkennungTest).
     */
    static final String IN_APP_MUSTER =
            "Instagram|FBAN|FBAV|FB_IAB|WhatsApp|BytedanceWebview|musical_ly|TikTok|Snapchat|LinkedInApp| Line\\/|Twitter";
    /** Opera auf iPhone/iPad: "OPT/" (aktuell) oder "OPiOS/" (alt). */
    static final String OPERA_IOS = "OPT\\/|OPiOS\\/";
    /**
     * Hinweis fuer Opera auf dem iPhone. Opera oeffnet keine Apple-Wallet-Karte
     * (.pkpass: "Adresse ungueltig") und reicht auch x-safari-https nicht an
     * Safari weiter (Live-Fund 18.12.). Was bleibt: Link kopieren, in Safari
     * einfuegen - dort kommt die Karte direkt. sichtbar = der Server weiss
     * schon, dass es Opera ist (WalletKnopf), sonst zeigt ihn operaKopieren.
     */
    static String operaHinweis(String lang, boolean sichtbar) {
        return "<div id='opera-ios' role='note' style='display:" + (sichtbar ? "block" : "none")
                + ";margin:18px 0;padding:12px 14px;border-radius:12px;"
                + "background:#FFF4CE;color:#4A3B00;font-size:13px;line-height:1.5;text-align:start' dir='auto'>"
                + escapeHtml(t(lang, "opera.hinweis"))
                + "<div id='opera-link' style='display:none;margin-top:8px;word-break:break-all;"
                + "-webkit-user-select:all;user-select:all;font-family:monospace'></div></div>";
    }

    /**
     * Skript-Anweisungen (ohne script-Tag, fuer ein bestehendes Skript mit
     * Nonce): bei Opera iOS wird jeder Apple-Wallet-Link zu "Link kopieren".
     * Klappt das Kopieren nicht, steht der Link markierbar im Hinweis.
     */
    static String operaKopieren(String lang) {
        return " (function () { var ua = navigator.userAgent || '';"
                + " if (!(/iPhone|iPad|iPod/.test(ua) && /" + OPERA_IOS + "/.test(ua))) return;"
                + " var KOP = '" + jsText(t(lang, "opera.kopieren")) + "', OK = '" + jsText(t(lang, "opera.kopiert")) + "';"
                + " function los() { var n = 0; document.querySelectorAll('a[href]').forEach(function (a) {"
                + " if (!/^https:\\/\\/.*(\\/apple-pass|\\/apple)$/.test(a.href)) return;"
                + " n++; var url = a.href; a.textContent = KOP;"
                + " a.addEventListener('click', function (e) { e.preventDefault();"
                + " var zeig = function () { var c = document.getElementById('opera-link');"
                + " if (c) { c.textContent = url; c.style.display = 'block';"
                + " if (c.scrollIntoView) c.scrollIntoView({ block: 'center' }); } };"
                + " try { navigator.clipboard.writeText(url).then(function () { a.textContent = OK; zeig(); }, zeig); }"
                + " catch (x) { zeig(); } }); });"
                + " if (n) { var h = document.getElementById('opera-ios'); if (h) h.style.display = 'block'; } }"
                + " if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', los); else los(); })();";
    }

    /**
     * Unter "Wir erkennen dich nicht" (Selbst-Scan, NFC): welcher Browser
     * gerade offen ist und warum er den Kunden nicht kennt. Das Kunden-Cookie
     * gilt nur im Browser, in dem die Karte geholt wurde; die Kamera oeffnet
     * aber den Standard-Browser (Live-Fund 18.12.: Brave). Erkennung im
     * Browser, Brave nur per navigator.brave (Kennung wie Chrome).
     */
    static String browserHinweis(String lang) {
        return "<div id='browser-hinweis' role='note' dir='auto' style='display:none;margin:22px auto 0;max-width:340px;"
                + "padding:12px 14px;border-radius:12px;background:rgba(255,255,255,0.16);font-size:14px;"
                + "line-height:1.5;text-align:start'></div>"
                + "<script>(function () { var ua = navigator.userAgent || '', n = '';"
                + " if (navigator.brave) n = 'Brave';"
                + " else if (/OPR\\/|OPT\\/|OPiOS\\//.test(ua)) n = 'Opera';"
                + " else if (/EdgA\\/|EdgiOS\\/|Edg\\//.test(ua)) n = 'Edge';"
                + " else if (/SamsungBrowser/.test(ua)) n = 'Samsung Internet';"
                + " else if (/DuckDuckGo|Ddg\\//.test(ua)) n = 'DuckDuckGo';"
                + " else if (/FxiOS|Firefox\\//.test(ua)) n = 'Firefox';"
                + " else if (/CriOS|Chrome\\//.test(ua)) n = 'Chrome';"
                + " else if (/Safari\\//.test(ua)) n = 'Safari';"
                + " if (!n) return;"
                + " var t = '" + jsText(t(lang, "browser.hinweis")) + "'.split('{0}').join(n);"
                + " if (n === 'Opera' && /iPhone|iPad|iPod/.test(ua)) t += ' ' + '" + jsText(t(lang, "browser.opera_ios")) + "';"
                + " var b = document.getElementById('browser-hinweis'); b.textContent = t; b.style.display = 'block'; })();</script>";
    }

    /** Text in einem JS-String mit einfachen Anfuehrungszeichen, auch sicher im script-Tag. */
    static String jsText(String s) {
        return s.replace("\\", "\\\\").replace("'", "\\'").replace("<", "\\u003c").replace("\n", " ");
    }

    /** Android-WebView in fremden Apps: "; wv)" in der Kennung. */
    static final String ANDROID_WEBVIEW = "; wv\\)";

    /** Dieselbe Entscheidung wie das Skript in inAppHinweis, fuer Tests. */
    static boolean istInApp(String ua) {
        if (ua == null) return false;
        boolean android = ua.contains("Android");
        return java.util.regex.Pattern.compile(IN_APP_MUSTER).matcher(ua).find()
                || (android && java.util.regex.Pattern.compile(ANDROID_WEBVIEW).matcher(ua).find());
    }

    private static String inAppHinweisHtml(String lang) {
        return "<div id='inapp' role='note' style='display:none;margin-bottom:18px;padding:12px 14px;border-radius:12px;"
                + "background:#FFF4CE;color:#4A3B00;font-size:13px;line-height:1.5;text-align:start'>"
                + "<div style='font-weight:700;margin-bottom:4px'>" + t(lang, "inapp.title") + "</div>"
                + "<div id='inapp-ios' style='display:none'>" + t(lang, "inapp.ios") + "</div>"
                + "<div id='inapp-android' style='display:none'>" + t(lang, "inapp.android") + "</div>"
                + "<a id='inapp-chrome' href='#' style='display:none;margin-top:8px;padding:8px 12px;border-radius:8px;"
                + "background:#4A3B00;color:#fff;text-decoration:none;font-weight:600'>" + t(lang, "inapp.chrome") + "</a>"
                + "</div>"
                + operaHinweis(lang, false)
                + "<script>(function () {"
                + " var ua = navigator.userAgent || '';"
                + " var android = /Android/.test(ua);"
                + " var inApp = /" + IN_APP_MUSTER + "/.test(ua) || (android && /" + ANDROID_WEBVIEW + "/.test(ua));"
                // Opera auf dem iPhone: weder .pkpass noch x-safari-https (Live-Fund 18.12.)
                + operaKopieren(lang)
                + " if (!inApp) return;"
                + " document.documentElement.classList.add('inapp');"
                + " document.getElementById('inapp').style.display = 'block';"
                // Nur die Anleitung: Android-Schritte auf Android, sonst die fuer iPhone/iPad.
                + " document.getElementById(android ? 'inapp-android' : 'inapp-ios').style.display = 'block';"
                + " if (android) { var a = document.getElementById('inapp-chrome');"
                + " a.href = 'intent://' + location.host + location.pathname + location.search"
                // Ohne Chrome oeffnet Android die Seite ueber browser_fallback_url im Standard-Browser.
                + " + '#Intent;scheme=https;package=com.android.chrome;S.browser_fallback_url='"
                + " + encodeURIComponent(location.href) + ';end';"
                + " a.style.display = 'inline-block'; }"
                // Anmeldung: ohne Google-Knopf (und ohne Apple) bliebe nur die Trennzeile stehen.
                + " document.addEventListener('DOMContentLoaded', function () {"
                + " if (!document.getElementById('appleid-signin')) {"
                + " var s = document.querySelector('.sozial'); if (s) s.style.display = 'none'; }"
                + " var k = document.querySelector('.btn.zweit'); if (k) k.classList.remove('zweit'); });"
                + " })();</script>";
    }

    /** Ist Google oder Apple eingerichtet? Dann stehen die zwei Knoepfe oben. */
    boolean sozialAktiv() {
        return (googleAnmeldung != null && googleAnmeldung.aktiv())
                || (appleAnmeldung != null && appleAnmeldung.aktiv());
    }

    /**
     * Inhalt des Anmeldeformulars. Ohne Google/Apple wie bisher: Name, E-Mail,
     * Zusatzfelder, Werbe-Haken, "Karte holen". Mit Google/Apple (User
     * 2026-11-10, Entwurf A): die zwei Knoepfe gross und oben, der E-Mail-Weg
     * darunter als zweite Wahl. Zusatzfelder und Werbe-Haken stehen dann ueber
     * den Knoepfen, weil auch die Google-/Apple-Anmeldung sie mitschickt - ein
     * Tipp auf den Knopf meldet sofort an, danach kaeme niemand mehr dran.
     */
    String anmeldeFormular(String lang, Card card, String shopName) {
        String name = "<input type=\"text\" id=\"name\" placeholder=\"" + t(lang, "signup.name") + "\" required />\n";
        String email = "<input type=\"email\" id=\"email\" placeholder=\"" + t(lang, "signup.email") + "\" required />\n";
        String felder = anmeldeFelder(lang, card.getShop()) + "\n";
        String haken = "<label class=\"consent\"><input type=\"checkbox\" id=\"consent\" /><span>"
                + t(lang, "signup.consent", escapeHtml(shopName)) + "</span></label>\n";
        // Name und E-Mail werden abgefragt: der Hinweis auf Datenschutz und
        // Impressum steht deshalb direkt unter dem Knopf (Live-Fund 12.12.).
        if (!sozialAktiv()) {
            return name + email + felder + haken + karteHolenKnopf(lang, "btn") + datenZeile(lang)
                    + normalerTabZeile(lang);
        }
        return felder + haken + sozialBlock(lang) + "\n" + name + email + karteHolenKnopf(lang, "btn zweit")
                + datenZeile(lang) + normalerTabZeile(lang);
    }

    /**
     * NFC und Selbst-Scan erkennen den Kunden am Cookie dieser Adresse. Ein
     * privater Tab verliert es beim Schliessen, und erkennen laesst er sich
     * nicht zuverlaessig - also ein deutlicher Hinweis, keine Sperre.
     * Nur mit eingeschaltetem NFC: sonst gibt es kein Cookie.
     */
    private String normalerTabZeile(String lang) {
        if (!nfcEnabled || nfcCookieSecret == null || nfcCookieSecret.isBlank()) return "";
        return "<div class='normal-tab' style='text-align:center;font-size:13px;font-weight:600;"
                + "line-height:1.45;margin-top:4px'>" + escapeHtml(t(lang, "signup.normal_tab")) + "</div>";
    }

    private static String karteHolenKnopf(String lang, String klassen) {
        return "<button class=\"" + klassen + "\" onclick=\"getCard()\">" + t(lang, "signup.button") + "</button>";
    }

    /**
     * "Weiter mit Google / Apple": gross und in voller Breite ueber dem
     * E-Mail-Weg (User 2026-11-10; vorher klein darunter), nur mit
     * GOOGLE_CLIENT_ID bzw. APPLE_LOGIN_CLIENT_ID. Darunter die Trennzeile
     * "oder mit E-Mail". Beide Skripte rendern ihren Knopf selbst und rufen
     * window.onGoogleCredential / onAppleCredential.
     */
    String sozialBlock(String lang) {
        boolean google = googleAnmeldung != null && googleAnmeldung.aktiv();
        boolean apple = appleAnmeldung != null && appleAnmeldung.aktiv();
        if (!google && !apple) return "";
        // Die Sperre liegt nur ueber den zwei Knoepfen und nur, solange ein
        // Pflichtfeld fehlt: der Tipp zeigt dann auf das Feld, statt erst durch
        // das Google-/Apple-Fenster zu fuehren und danach zu scheitern.
        return "<div class='sozial'>"
                + "<div class='sozial-knoepfe'>"
                + (google ? googleKnopf(lang) : "")
                + (apple ? appleKnopf(lang) : "")
                + "<div class='sperre' id='sperre' onclick='pflichtZeigen()'></div>"
                + "</div>"
                + "<div class='oder'>" + t(lang, "signup.oder") + "</div>"
                + "</div>";
    }

    /**
     * Google nimmt die Breite nur in festen Pixeln (hoechstens 400). Deshalb
     * setzt ein kleines Skript sie auf die Breite der Karte, bevor Googles
     * Skript laedt - das steht darum NACH dem Knopf. Ohne Skript bleibt 280.
     */
    private String googleKnopf(String lang) {
        // Im In-App-Fenster (inAppHinweis setzt html.inapp) sperrt Google die Anmeldung: Knopf weg.
        return "<style>html.inapp .g_id_signin, html.inapp #g_id_onload { display: none !important; }</style>"
                + "<div id='g_id_onload' data-client_id='" + escapeHtml(googleAnmeldung.clientId())
                + "' data-callback='onGoogleCredential' data-auto_prompt='false' data-context='signup'></div>"
                + "<div class='g_id_signin' data-type='standard' data-size='large' data-width='280' data-shape='pill' "
                + "data-text='continue_with' data-logo_alignment='center' data-locale='" + Texts.norm(lang) + "'></div>"
                + "<script>var gKnopf = document.querySelector('.g_id_signin');"
                + " var gBreite = gKnopf ? Math.floor(gKnopf.parentNode.clientWidth) : 0;"
                + " if (gBreite) gKnopf.setAttribute('data-width', String(Math.max(200, Math.min(400, gBreite))));</script>"
                + "<script src='https://accounts.google.com/gsi/client' async defer></script>";
    }

    /** Die Sprache von Apples Skript steckt im Pfad. */
    static String appleLocale(String lang) {
        return switch (Texts.norm(lang)) {
            case "en" -> "en_US";
            case "ar" -> "ar_SA";
            case "tr" -> "tr_TR";
            default -> "de_DE";
        };
    }

    /**
     * Apples Skript laedt asynchron und meldet sich per onload; dann init mit
     * Popup. Abbruch durch den Kunden ist kein Fehler.
     */
    private String appleKnopf(String lang) {
        return "<div id='appleid-signin' data-color='black' data-border='false' data-type='continue' "
                + "data-mode='center-align' data-width='100%' data-height='40' data-border-radius='50'></div>"
                // "Fehler schon beim Laden" (User 2026-11-08) war kein Apple-Ereignis, sondern ein
                // fehlendes Semikolon vor "(function" in der Seite (siehe newCustomerPage). Der
                // Schutz "Fehler nur nach Beruehrung" ist deshalb wieder raus - er haette echte
                // Fehler verschlucken koennen.
                + "<script>window.appleInit = function () {"
                + " AppleID.auth.init({ clientId: " + toJsString(appleAnmeldung.clientId())
                + ", scope: 'name email', redirectURI: window.location.origin + '/karte-neu/apple', usePopup: true });"
                + " document.addEventListener('AppleIDSignInOnSuccess', function (e) { window.onAppleCredential(e.detail) });"
                + " document.addEventListener('AppleIDSignInOnFailure', function (e) {"
                + " var f = e && e.detail && e.detail.error;"
                + " if (f && f !== 'popup_closed_by_user' && f !== 'user_cancelled_authorize') window.appleFehler() }) }</script>"
                + "<script src='https://appleid.cdn-apple.com/appleauth/static/jsapi/appleid/1/" + appleLocale(lang)
                + "/appleid.auth.js' async onload='appleInit()'></script>";
    }

    /** Ohne Angebot steht hier wortgleich der bisherige Text. */
    static String anmeldeTitel(String lang, Card card) {
        return card.isWillkommenAktiv()
                ? "🎁 " + escapeHtml(card.getWillkommenText())
                : t(lang, "signup.headline");
    }

    static String anmeldeText(String lang, Card card) {
        return anmeldeText(lang, card, false);
    }

    /** schnell = Google/Apple stehen oben; dann verlangt der Text nicht mehr Name und E-Mail. */
    static String anmeldeText(String lang, Card card, boolean schnell) {
        String key = card.isWillkommenAktiv() ? "signup.text_gift" : "signup.text";
        return t(lang, schnell ? key + "_schnell" : key);
    }

    /**
     * Geschenk-Box der gesperrten Kundenseite, leer ohne Sperre. Der Text
     * kommt vom Laden und wird deshalb escaped.
     */
    static String willkommenBox(String lang, CustomerCard cc) {
        if (!cc.isWillkommenOffen()) return "";
        String geschenk = cc.getWillkommenText() != null ? cc.getWillkommenText() : Card.WILLKOMMEN_STANDARD;
        return "<div class=\"welcome-box\" id=\"welcome-box\">"
                + "<div class=\"welcome-icon\">🎁</div>"
                + "<div class=\"welcome-title\">" + escapeHtml(geschenk) + "</div>"
                + "<div class=\"welcome-text\">" + t(lang, "stamp.welcome_text") + "</div>"
                + "</div>";
    }

    /**
     * Logo und Farbe kommen seit dem Karten-Design von der Karte, wie im
     * Wallet-Pass. Der Laden ist nur noch der Rueckfall fuer alte Karten.
     */
    static String logoVon(Card card) {
        if (card.getLogoUrl() != null && !card.getLogoUrl().isBlank()) return card.getLogoUrl();
        String shopLogo = card.getShop().getLogoUrl();
        return shopLogo != null ? shopLogo : "";
    }

    /**
     * Inhalt der gefuellten Felder als HTML: die eigenen Bilder der Karte
     * (wechseln sich ab wie im Wallet-Pass), sonst das gewaehlte Symbol, ohne
     * oder mit unbekanntem Symbol die Tasse. Nie leer. Vom Laden kommt nur die
     * Bild-Adresse in die Seite: nur https und escaped.
     */
    static List<String> stempelInhalte(Card card) {
        if ("upload".equalsIgnoreCase(card.getStampIconType())) {
            List<String> bilder = card.getStampIconListe().stream()
                    .filter(com.example.stemplekarte.service.BildUrl::istHttps)
                    .map(url -> "<img src='" + escapeHtml(url) + "' alt=''>")
                    .toList();
            if (!bilder.isEmpty()) return bilder;
        }
        String form = switch (card.getStampPreset().toLowerCase(java.util.Locale.ROOT)) {
            case "star" -> "<path d='M12 1.5l3.2 6.9 7.5.9-5.5 5.2 1.4 7.5L12 18.3 5.4 22l1.4-7.5L1.3 9.3l7.5-.9z'/>";
            case "heart" -> "<path d='M12 21.5C5 16 1.5 12.5 1.5 8.2 1.5 5 4 2.8 6.8 2.8c2.1 0 4 1.1 5.2 3 1.2-1.9 3.1-3 5.2-3 2.8 0 5.3 2.2 5.3 5.4 0 4.3-3.5 7.8-10.5 13.3z'/>";
            case "dot" -> "<circle cx='12' cy='12' r='11'/>";
            case "square" -> "<rect x='2' y='2' width='20' height='20' rx='4.5'/>";
            default -> null;
        };
        return List.of(form == null ? "☕" : "<svg viewBox='0 0 24 24' aria-hidden='true'>" + form + "</svg>");
    }

    /**
     * Farbe des Symbols auf dem gefuellten Feld. Das Feld ist hell oder dunkel
     * (--ink). Passt die Stempelfarbe nicht dazu, nimmt die Seite die
     * Kartenfarbe - die hebt sich davon immer ab, danach ist --ink gewaehlt.
     */
    static String stempelFarbe(String stampColor, String bgColor) {
        return safeCssColor(inkFuer(stampColor).equals(inkFuer(bgColor)) ? stampColor : bgColor);
    }

    static String farbeVon(Card card) {
        String farbe = card.getColorBackground();
        return (farbe != null && !farbe.isBlank()) ? farbe : card.getShop().getColorBackground();
    }

    /**
     * Schrift und helle Elemente der Kundenseiten laufen ueber --ink. Auf
     * einer hellen Karte waere weisse Schrift unlesbar - deshalb nimmt die
     * Seite je nach Kartenfarbe Weiss oder Dunkel, was mehr Kontrast hat.
     */
    static String mitKontrast(String html, String bgColor) {
        return mitKontrast(html, bgColor, null);
    }

    /**
     * Wie oben, dazu die eigene Farbe des Ladennamens, falls gesetzt. Nur
     * eine strenge Hex-Farbe kommt in die Seite - der Wert stammt vom Laden.
     */
    static String mitKontrast(String html, String bgColor, String nameColor) {
        if (nameColor != null && nameColor.matches("#[0-9A-Fa-f]{6}")) {
            html = html.replaceFirst("</head>",
                    "<style>.shop-name { color: " + nameColor + "; }</style></head>");
        }
        return mitKontrastNurInk(html, bgColor);
    }

    /** Kunde ohne Namen (Karte ohne Anmeldung)? Dann fallen die Namenszeilen weg. */
    private static boolean ohneName(Customer customer) {
        String name = customer != null ? customer.getName() : null;
        return name == null || name.isBlank();
    }

    private static String mitKontrastNurInk(String html, String bgColor) {
        // Kunde ohne Namen: keine leere Namenszeile stehen lassen (nur das
        // Symbol bzw. eine Zeile ohne Beschriftung und Wert).
        html = html.replace("<div class=\"customer-name\">👤 </div>", "")
                .replace("<div class=\"zeile\"><span></span><b></b></div>", "");
        String ink = inkFuer(bgColor);
        String gegen = ink.equals("255,255,255") ? "26,26,46" : "255,255,255";
        return html.replaceFirst("<body>",
                "<body style=\"--ink: " + ink + "; --ink-gegen: " + gegen + "\">");
    }

    /** "255,255,255" oder "26,26,46" - je nachdem, was auf bgColor besser lesbar ist. */
    static String inkFuer(String bgColor) {
        String hex = safeCssColor(bgColor).substring(1);
        if (hex.length() == 3 || hex.length() == 4) {
            hex = "" + hex.charAt(0) + hex.charAt(0) + hex.charAt(1) + hex.charAt(1)
                    + hex.charAt(2) + hex.charAt(2);
        }
        if (hex.length() < 6) return "255,255,255";
        double l = helligkeit("#" + hex);
        double gegenWeiss = 1.05 / (l + 0.05);
        double gegenDunkel = (l + 0.05) / (0.0115 + 0.05);
        return gegenWeiss >= gegenDunkel ? "255,255,255" : "26,26,46";
    }

    /** Relative Leuchtdichte (WCAG) einer Farbe mit mindestens sechs Hex-Stellen. */
    static double helligkeit(String hex) {
        return 0.2126 * kanal(hex.substring(1, 3))
                + 0.7152 * kanal(hex.substring(3, 5))
                + 0.0722 * kanal(hex.substring(5, 7));
    }

    private static double kanal(String hex) {
        double c = Integer.parseInt(hex, 16) / 255.0;
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

}