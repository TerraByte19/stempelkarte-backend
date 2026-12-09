package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StripeGebuehr;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StripeGebuehrRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Gibt die Gebuehr, die Stripe uns fuer eine geplatzte oder zurueckgeholte
 * SEPA-Lastschrift berechnet, an den Laden weiter (Inhaber 04.12.2026):
 * als eigener Posten auf der naechsten Stripe-Rechnung (Pending Invoice
 * Item am Kunden). Betraege per Konfiguration, 0 = aus.
 *
 * <p>Nur bei SEPA (nicht Karte) und nur, wenn wirklich eine Abbuchung
 * geplatzt ist: eine fehlgeschlagene Rechnung ohne Abbuchung (etwa kein
 * Zahlungsmittel) oder ueber 0 Euro kostet uns bei Stripe nichts.
 *
 * <p>Jeder Anlass hoechstens einmal: Schluessel ist die geplatzte Abbuchung
 * bzw. die Rueckholung (Tabelle stripe_gebuehren), bei Stripe zusaetzlich
 * als Idempotency-Key. Versucht Stripe dieselbe Rechnung erneut und
 * platzt wieder, ist das eine neue Abbuchung - und Stripe berechnet uns
 * auch wieder eine Gebuehr.
 *
 * <p>Steuer: weiterbelastete Ruecklastschriftkosten gelten meist als nicht
 * steuerbarer Schadensersatz. Ohne STRIPE_GEBUEHR_TAX_RATE bekommt der
 * Posten deshalb einen eigenen 0-%-Steuersatz - sonst wuerde die Rechnung
 * des Abos ihre 19 % (default_tax_rates) auch auf ihn rechnen. Mit einer
 * Kennung (etwa der 19-%-Satz aus STRIPE_TAX_RATE) gilt diese.
 */
@Service
public class RuecklastschriftGebuehr {

    private static final Logger log = LoggerFactory.getLogger(RuecklastschriftGebuehr.class);

    /** Merker am 0-%-Steuersatz bei Stripe, damit er nur einmal angelegt wird. */
    static final String OHNE_UST_MERKER = "gebuehr_ohne_ust";

    private static final DateTimeFormatter DATUM =
            DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(AboService.BERLIN);

    private final StripeApi api;
    private final ShopRepository shops;
    private final StripeGebuehrRepository gebuehren;
    private final BetreiberHinweisService hinweise;
    private final int fehlschlagCent;
    private final int rueckholungCent;
    private final String gebuehrSteuersatz;
    private final String aboSteuersatz;
    private volatile String ohneUst;

    public RuecklastschriftGebuehr(StripeApi api, ShopRepository shops, StripeGebuehrRepository gebuehren,
                                   BetreiberHinweisService hinweise,
                                   @Value("${stempelkarte.stripe.gebuehr.fehlschlag-cent:350}") int fehlschlagCent,
                                   @Value("${stempelkarte.stripe.gebuehr.rueckholung-cent:1500}") int rueckholungCent,
                                   @Value("${stempelkarte.stripe.gebuehr.tax-rate:}") String gebuehrSteuersatz,
                                   @Value("${stempelkarte.stripe.tax-rate:}") String aboSteuersatz) {
        this.api = api;
        this.shops = shops;
        this.gebuehren = gebuehren;
        this.hinweise = hinweise;
        this.fehlschlagCent = Math.max(0, fehlschlagCent);
        this.rueckholungCent = Math.max(0, rueckholungCent);
        this.gebuehrSteuersatz = gebuehrSteuersatz == null ? "" : gebuehrSteuersatz.strip();
        this.aboSteuersatz = aboSteuersatz == null ? "" : aboSteuersatz.strip();
    }

