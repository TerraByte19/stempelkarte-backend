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

    /** Stripe: Bezahlseite laeuft 30 Minuten bis 24 Stunden; 5 Minuten Puffer fuer Uhr und vorherige Stripe-Aufrufe. */
    static final Duration BEZAHLSEITE_GILT = Duration.ofMinutes(35);

    /** Stripe verlangt, dass ein Gratis-Zeitraum mindestens 48 Stunden laeuft. */
    private static final Duration TEST_MINDESTENS = Duration.ofHours(49);

    private static final DateTimeFormatter DATUM =
            DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.of("Europe/Berlin"));

    private final StripeApi api;
    private final ZahlungBuchung buchung;
    private final ShopRepository shops;
    private final EmailService mail;
    private final BetreiberHinweisService hinweise;
    private final ZahlungsmittelAbgleich zahlungsmittel;
    private final ObjectMapper json;
    private final String webhookGeheimnis;
    private final String steuersatz;
    private final Set<String> testLaeden;
    /** Ziel der Mails: „Dein Preis“ auf der Website. */
    private final String preisUrl;
    /**
     * Rueckkehr von Stripe (Bezahlseite, Kundenportal) auf /zahlung/fertig.
     * Eigene Seite ohne Login-Pflicht: Auf dem iPhone oeffnet Stripe
     * ausserhalb der PWA, das Fenster dort kennt den Login der App nicht.
     * Die Domain ist die, von der der Laden kam (RueckkehrAdresse).
     */
    private final RueckkehrAdresse rueckkehr;
    private final Set<String> produkteDa = ConcurrentHashMap.newKeySet();

    // Mails gehen nach der Antwort an Stripe raus. Tests setzen Runnable::run.
    private Executor nachher = aufgabe -> Thread.startVirtualThread(aufgabe);

    public ZahlungService(StripeApi api, ZahlungBuchung buchung, ShopRepository shops,
                          EmailService mail, BetreiberHinweisService hinweise,
                          ZahlungsmittelAbgleich zahlungsmittel, ObjectMapper json,
                          @Value("${stempelkarte.stripe.webhook-secret:}") String webhookGeheimnis,
                          @Value("${stempelkarte.stripe.tax-rate:}") String steuersatz,
                          @Value("${stempelkarte.stripe.test-shops:}") String testLaeden,
                          @Value("${FRONTEND_URL:https://stempelkarte-frontend.vercel.app}") String frontendUrl) {
        this.api = api;
        this.buchung = buchung;
        this.shops = shops;
        this.mail = mail;
        this.hinweise = hinweise;
        this.zahlungsmittel = zahlungsmittel;
        this.json = json;
        this.webhookGeheimnis = webhookGeheimnis == null ? "" : webhookGeheimnis.strip();
        this.steuersatz = steuersatz == null ? "" : steuersatz.strip();
        this.testLaeden = Arrays.stream((testLaeden == null ? "" : testLaeden).split(","))
                .map(String::strip).filter(s -> !s.isEmpty()).collect(Collectors.toUnmodifiableSet());
        // FRONTEND_URL kann eine Liste sein (CORS); die erste ist die App.
        this.rueckkehr = new RueckkehrAdresse(frontendUrl);
        this.preisUrl = rueckkehr.kanonisch() + EmailService.PREIS_PFAD;
    }

    /** /zahlung/fertig auf der Domain basis (aus RueckkehrAdresse, nie ungeprueft). */
    private static String rueckkehrUrl(String basis, String ergebnis) {
        return basis + "/zahlung/fertig?ergebnis=" + ergebnis;
    }

    void setNachher(Executor nachher) { this.nachher = nachher; }

    // Ruecklastschrift-Gebuehr an den Laden weitergeben. Null (von Hand
    // gebaute Instanz in Tests) = aus.
    private RuecklastschriftGebuehr gebuehr;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setGebuehr(RuecklastschriftGebuehr gebuehr) { this.gebuehr = gebuehr; }

    // ── Wer darf ────────────────────────────────────────────────────────

    /**
     * Der Laden kann seine Zahlung selbst einrichten: Listenpreis, Filialen
     * oder fester Preis des Admins. Nicht bei "auf Anfrage" (Kette, ab drei
     * Standorten) und nicht bei festem Preis 0 Euro - da gibt es nichts zu zahlen.
     */
    public boolean moeglich(Shop shop) {
        // Konto wird geloescht: keine Bezahlseite mehr (checkout gibt dann 409).
        if (shop.getLoeschungBeantragtAm() != null) return false;
        if (!api.bereit()) return false;
        if (!api.live() && !testLaeden.contains(shop.getId())) return false;
        Preis.Ergebnis preis = Preis.fuer(shop);
        return switch (preis.art()) {
            case NORMAL, FILIALEN -> true;
            case FEST -> preis.cent() != null && preis.cent() > 0;
            case ANFRAGE -> false;
        };
    }

    /**
     * Monatlicher Listenpreis der Zeile PRODUKT_ABO: der feste Preis des
     * Admins (deckt alles ab, auch Filialen) oder der eine Preis fuer alle.
     */
    static int grundCent(Shop shop) {
        Preis.Ergebnis preis = Preis.fuer(shop);
        return preis.art() == Preis.Art.FEST && preis.cent() != null ? preis.cent() : Preis.GRUND_CENT;
    }

    /** Anzahl der Zeile PRODUKT_FILIALE: nur bei Art FILIALEN, sonst keine Zeile. */
    static int weitereFilialen(Shop shop) {
        return Preis.fuer(shop).art() == Preis.Art.FILIALEN ? Math.max(0, shop.getMaxOrte()) : 0;
    }

    /**
     * Konto loeschen: das Abo bei Stripe sofort beenden, nicht erst zum
     * Ende des Zeitraums. true = nichts mehr offen (beendet, schon weg oder
     * nie eins gehabt). false = Stripe hat abgelehnt, der Betreiber muss von
     * Hand kuendigen (KontoLoeschung schreibt ihm).
     *
     * Nur der Aufruf bei Stripe, der Laden wird hier nicht gespeichert: er
     * kommt aus einer schon beendeten Transaktion, und ihn so zu speichern
     * schriebe ueber, was eine Stripe-Meldung inzwischen gesetzt hat. Den
     * Stand "canceled" merkt sich KontoLoeschung mit Zeilensperre.
     */
    public boolean aboSofortKuendigen(Shop shop) {
        if (!shop.hatLaufendesAbo()) return true;
        String abo = shop.getStripeSubscriptionId();
        if (!api.bereit()) {
            log.warn("Abo {} von Laden {} nicht gekuendigt: Stripe ist aus", abo, shop.getId());
            return false;
        }
        try {
            api.delete("/v1/subscriptions/" + abo);
        } catch (StripeFehler e) {
            if (!e.nichtGefunden()) {
                log.error("Abo {} von Laden {} nicht gekuendigt: {}", abo, shop.getId(), e.getMessage());
                return false;
            }
        }
        return true;
    }

    // ── Bezahlseite ─────────────────────────────────────────────────────

    /** Legt die Bezahlseite bei Stripe an und gibt ihre Adresse zurueck. */
    public String checkout(Shop angemeldet, Preis.Zahlweise zahlweise) {
        return checkout(angemeldet, zahlweise, Instant.now());
    }

    /**
     * Wie checkout, Rueckkehr auf die Domain herkunft, wenn sie eine bekannte
     * Adresse der App ist (sonst die erste aus FRONTEND_URL).
     *
     * @param herkunft Origin des Aufrufs (z. B. aus rueckkehrBasis); wird hier
     *                 nochmal gegen die erlaubten Adressen geprueft
     */
    public String checkout(Shop angemeldet, Preis.Zahlweise zahlweise, String herkunft) {
        return checkout(angemeldet, zahlweise, Instant.now(), herkunft);
    }

    String checkout(Shop angemeldet, Preis.Zahlweise zahlweise, Instant jetzt) {
        return checkout(angemeldet, zahlweise, jetzt, null);
    }

    /** Basis der Rueckkehr fuer einen Aufruf mit diesen Kopfzeilen Origin und Referer. */
    public String rueckkehrBasis(String origin, String referer) {
        return rueckkehr.basis(origin, referer);
    }

    private String basis(String herkunft) {
        // Die erste Adresse aus FRONTEND_URL unveraendert lassen: die Pruefung
        // unten kuerzte sie auf die reine Origin (Pfad und Schreibweise weg).
        if (herkunft == null || herkunft.equals(rueckkehr.kanonisch())) return rueckkehr.kanonisch();
        // Nochmal pruefen: ein Aufrufer koennte etwas Ungeprueftes durchreichen.
        return rueckkehr.basis(herkunft, null);
    }

    private String checkout(Shop angemeldet, Preis.Zahlweise zahlweise, Instant jetzt, String herkunft) {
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
        int grund = grundCent(shop);
        int weitere = weitereFilialen(shop);
        if (weitere > 0) produkt(PRODUKT_FILIALE, "Stampit weitere Filiale");

        String kunde = buchung.kunde(shop.getId());

        Map<String, String> f = new LinkedHashMap<>();
        f.put("mode", "subscription");
        f.put("customer", kunde);
        f.put("client_reference_id", shop.getId());
        f.put("payment_method_types[0]", "sepa_debit");
        f.put("locale", sprache(shop));
        String basis = basis(herkunft);
        f.put("success_url", rueckkehrUrl(basis, "ok"));
        f.put("cancel_url", rueckkehrUrl(basis, "abbruch"));
        // Rechnungsanschrift und USt-IdNr. fuer die Rechnung des Ladens.
        f.put("billing_address_collection", "required");
        f.put("tax_id_collection[enabled]", "true");
        f.put("customer_update[name]", "auto");
        f.put("customer_update[address]", "auto");
        f.put("metadata[shopId]", shop.getId());
        // Eine alte Bezahlseite soll nicht zum alten Preis abschliessen: nach
        // gut einer halben Stunde ist sie weg. Stripe verlangt mindestens 30 Minuten.
        // Aendert der Admin den Preis, endet sie sofort (offeneBezahlseitenBeenden).
        f.put("expires_at", Long.toString(jetzt.plus(BEZAHLSEITE_GILT).getEpochSecond()));
        // Promo-Codes legt der Inhaber im Stripe-Dashboard an; der Laden tippt
        // sie auf der Bezahlseite ein. Welcher Code am Abo haengt, meldet
        // Stripe mit dem Abo (ZahlungBuchung.promo).
        f.put("allow_promotion_codes", "true");
        zeile(f, "line_items[0]", PRODUKT_ABO, grund, zahlweise, 1);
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
        log.info("[ZAHLUNG] Bezahlseite angelegt: laden={} zahlweise={} grundCent={} weitereFilialen={}",
                shop.getId(), zahlweise, grund, weitere);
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
        preisDaten(f, vor, produkt, listenCent, z);
        f.put(vor + "[quantity]", Integer.toString(anzahl));
    }

    /** price_data einer Zeile; vor = "line_items[0]", "items[1]" ... */
    private static void preisDaten(Map<String, String> f, String vor, String produkt, int listenCent,
                                   Preis.Zahlweise z) {
        f.put(vor + "[price_data][currency]", "eur");
        f.put(vor + "[price_data][product]", produkt);
        f.put(vor + "[price_data][unit_amount]", Integer.toString(Preis.zeitraumCent(listenCent, z)));
        f.put(vor + "[price_data][recurring][interval]", z == Preis.Zahlweise.MONAT ? "month" : "year");
        f.put(vor + "[price_data][recurring][interval_count]", z == Preis.Zahlweise.ZWEI_JAHRE ? "2" : "1");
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
        return portal(angemeldet, null);
    }

    /** Wie portal, Rueckkehr auf die Domain herkunft (siehe checkout). */
    public String portal(Shop angemeldet, String herkunft) {
        Shop shop = shops.findById(angemeldet.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Laden nicht gefunden"));
        if (!api.bereit() || shop.getStripeCustomerId() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Für diesen Laden ist keine Zahlung eingerichtet.");
        }
        Map<String, String> f = new LinkedHashMap<>();
        f.put("customer", shop.getStripeCustomerId());
        f.put("return_url", rueckkehrUrl(basis(herkunft), "portal"));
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

    // ── Preis eines laufenden Abos ──────────────────────────────────────

    /** Hinweis an den Admin, wenn sich der Preis eines laufenden Abos geaendert hat. */
    public static final String AB_NAECHSTER_ABBUCHUNG =
            "Das Abo bei Stripe ist angepasst. Der neue Preis gilt ab der nächsten Abbuchung.";

    /**
     * Der Admin hat die Zahl der Filialen geaendert: Anzahl im Abo nachziehen.
     * Gibt einen Hinweis fuer das Admin-Panel zurueck, null = nichts zu sagen.
     * Wirft nie - die Aenderung im Admin-Panel soll an Stripe nicht scheitern.
     * Der Unterschied wird anteilig verrechnet (wie bisher).
     */
    public String filialenNachziehen(Shop shop) {
        try {
            return switch (abgleichen(shop, true)) {
                case NICHTS, ABWEICHEND -> null;
                case ANFRAGE -> "Der Laden zahlt per Stripe. Der Preis ist jetzt auf Anfrage: "
                        + "bitte das Abo in Stripe von Hand anpassen.";
                case UNVOLLSTAENDIG -> UNVOLLSTAENDIG_HINWEIS;
                case ANGEPASST -> {
                    log.info("[ZAHLUNG] Filialen im Abo nachgezogen: laden={} weitere={}",
                            shop.getId(), weitereFilialen(shop));
                    yield "Das Abo bei Stripe ist angepasst. Der Unterschied steht auf der nächsten Rechnung.";
                }
            };
        } catch (StripeFehler e) {
            log.warn("[ZAHLUNG] Filialen nachziehen fehlgeschlagen: laden={} fehler={}", shop.getId(), e.getMessage());
            return "Stripe hat die Änderung nicht angenommen. Bitte das Abo in Stripe von Hand anpassen.";
        }
    }

    /**
     * Der Admin hat den festen Preis gesetzt, geaendert oder entfernt (shop
     * traegt schon den neuen Wert, ist aber noch nicht gespeichert). Laeuft
     * ein Abo, wird es auf den neuen Preis umgestellt - ohne anteilige
     * Verrechnung, der neue Preis gilt ab der naechsten Abbuchung. Mit festem
     * Preis faellt eine Filial-Zeile weg (der feste Preis deckt alles ab);
     * ohne festen Preis gilt wieder der Listenpreis, Filialen inklusive.
     *
     * <p>Fester Preis 0 Euro beendet das Abo zum Ende des bezahlten
     * Zeitraums (nullEuroBeenden). War der Preis vorher 0 und das Abo laeuft
     * noch mit dieser Kuendigung, wird sie zurueckgenommen.
     *
     * @param vorherCent der feste Preis vor der Aenderung (null = keiner)
     * @return Hinweis fuers Admin-Panel, null = kein laufendes Abo oder nichts zu aendern
     * @throws StripeFehler wenn Stripe die Aenderung ablehnt - der Aufrufer
     *         speichert den neuen Preis dann nicht
     */
    public String festpreisNachziehen(Shop shop, Integer vorherCent) {
        if (shop.isKostenlos()) return nullEuroBeenden(shop);
        String zurueck = vorherCent != null && vorherCent == 0 ? kuendigungZuruecknehmen(shop) : null;
        String hinweis = festpreisNachziehen(shop);
        if (zurueck == null) return hinweis;
        return hinweis == null ? zurueck : zurueck + " " + hinweis;
    }

    public String festpreisNachziehen(Shop shop) {
        if (shop.isKostenlos()) return nullEuroBeenden(shop);
        return switch (abgleichen(shop, false)) {
            case NICHTS, ABWEICHEND -> null;
            case ANFRAGE -> "Der Laden zahlt per Stripe. Ohne festen Preis ist der Preis jetzt auf Anfrage: "
                    + "bitte das Abo in Stripe von Hand anpassen.";
            case UNVOLLSTAENDIG -> UNVOLLSTAENDIG_HINWEIS;
            case ANGEPASST -> {
                log.info("[ZAHLUNG] Preis im Abo umgestellt: laden={} grundCent={} weitere={}",
                        shop.getId(), grundCent(shop), weitereFilialen(shop));
                yield AB_NAECHSTER_ABBUCHUNG;
            }
        };
    }

    /** Merker am Abo bei Stripe: gekuendigt, weil der Admin 0 Euro gesetzt hat. */
    static final String ENDE_MERKER = "stampit_ende";
    static final String ENDE_PREIS_NULL = "preis_null";

    /** Sonderpreis 0 Euro ohne laufendes Abo. */
    public static final String KOSTENLOS_HINWEIS =
            "Sonderpreis 0 €: Der Laden ist dauerhaft frei und wird nicht gesperrt.";

    /**
     * Sonderpreis 0 Euro (Inhaber 04.12.2026): das Abo bei Stripe endet mit
     * dem laufenden Zeitraum (cancel_at_period_end) - der bezahlte Monat
     * laeuft aus, danach wird nichts mehr abgebucht. Der Preis im Abo bleibt,
     * es kommt ja keine Rechnung mehr. Der Laden bleibt dauerhaft frei
     * (Shop.isKostenlos), auch wenn Stripe danach "Abo beendet" meldet.
     */
    private String nullEuroBeenden(Shop shop) {
        if (!api.bereit() || !shop.hatLaufendesAbo()) return KOSTENLOS_HINWEIS;
        if (!UMSTELLBAR.contains(shop.getStripeStatus())) {
            // incomplete: Stripe laesst das Abo erst nach der ersten Abbuchung aendern.
            return "Sonderpreis 0 €: Der Laden ist dauerhaft frei. Die erste Abbuchung steht bei Stripe aber "
                    + "noch aus - bitte das Abo in Stripe von Hand kündigen.";
        }
        String aboId = shop.getStripeSubscriptionId();
        if (!aboId.matches("[A-Za-z0-9_]+")) throw new StripeFehler(0, "abo_kennung", "Ungültige Abo-Kennung");
        JsonNode abo = api.get("/v1/subscriptions/" + aboId);
        String status = ZahlungBuchung.text(abo.path("status"));
        if (status != null && !UMSTELLBAR.contains(status)) return KOSTENLOS_HINWEIS;
        Instant ende = ZahlungBuchung.periodeBis(abo);
        String bis = ende == null ? "" : " am " + DATUM.format(ende);
        if (ZahlungBuchung.kuendigung(abo)) {
            return "Sonderpreis 0 €: Das Abo bei Stripe ist schon gekündigt und endet" + bis
                    + ". Danach wird nichts mehr abgebucht. Der Laden bleibt dauerhaft frei.";
        }
        Map<String, String> f = new LinkedHashMap<>();
        f.put("cancel_at_period_end", "true");
        f.put("metadata[" + ENDE_MERKER + "]", ENDE_PREIS_NULL);
        api.post("/v1/subscriptions/" + aboId, f);
        log.info("[ZAHLUNG] Sonderpreis 0 Euro, Abo endet mit dem Zeitraum: laden={} abo={} ende={}",
                shop.getId(), aboId, ende);
        return "Sonderpreis 0 €: Das Abo bei Stripe ist gekündigt und endet" + bis
                + " (Ende des bezahlten Zeitraums). Danach wird nichts mehr abgebucht. "
                + "Der Laden bleibt dauerhaft frei.";
    }

    /**
     * Der Preis war 0 Euro und ist jetzt wieder hoeher. Laeuft das Abo noch
     * mit der Kuendigung aus nullEuroBeenden, wird sie zurueckgenommen - das
     * Abo laeuft weiter. Eine Kuendigung des Ladens selbst (ohne Merker)
     * bleibt. Null = nichts zurueckgenommen.
     */
    private String kuendigungZuruecknehmen(Shop shop) {
        if (!api.bereit() || !shop.hatLaufendesAbo() || !UMSTELLBAR.contains(shop.getStripeStatus())) return null;
        String aboId = shop.getStripeSubscriptionId();
        if (!aboId.matches("[A-Za-z0-9_]+")) return null;
        JsonNode abo = api.get("/v1/subscriptions/" + aboId);
        if (!abo.path("cancel_at_period_end").asBoolean(false)
                || !ENDE_PREIS_NULL.equals(ZahlungBuchung.text(abo.path("metadata").path(ENDE_MERKER)))) {
            return null;
        }
        Map<String, String> f = new LinkedHashMap<>();
        f.put("cancel_at_period_end", "false");
        f.put("metadata[" + ENDE_MERKER + "]", "");
        api.post("/v1/subscriptions/" + aboId, f);
        log.info("[ZAHLUNG] Kuendigung wegen 0 Euro zurueckgenommen: laden={} abo={}", shop.getId(), aboId);
        return "Die Kündigung wegen 0 € ist zurückgenommen, das Abo läuft weiter.";
    }

    private static final String UNVOLLSTAENDIG_HINWEIS = "Der Laden zahlt per Stripe, die erste Abbuchung "
            + "steht aber noch aus. Bitte das Abo in Stripe von Hand anpassen.";

    /**
     * Abo-Status, in denen Stripe die Zeilen aendern laesst. Ein unvollstaendiges
     * Abo (incomplete, erste Zahlung offen) laesst Stripe nicht umstellen.
     */
    private static final Set<String> UMSTELLBAR = Set.of("trialing", "active", "past_due", "unpaid");

    /**
     * ANFRAGE und UNVOLLSTAENDIG: nichts bei Stripe geaendert, der Admin muss von Hand ran.
     * ABWEICHEND: nur geprueft (nurPruefen), der Preis im Abo weicht ab, nichts geaendert.
     */
    enum Abgleich { NICHTS, ANFRAGE, UNVOLLSTAENDIG, ANGEPASST, ABWEICHEND }

    static final String KEINE_ABO_ZEILE = "keine_abo_zeile";

    /**
     * Neues Abo eingerichtet. Es gilt der Preis, den die Bezahlseite gezeigt
     * hat (AGB § 5 Abs. 4, Rechtspruefung Frage 11): das Abo wird NICHT mehr
     * auf einen inzwischen geaenderten Preis umgestellt - das waere eine
     * Preisaenderung ohne Ankuendigung. Aendert der Admin den Preis, enden
     * offene Bezahlseiten sofort (offeneBezahlseitenBeenden). Kam trotzdem
     * ein Abo mit anderem Preis zustande (Stripe nicht erreichbar, Wettlauf),
     * bekommt der Betreiber nur einen Hinweis. Wirft nie: die Buchung ist da
     * schon gespeichert.
     */
    void neuesAboPruefen(String shopId) {
        Shop shop = shopId == null ? null : shops.findById(shopId).orElse(null);
        if (shop == null) return;
        try {
            switch (abgleichen(shop, false, true)) {
                case ABWEICHEND -> {
                    log.warn("[ZAHLUNG] Neues Abo mit anderem Preis als aktuell, nicht umgestellt: laden={} grundCent={} "
                            + "weitere={}", shop.getId(), grundCent(shop), weitereFilialen(shop));
                    hinweise.melden("PREIS_ABGLEICH", shop.getId(), shop.getName(),
                            "Abo zum Preis der Bezahlseite: " + LadenNameMail.fuer(shop),
                            "Bei " + LadenNameMail.fuer(shop) + " (" + shop.getId() + ") wurde ein Abo zum Preis der "
                                    + "Bezahlseite eingerichtet. Der aktuelle Preis des Ladens ist ein anderer. Das Abo "
                                    + "bleibt beim Preis der Bezahlseite (AGB § 5 Abs. 4). Einen anderen Preis nur mit "
                                    + "Zustimmung des Ladens oder mit Ankündigung nach § 9.");
                }
                case ANFRAGE -> hinweise.melden("PREIS_ABGLEICH", shop.getId(), shop.getName(),
                        "Abo bei Preis auf Anfrage: " + LadenNameMail.fuer(shop),
                        "Bei " + LadenNameMail.fuer(shop) + " (" + shop.getId() + ") wurde ein Abo eingerichtet, der Preis ist "
                                + "inzwischen aber auf Anfrage. Das Abo bleibt beim Preis der Bezahlseite (AGB § 5 Abs. 4). "
                                + "Bitte mit dem Laden klären.");
                case NICHTS, UNVOLLSTAENDIG, ANGEPASST -> { }
            }
        } catch (StripeFehler e) {
            if (KEINE_ABO_ZEILE.equals(e.getCode())) {
                // Kein Abo aus unserer Bezahlseite (von Hand in Stripe gebaut): nicht unsere Sache.
                log.warn("[ZAHLUNG] Neues Abo ohne Zeile {}, Preis nicht geprueft: laden={}", PRODUKT_ABO, shop.getId());
                return;
            }
            log.warn("[ZAHLUNG] Preis des neuen Abos nicht geprueft: laden={} fehler={}", shop.getId(), e.getMessage());
            hinweise.melden("PREIS_ABGLEICH", shop.getId(), shop.getName(),
                    "Abo-Preis nicht geprüft: " + LadenNameMail.fuer(shop),
                    "Bei " + LadenNameMail.fuer(shop) + " (" + shop.getId() + ") wurde ein Abo eingerichtet. Ob sein Preis "
                            + "zum aktuellen Preis passt, ließ sich bei Stripe nicht prüfen (" + e.getMessage()
                            + "). Bitte das Abo in Stripe ansehen. Umgestellt wird nichts (AGB § 5 Abs. 4).");
        } catch (RuntimeException e) {
            log.warn("[ZAHLUNG] Preis des neuen Abos nicht geprueft: laden={} fehler={}", shop.getId(), e.getMessage());
        }
    }

    /** Der Preis, den eine Bezahlseite fuer diesen Laden jetzt zeigen wuerde, als Vergleichswert. */
    public static String preisStand(Shop shop) {
        return Preis.fuer(shop).art() + ":" + grundCent(shop) + ":" + weitereFilialen(shop);
    }

    /**
     * Der Preis des Ladens hat sich geaendert (Admin: fester Preis, Filialen,
     * Tarif): offene Bezahlseiten bei Stripe sofort beenden (AGB § 5 Abs. 4).
     * Der Laden beginnt dann neu und sieht den neuen Preis. Ohne Stripe-Kunden
     * gab es nie eine Bezahlseite. Wirft nie.
     *
     * @return Hinweis fuers Admin-Panel, null = nichts offen
     */
    public String offeneBezahlseitenBeenden(Shop shop) {
        if (!api.bereit() || shop == null) return null;
        String kunde = shop.getStripeCustomerId();
        if (kunde == null || !kunde.matches("[A-Za-z0-9_]+")) return null;
        int beendet = 0;
        int fehler = 0;
        try {
            JsonNode liste = api.get("/v1/checkout/sessions?customer=" + kunde + "&status=open&limit=100");
            if (liste == null) throw new StripeFehler(0, "keine_antwort", "Stripe hat keine Liste geliefert");
            for (JsonNode sitzung : liste.path("data")) {
                String id = ZahlungBuchung.text(sitzung.path("id"));
                if (id == null || !id.matches("[A-Za-z0-9_]+")) continue;
                try {
                    api.post("/v1/checkout/sessions/" + id + "/expire", new LinkedHashMap<>());
                    beendet++;
                } catch (StripeFehler e) {
                    fehler++;
                    log.warn("[ZAHLUNG] Bezahlseite nicht beendet: laden={} sitzung={} fehler={}",
                            shop.getId(), id, e.getMessage());
                }
            }
        } catch (RuntimeException e) {
            log.warn("[ZAHLUNG] Offene Bezahlseiten nicht abgefragt: laden={} fehler={}", shop.getId(), e.getMessage());
            fehler++;
        }
        if (beendet > 0) log.info("[ZAHLUNG] Preis geaendert, {} offene Bezahlseite(n) beendet: laden={}", beendet, shop.getId());
        if (fehler > 0) {
            return "Offene Bezahlseiten bei Stripe ließen sich nicht sicher beenden. Bitte in Stripe prüfen "
                    + "(Zahlungen › Checkout), sonst kann der Laden noch zum alten Preis abschließen.";
        }
        return beendet > 0 ? "Offene Bezahlseite bei Stripe beendet, der Laden sieht beim nächsten Versuch den neuen Preis." : null;
    }

    /**
     * Bringt die Zeilen des laufenden Abos auf den Preis, den service.Preis
     * jetzt fuer den Laden ausrechnet: Zeile PRODUKT_ABO auf den Grundpreis
     * (oder den festen Preis), Zeile PRODUKT_FILIALE auf die Zahl der weiteren
     * Filialen (keine Zeile bei 0). Alles in einem Aufruf bei Stripe - es
     * bleibt nie ein halb geaendertes Abo zurueck.
     *
     * @param anteilig true = nur die Filial-Zeile, Stripe verrechnet den
     *                 Unterschied anteilig (Admin aendert die Filialen);
     *                 false = alle Zeilen, keine Verrechnung, gilt ab der
     *                 naechsten Abbuchung (fester Preis, neues Abo)
     */
    Abgleich abgleichen(Shop shop, boolean anteilig) {
        return abgleichen(shop, anteilig, false);
    }

    /** nurPruefen = nichts bei Stripe aendern, nur sagen, ob der Preis abweicht (ABWEICHEND). */
    Abgleich abgleichen(Shop shop, boolean anteilig, boolean nurPruefen) {
        if (!api.bereit() || !shop.hatLaufendesAbo()) return Abgleich.NICHTS;
        if (Preis.fuer(shop).art() == Preis.Art.ANFRAGE) return Abgleich.ANFRAGE;
        if (!UMSTELLBAR.contains(shop.getStripeStatus())) return Abgleich.UNVOLLSTAENDIG;
        String aboId = shop.getStripeSubscriptionId();
        if (!aboId.matches("[A-Za-z0-9_]+")) throw new StripeFehler(0, "abo_kennung", "Ungültige Abo-Kennung");

        JsonNode abo = api.get("/v1/subscriptions/" + aboId);
        JsonNode aboZeile = null;
        JsonNode filialZeile = null;
        for (JsonNode z : abo.path("items").path("data")) {
            String produkt = ZahlungBuchung.kennung(z.path("price").path("product"));
            if (PRODUKT_ABO.equals(produkt)) aboZeile = z;
            else if (PRODUKT_FILIALE.equals(produkt)) filialZeile = z;
        }
        // Takt des Abos: wie es bei Stripe laeuft, sonst wie gespeichert, sonst monatlich.
        Preis.Zahlweise z = zahlweise(aboZeile);
        if (z == null) z = zahlweise(filialZeile);
        if (z == null) z = Preis.Zahlweise.von(shop.getZahlweise());
        if (z == null) z = Preis.Zahlweise.MONAT;

        int grund = grundCent(shop);
        int weitere = weitereFilialen(shop);
        Map<String, String> f = new LinkedHashMap<>();
        int i = 0;

        if (anteilig) {
            // Filialen: die Grundzeile bleibt, wie sie ist.
        } else if (aboZeile == null) {
            throw new StripeFehler(0, KEINE_ABO_ZEILE, "Im Abo fehlt die Zeile „Stampit“");
        } else if (aboZeile.path("price").path("unit_amount").asLong(-1) != Preis.zeitraumCent(grund, z)) {
            String vor = "items[" + i++ + "]";
            f.put(vor + "[id]", ZahlungBuchung.text(aboZeile.path("id")));
            preisDaten(f, vor, PRODUKT_ABO, grund, z);
        }

        if (weitere > 0 && filialZeile != null) {
            if (filialZeile.path("quantity").asInt(-1) != weitere
                    || filialZeile.path("price").path("unit_amount").asLong(-1) != Preis.zeitraumCent(Preis.FILIALE_CENT, z)) {
                String vor = "items[" + i++ + "]";
                f.put(vor + "[id]", ZahlungBuchung.text(filialZeile.path("id")));
                preisDaten(f, vor, PRODUKT_FILIALE, Preis.FILIALE_CENT, z);
                f.put(vor + "[quantity]", Integer.toString(weitere));
            }
        } else if (weitere > 0) {
            if (!nurPruefen) produkt(PRODUKT_FILIALE, "Stampit weitere Filiale");
            String vor = "items[" + i++ + "]";
            preisDaten(f, vor, PRODUKT_FILIALE, Preis.FILIALE_CENT, z);
            f.put(vor + "[quantity]", Integer.toString(weitere));
        } else if (filialZeile != null) {
            String vor = "items[" + i++ + "]";
            f.put(vor + "[id]", ZahlungBuchung.text(filialZeile.path("id")));
            f.put(vor + "[deleted]", "true");
        }

        if (f.isEmpty()) return Abgleich.NICHTS;
        if (nurPruefen) return Abgleich.ABWEICHEND;
        if (!anteilig) f.put("proration_behavior", "none");
        api.post("/v1/subscriptions/" + aboId, f);
        return Abgleich.ANGEPASST;
    }

    /** Takt einer Abo-Zeile aus ihrem Preis bei Stripe; null = unbekannt. */
    private static Preis.Zahlweise zahlweise(JsonNode zeile) {
        if (zeile == null) return null;
        JsonNode r = zeile.path("price").path("recurring");
        String intervall = ZahlungBuchung.text(r.path("interval"));
        int anzahl = r.path("interval_count").asInt(1);
        if ("month".equals(intervall) && anzahl == 1) return Preis.Zahlweise.MONAT;
        if ("year".equals(intervall) && anzahl == 1) return Preis.Zahlweise.JAHR;
        if ("year".equals(intervall) && anzahl == 2) return Preis.Zahlweise.ZWEI_JAHRE;
        return null;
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
        // Zahlungsmittel am Abo (ZahlungsmittelAbgleich): erst nach der Buchung,
        // damit der Laden das Abo schon kennt, und ohne sie je zu gefaehrden.
        Runnable danach = null;
        // Gebuehr fuer eine geplatzte/zurueckgeholte Lastschrift: nach der
        // Buchung und nach dem Verteilen der Mails, aber noch vor der Antwort
        // an Stripe. Wirft sie (Stripe gerade nicht erreichbar), stellt Stripe
        // die Meldung erneut zu: die Buchung erkennt sie als schon
        // verarbeitet, die Gebuehr wird nachgeholt - doppelt kommt sie nie.
        Runnable gebuehrDanach = null;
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
                    List<ZahlungBuchung.Nachricht> n = buchung.aboStand(id, typ, new ZahlungBuchung.Hinweis(
                            ZahlungBuchung.text(obj.path("metadata").path("shopId")), aboId,
                            ZahlungBuchung.kennung(obj.path("customer"))), jetzt);
                    danach = () -> zahlungsmittel.speichernEinschalten(obj);
                    yield n;
                }
                case "invoice.paid" -> {
                    String aboId = ZahlungBuchung.aboDerRechnung(obj);
                    if (aboId == null) yield List.of();
                    List<ZahlungBuchung.Nachricht> n = buchung.bezahlt(id, typ, new ZahlungBuchung.Hinweis(null, aboId,
                            ZahlungBuchung.kennung(obj.path("customer"))), ZahlungBuchung.text(obj.path("id")), jetzt);
                    danach = () -> zahlungsmittel.nachziehen(obj);
                    yield n;
                }
                case "invoice.payment_failed" -> {
                    String aboId = ZahlungBuchung.aboDerRechnung(obj);
                    if (aboId == null) yield List.of();
                    if (gebuehr != null) gebuehrDanach = () -> gebuehr.fehlschlag(obj);
                    yield buchung.fehlgeschlagen(id, typ, new ZahlungBuchung.Hinweis(null, aboId,
                            ZahlungBuchung.kennung(obj.path("customer"))), ZahlungBuchung.text(obj.path("id")), jetzt);
                }
                case "charge.dispute.created" -> {
                    String abbuchung = ZahlungBuchung.kennung(obj.path("charge"));
                    if (abbuchung == null) yield List.of();
                    JsonNode charge = api.get("/v1/charges/" + abbuchung);
                    String kunde = ZahlungBuchung.kennung(charge.path("customer"));
                    if (gebuehr != null) gebuehrDanach = () -> gebuehr.rueckholung(obj, charge);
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
            if (n.art() == ZahlungBuchung.Art.EINGERICHTET) nachher.execute(() -> neuesAboPruefen(n.shopId()));
        }
        if (danach != null) nachher.execute(danach);
        if (gebuehrDanach != null) gebuehrDanach.run();
    }

    private void schicken(ZahlungBuchung.Nachricht n) {
        try {
            String frist = n.gesperrtAb() == null ? "" : DATUM.format(n.gesperrtAb());
            String naechste = n.naechsteAbbuchung() == null ? "" : DATUM.format(n.naechsteAbbuchung());
            switch (n.art()) {
                case EINGERICHTET -> mail.sendZahlungMail(n.email(), n.name(), n.selbstAngemeldet(),
                        !"trialing".equals(n.stripeStatus()) ? EmailService.ZahlungMail.EINGERICHTET_SOFORT
                                : n.gratisBisAbbuchung() ? EmailService.ZahlungMail.EINGERICHTET_SPAETER
                                : EmailService.ZahlungMail.EINGERICHTET_BEZAHLT,
                        naechste, preisUrl);
                // Ohne Frist (Sonderpreis 0 Euro, nie gesperrt): nur der Hinweis.
                // Die Mail an den Laden nennt sonst ein Sperrdatum, das es nicht gibt.
                case FEHLGESCHLAGEN, ZURUECKGEHOLT, BEENDET -> {
                    if (n.gesperrtAb() == null) {
                        hinweis(n, (n.art() == ZahlungBuchung.Art.BEENDET ? "Abo beendet: "
                                        : n.art() == ZahlungBuchung.Art.ZURUECKGEHOLT ? "Lastschrift zurückgeholt: "
                                        : "Abbuchung fehlgeschlagen: ") + mailName(n),
                                "Bei " + mailName(n) + " (" + n.shopId() + ") meldet Stripe: " + switch (n.art()) {
                                    case BEENDET -> "Das Abo ist beendet.";
                                    case ZURUECKGEHOLT -> "Eine Lastschrift wurde bei der Bank zurückgeholt.";
                                    default -> "Eine Abbuchung ist fehlgeschlagen.";
                                } + " Der Laden hat den Sonderpreis 0 € und wird nicht gesperrt.");
                    } else {
                        mitFrist(n, frist);
                    }
                }
            }
        } catch (RuntimeException e) {
            log.warn("[ZAHLUNG] Mail '{}' an Laden {} nicht verschickt: {}", n.art(), n.shopId(), e.getMessage());
        }
    }

    private void mitFrist(ZahlungBuchung.Nachricht n, String frist) {
        switch (n.art()) {
            case EINGERICHTET -> { }
            // Erst der Hinweis (wirft nie), dann die Mail an den Laden.
            case FEHLGESCHLAGEN -> {
                hinweis(n, "Abbuchung fehlgeschlagen: " + mailName(n),
                        "Bei " + mailName(n) + " (" + n.shopId() + ") ist eine Abbuchung fehlgeschlagen. "
                                + "Der Laden hat eine Mail bekommen. Gesperrt wird am " + frist + ".");
                mail.sendZahlungMail(n.email(), n.name(), n.selbstAngemeldet(), EmailService.ZahlungMail.FEHLGESCHLAGEN, frist, preisUrl);
            }
            case ZURUECKGEHOLT -> {
                hinweis(n, "Lastschrift zurückgeholt: " + mailName(n),
                        mailName(n) + " (" + n.shopId() + ") hat eine Lastschrift bei der Bank zurückgeholt. "
                                + "Gesperrt wird am " + frist + ". Bitte in Stripe prüfen: zahlt der Laden "
                                + "im nächsten Monat wieder, wird die Frist automatisch gelöscht.");
                mail.sendZahlungMail(n.email(), n.name(), n.selbstAngemeldet(), EmailService.ZahlungMail.ZURUECKGEHOLT, frist, preisUrl);
            }
            case BEENDET -> hinweis(n, "Abo beendet: " + mailName(n),
                    "Das Abo von " + mailName(n) + " (" + n.shopId() + ") ist bei Stripe beendet. "
                            + "Gesperrt wird am " + frist + ".");
        }
    }

    /** Selbst angemeldete Laeden waehlen ihren Namen frei: auch in der Mail an uns kein Link, keine Nummer. */
    private static String mailName(ZahlungBuchung.Nachricht n) {
        return LadenNameMail.fuer(n.name(), n.selbstAngemeldet());
    }

    private void hinweis(ZahlungBuchung.Nachricht n, String betreff, String text) {
        hinweise.melden(n.art().name(), n.shopId(), n.name(), betreff, text);
    }
}