    /**
     * invoice.payment_failed: Gebuehr, wenn die Abbuchung der Rechnung eine
     * geplatzte SEPA-Lastschrift ist.
     *
     * @throws StripeFehler nur bei voruebergehenden Fehlern (nicht
     *         erreichbar, 429, 5xx) - Stripe stellt die Meldung dann erneut zu
     */
    public void fehlschlag(JsonNode rechnung) {
        if (fehlschlagCent <= 0) {
            log.info("[GEBUEHR] Gebuehr fuer geplatzte Lastschriften ist aus (Betrag 0): keine Gebuehr");
            return;
        }
        if (rechnung == null) {
            log.warn("[GEBUEHR] Meldung ohne Rechnung: keine Gebuehr");
            return;
        }
        String rechnungId = ZahlungBuchung.text(rechnung.path("id"));
        // 0-Euro-Rechnung (etwa der Gratis-Zeitraum): da wird nichts abgebucht.
        if (rechnung.path("amount_due").asLong(0) <= 0) {
            log.warn("[GEBUEHR] 0-Euro-Rechnung, nichts abgebucht: keine Gebuehr: rechnung={}", rechnungId);
            return;
        }
        // Abbuchung: charge bzw. payment_intent -> latest_charge, in der neuen
        // API-Form (ab 2025-03-31) unter payments - wie in ZahlungBuchung.
        ZahlungBuchung.RechnungsZahlung zahlung = ZahlungBuchung.zahlungDerRechnung(rechnung, "open", this::objekt);
        String abbuchung = zahlung.abbuchung();
        if (abbuchung == null && zahlung.vorgang() != null) {
            JsonNode intent = objekt("/v1/payment_intents/" + zahlung.vorgang());
            if (intent != null) abbuchung = ZahlungBuchung.kennung(intent.path("latest_charge"));
        }
        if (abbuchung == null) {
            log.warn("[GEBUEHR] keine Abbuchung zur Rechnung gefunden (rechnung lesbar={} vorgang={}): keine Gebuehr: "
                    + "rechnung={}", zahlung.lesbar(), zahlung.vorgang(), rechnungId);
            return;
        }
        JsonNode charge = objekt("/v1/charges/" + abbuchung);
        if (charge == null) return;
        if (!sepa(charge)) {
            log.warn("[GEBUEHR] keine SEPA-Lastschrift (art={}): keine Gebuehr: rechnung={} abbuchung={}",
                    ZahlungBuchung.text(charge.path("payment_method_details").path("type")), rechnungId, abbuchung);
            return;
        }
        String status = ZahlungBuchung.text(charge.path("status"));
        if (!"failed".equals(status)) {
            log.warn("[GEBUEHR] Abbuchung nicht geplatzt (status={}): keine Gebuehr: rechnung={} abbuchung={}",
                    status, rechnungId, abbuchung);
            return;
        }
        String kunde = ZahlungBuchung.kennung(charge.path("customer"));
        if (kunde == null) kunde = ZahlungBuchung.kennung(rechnung.path("customer"));
        anlegen("FEHL-" + abbuchung, StripeGebuehr.ART_FEHLSCHLAG, fehlschlagCent, kunde,
                "Rücklastschrift-Gebühr (geplatzte Lastschrift" + vom(charge) + ")", "geplatzte Lastschrift");
    }

    /**
     * charge.dispute.created: Gebuehr, wenn eine SEPA-Lastschrift bei der
     * Bank zurueckgeholt wurde. charge = die Abbuchung, frisch von Stripe.
     */
    public void rueckholung(JsonNode rueckholung, JsonNode charge) {
        if (rueckholungCent <= 0) {
            log.info("[GEBUEHR] Gebuehr fuer zurueckgeholte Lastschriften ist aus (Betrag 0): keine Gebuehr");
            return;
        }
        String id = rueckholung == null ? null : ZahlungBuchung.text(rueckholung.path("id"));
        if (id == null || charge == null) {
            log.warn("[GEBUEHR] Rueckholung ohne Kennung oder Abbuchung: keine Gebuehr: rueckholung={}", id);
            return;
        }
        if (!sepa(charge)) {
            log.warn("[GEBUEHR] keine SEPA-Lastschrift (art={}): keine Gebuehr: rueckholung={}",
                    ZahlungBuchung.text(charge.path("payment_method_details").path("type")), id);
            return;
        }
        anlegen("RUECK-" + id, StripeGebuehr.ART_RUECKHOLUNG, rueckholungCent,
                ZahlungBuchung.kennung(charge.path("customer")),
                "Rücklastschrift-Gebühr (zurückgeholte Lastschrift" + vom(charge) + ")", "zurückgeholte Lastschrift");
    }

    private void anlegen(String schluessel, String art, int cent, String kunde, String text, String anlass) {
        if (gebuehren.existsById(schluessel)) {
            log.info("[GEBUEHR] schon weitergegeben: {}", schluessel);
            return;
        }
        List<String> ids = kunde == null ? List.of() : shops.idsZuStripeKunde(kunde);
        Shop shop = ids.size() == 1 ? shops.findById(ids.get(0)).orElse(null) : null;
        if (shop == null) {
            log.warn("[GEBUEHR] kein passender Laden, keine Gebuehr: anlass={} kunde={}", schluessel, kunde);
            return;
        }
        String posten;
        try {
            Map<String, String> f = new LinkedHashMap<>();
            f.put("customer", kunde);
            f.put("amount", Integer.toString(cent));
            f.put("currency", "eur");
            f.put("description", text);
            // Ein Gutschein am Abo (Promo-Code) soll die Gebuehr nicht wegrabattieren.
            f.put("discountable", "false");
            f.put("metadata[shopId]", shop.getId());
            f.put("metadata[stampit_gebuehr]", schluessel);
            String steuer = steuersatz();
            if (steuer != null) f.put("tax_rates[0]", steuer);
            posten = ZahlungBuchung.text(api.post("/v1/invoiceitems", f, "stampit-" + schluessel).path("id"));
        } catch (StripeFehler e) {
            if (voruebergehend(e)) throw e;
            log.error("[GEBUEHR] Stripe lehnt die Gebuehr ab: laden={} anlass={} status={} code={} fehler={}",
                    shop.getId(), schluessel, e.getStatus(), e.getCode(), e.getMessage());
            hinweise.melden("GEBUEHR", shop.getId(), shop.getName(),
                    "Gebühr nicht weitergegeben: " + LadenNameMail.fuer(shop),
                    "Für die " + anlass + " bei " + LadenNameMail.fuer(shop) + " (" + shop.getId() + ") ließ sich die Gebühr von "
                            + Preis.euro(cent) + " nicht bei Stripe eintragen (" + e.getMessage() + "). "
                            + "Bitte in Stripe von Hand als Rechnungsposten anlegen.");
            return;
        }
        try {
            gebuehren.save(StripeGebuehr.create(schluessel, shop.getId(), art, cent, posten));
        } catch (DataIntegrityViolationException doppelt) {
            // Dieselbe Meldung lief gleichzeitig: Stripe hat ueber den
            // Idempotency-Key denselben Posten geliefert, nichts doppelt.
            log.info("[GEBUEHR] gleichzeitig schon gespeichert: {}", schluessel);
            return;
        }
        log.info("[GEBUEHR] weitergegeben: laden={} anlass={} cent={} posten={}", shop.getId(), schluessel, cent, posten);
        hinweise.melden("GEBUEHR", shop.getId(), shop.getName(),
                "Gebühr " + Preis.euro(cent) + " weitergegeben: " + LadenNameMail.fuer(shop),
                "Für die " + anlass + " bei " + LadenNameMail.fuer(shop) + " (" + shop.getId() + ") steht eine Gebühr von "
                        + Preis.euro(cent) + " auf der nächsten Stripe-Rechnung des Ladens (" + steuerText() + "). "
                        + "Erlassen: in Stripe beim Kunden den offenen Rechnungsposten löschen.");
    }

    /** Steuersatz des Postens; null = keiner (auf der Rechnung gilt ohnehin keine Steuer). */
    private String steuersatz() {
        if (!gebuehrSteuersatz.isEmpty()) return gebuehrSteuersatz;
        if (aboSteuersatz.isEmpty()) return null;
        return ohneUst();
    }

    private String steuerText() {
        if (!gebuehrSteuersatz.isEmpty()) return "mit dem eingestellten Steuersatz";
        return "ohne Umsatzsteuer";
    }

    /**
     * Der 0-%-Satz bei Stripe: einmal angelegt, danach wiedergefunden
     * (Merker in metadata). Steuersaetze lassen sich bei Stripe nicht
     * loeschen - deshalb erst suchen, dann anlegen.
     */
    private String ohneUst() {
        String id = ohneUst;
        if (id != null) return id;
        for (JsonNode satz : api.get("/v1/tax_rates?active=true&limit=100").path("data")) {
            if (OHNE_UST_MERKER.equals(ZahlungBuchung.text(satz.path("metadata").path("stampit")))
                    && satz.path("percentage").asDouble(-1) == 0) {
                id = ZahlungBuchung.text(satz.path("id"));
                if (id != null) break;
            }
        }
        if (id == null) {
            Map<String, String> f = new LinkedHashMap<>();
            f.put("display_name", "Nicht steuerbar");
            f.put("description", "Rücklastschriftkosten, nicht steuerbarer Schadensersatz");
            f.put("percentage", "0");
            f.put("inclusive", "false");
            f.put("metadata[stampit]", OHNE_UST_MERKER);
            id = ZahlungBuchung.text(api.post("/v1/tax_rates", f, "stampit-" + OHNE_UST_MERKER).path("id"));
            if (id == null) throw new StripeFehler(0, "kein_steuersatz", "Stripe hat keinen Steuersatz angelegt");
            log.info("[GEBUEHR] 0-%-Steuersatz bei Stripe angelegt: {}", id);
        }
        ohneUst = id;
        return id;
    }

    static boolean sepa(JsonNode charge) {
        return "sepa_debit".equals(ZahlungBuchung.text(charge.path("payment_method_details").path("type")));
    }

    private static String vom(JsonNode charge) {
        JsonNode t = charge.path("created");
        return t.canConvertToLong() ? " vom " + DATUM.format(Instant.ofEpochSecond(t.asLong())) : "";
    }

    /**
     * Lohnt ein Wiederholen? Nicht erreichbar, 429, 5xx - und 409
     * idempotency_key_in_use: dieselbe Anfrage laeuft gerade parallel (Stripe
     * stellt doppelt zu). Das ist kein Fehler; als Fehler gemeldet, legte
     * jemand die Gebuehr womoeglich von Hand ein zweites Mal an.
     */
    private static boolean voruebergehend(StripeFehler e) {
        int s = e.getStatus();
        return s == 0 || s == 429 || s >= 500 || (s == 409 && "idempotency_key_in_use".equals(e.getCode()));
    }

    /**
     * Objekt frisch von Stripe; null = unbekannt oder dauerhaft verweigert
     * (mit WARN-Log). Pfad samt Kennung, etwa /v1/charges/ch_1.
     */
    private JsonNode objekt(String pfad) {
        int frage = pfad.indexOf('?');
        String ohneZusatz = frage < 0 ? pfad : pfad.substring(0, frage);
        String id = ohneZusatz.substring(ohneZusatz.lastIndexOf('/') + 1);
        if (!id.matches("[A-Za-z0-9_]+")) {
            log.warn("[GEBUEHR] ungueltige Kennung, nicht abgefragt: {}: keine Gebuehr", pfad);
            return null;
        }
        try {
            return api.get(pfad);
        } catch (StripeFehler e) {
            if (voruebergehend(e)) throw e;
            log.warn("[GEBUEHR] {} nicht lesbar (status={} code={}): keine Gebuehr", pfad, e.getStatus(), e.getCode());
            return null;
        }
    }
}
