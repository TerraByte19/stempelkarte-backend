package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Die IBAN, mit der der Laden eine offene Rechnung nachzahlt, gilt danach
 * auch fuer die naechsten Abbuchungen.
 *
 * <p>Der Fehler dahinter: Eine Abbuchung platzt (etwa falsche IBAN), der
 * Laden zahlt die offene Rechnung auf der Rechnungsseite von Stripe bzw. mit
 * "Jetzt zahlen" im Kundenportal mit einer neuen IBAN. Die Rechnung ist
 * bezahlt, am Abo bleibt aber die alte IBAN als Standard stehen - und die
 * naechste Abbuchung platzt wieder. Stripe uebernimmt die neue IBAN nur, wenn
 * das Abo payment_settings.save_default_payment_method = on_subscription hat
 * (Standard: off).
 *
 * <p>Zwei Wege, damit es sicher klappt:
 * <ol>
 *   <li>speichernEinschalten: Jedes Abo bekommt on_subscription. Die
 *       Bezahlseite (Checkout) kann das nicht mitgeben - subscription_data
 *       kennt kein payment_settings -, also wird es nachgereicht, sobald
 *       Stripe das Abo meldet. Das erreicht auch alle bestehenden Abos: jede
 *       Abbuchung, jeder Fehlschlag aendert das Abo und Stripe meldet es.</li>
 *   <li>nachziehen: Nach jeder bezahlten Rechnung wird nachgesehen, ob die
 *       IBAN dieser Zahlung der Standard am Abo ist, und sonst umgestellt.
 *       Das faengt Rechnungen ab, die schon offen waren, bevor das Abo
 *       on_subscription bekam (die Einstellung gilt fuer Rechnungen, die das
 *       Abo danach erzeugt), und jeden anderen Weg, auf dem Stripe sie nicht
 *       uebernimmt.</li>
 * </ol>
 *
 * <p>Umgestellt wird nur auf eine IBAN, mit der Stripe wieder abbuchen darf:
 * beim Stripe-Kunden des Ladens gespeichert (sonst nur einmal nutzbar) und mit
 * aktivem SEPA-Mandat fuer mehrere Abbuchungen. Taugt sie nicht, bekommt der
 * Betreiber einen Hinweis - die naechste Abbuchung liefe sonst still ueber
 * die alte IBAN.
 *
 * <p>Laeuft nach der Antwort an Stripe (ZahlungService.nachher) und wirft nie:
 * die Buchung ist da laengst gespeichert.
 */
@Service
public class ZahlungsmittelAbgleich {

    private static final Logger log = LoggerFactory.getLogger(ZahlungsmittelAbgleich.class);

    static final String SPEICHERN_AM_ABO = "on_subscription";
    static final String FELD_SPEICHERN = "payment_settings[save_default_payment_method]";

    /** Abo-Status, in denen Stripe das Abo aendern laesst und kuenftig abbucht. */
    private static final Set<String> AENDERBAR = Set.of("trialing", "active", "past_due", "unpaid");

    private final StripeApi api;
    private final ShopRepository shops;
    private final BetreiberHinweisService hinweise;

    public ZahlungsmittelAbgleich(StripeApi api, ShopRepository shops, BetreiberHinweisService hinweise) {
        this.api = api;
        this.shops = shops;
        this.hinweise = hinweise;
    }

    /**
     * abo ist das Abo-Objekt aus der Meldung von Stripe. Hat es die
     * Einstellung noch nicht, wird sie gesetzt. Ein veraltetes Objekt (die
     * Einstellung ist inzwischen da) kostet nur einen ueberfluessigen Aufruf.
     */
    void speichernEinschalten(JsonNode abo) {
        String aboId = ZahlungBuchung.text(abo.path("id"));
        try {
            if (!api.bereit() || !kennungOk(aboId)) return;
            if (!AENDERBAR.contains(ZahlungBuchung.text(abo.path("status")))) return;
            if (SPEICHERN_AM_ABO.equals(gespeichert(abo))) return;
            // Nur Abos, die einem Laden gehoeren; die Buchung ist schon gespeichert.
            if (shops.idsZuStripeAbo(aboId).isEmpty()) return;
            api.post("/v1/subscriptions/" + aboId, Map.of(FELD_SPEICHERN, SPEICHERN_AM_ABO));
            log.info("[ZAHLUNG] Abo speichert die IBAN einer Nachzahlung jetzt als Standard: abo={}", aboId);
        } catch (RuntimeException e) {
            // Nicht schlimm: nachziehen() faengt es ab, die naechste Meldung versucht es erneut.
            log.warn("[ZAHLUNG] Einstellung on_subscription nicht gesetzt: abo={} fehler={}", aboId, e.getMessage());
        }
    }

    /**
     * rechnung ist die Rechnung aus der Meldung invoice.paid. Stellt den
     * Standard am Abo (und am Stripe-Kunden, falls dort einer steht) auf die
     * IBAN um, mit der sie bezahlt wurde.
     */
    void nachziehen(JsonNode rechnung) {
        String aboId = ZahlungBuchung.aboDerRechnung(rechnung);
        String rechnungId = ZahlungBuchung.text(rechnung.path("id"));
        try {
            if (!api.bereit() || !kennungOk(aboId) || rechnung.path("amount_paid").asLong(0) <= 0) return;
            // Nur das laufende Abo eines Ladens: eine spaete Rechnung eines
            // ersetzten Abos soll am neuen nichts umstellen.
            List<String> laeden = shops.idsZuStripeAbo(aboId);
            if (laeden.size() != 1) return;

            String intentId = zahlungsvorgang(rechnung, rechnungId);
            if (!kennungOk(intentId)) return;
            JsonNode intent = api.get("/v1/payment_intents/" + intentId
                    + "?expand[]=payment_method&expand[]=latest_charge");
            if (!"succeeded".equals(ZahlungBuchung.text(intent.path("status")))) return;
            JsonNode neu = intent.path("payment_method");
            String neuId = ZahlungBuchung.kennung(neu);
            if (neuId == null) return;

            JsonNode abo = api.get("/v1/subscriptions/" + aboId
                    + "?expand[]=default_payment_method&expand[]=customer.invoice_settings.default_payment_method");
            if (!AENDERBAR.contains(ZahlungBuchung.text(abo.path("status")))) return;
            JsonNode bisher = abo.path("default_payment_method");
            String bisherId = ZahlungBuchung.kennung(bisher);
            String kunde = ZahlungBuchung.kennung(abo.path("customer"));
            JsonNode kundeStandard = abo.path("customer").path("invoice_settings").path("default_payment_method");
            String kundeStandardId = ZahlungBuchung.kennung(kundeStandard);

            // Hat der Laden nach dieser Zahlung selbst eine andere IBAN
            // hinterlegt, bleibt die neuere - am Abo wie beim Kunden. Bei SEPA
            // liegen Tage zwischen Zahlung und invoice.paid; das Kundenportal
            // setzt dabei den Standard des Kunden (und der Abos). Dann wird
            // gar nichts umgestellt, auch nicht der jeweils andere Standard.
            if (neuer(bisher, neuId, neu) || neuer(kundeStandard, neuId, neu)) {
                log.info("[ZAHLUNG] Neuere IBAN am Abo/Kunden bleibt: abo={} rechnung={}", aboId, rechnungId);
                return;
            }

            if (!neuId.equals(bisherId)) {
                String grund = taugtNicht(neu, intent, kunde);
                if (grund != null) {
                    melden(laeden.get(0), rechnungId, grund);
                    return;
                }
                Map<String, String> f = new LinkedHashMap<>();
                f.put("default_payment_method", neuId);
                if (!SPEICHERN_AM_ABO.equals(gespeichert(abo))) f.put(FELD_SPEICHERN, SPEICHERN_AM_ABO);
                api.post("/v1/subscriptions/" + aboId, f);
                log.info("[ZAHLUNG] IBAN der Nachzahlung ist jetzt Standard am Abo: laden={} abo={} rechnung={}",
                        laeden.get(0), aboId, rechnungId);
            }

            // Das Kundenportal zeigt den Standard des Kunden. Steht dort noch
            // die alte IBAN, wuerde der Laden sie fuer die gueltige halten.
            if (kundeStandardId != null && !kundeStandardId.equals(neuId) && kennungOk(kunde)) {
                api.post("/v1/customers/" + kunde, Map.of("invoice_settings[default_payment_method]", neuId));
                log.info("[ZAHLUNG] IBAN der Nachzahlung ist jetzt Standard beim Stripe-Kunden: laden={} kunde={}",
                        laeden.get(0), kunde);
            }
        } catch (RuntimeException e) {
            log.warn("[ZAHLUNG] Zahlungsmittel nach bezahlter Rechnung nicht abgeglichen: abo={} rechnung={} fehler={}",
                    aboId, rechnungId, e.getMessage());
        }
    }

    /**
     * Darf Stripe mit diesem Zahlungsmittel wieder abbuchen? null = ja,
     * sonst der Grund (als Nebensatz nach "weil"). Nur ein beim Kunden gespeichertes Zahlungsmittel ist
     * wiederverwendbar (Stripe nimmt am Abo auch nichts anderes an); eine
     * Lastschrift braucht dazu ein aktives Mandat fuer mehrere Abbuchungen.
     */
    private String taugtNicht(JsonNode zahlungsmittel, JsonNode intent, String kunde) {
        if (!zahlungsmittel.isObject()) return "Stripe das Zahlungsmittel nicht mitgeliefert hat";
        if (kunde == null || !kunde.equals(ZahlungBuchung.kennung(zahlungsmittel.path("customer")))) {
            return "Stripe die IBAN nur für diese eine Zahlung genutzt und nicht gespeichert hat";
        }
        if (!"sepa_debit".equals(ZahlungBuchung.text(zahlungsmittel.path("type")))) return null;
        String mandatId = ZahlungBuchung.kennung(intent.path("latest_charge")
                .path("payment_method_details").path("sepa_debit").path("mandate"));
        if (!kennungOk(mandatId)) return "es zur IBAN kein SEPA-Mandat gibt";
        JsonNode mandat = api.get("/v1/mandates/" + mandatId);
        if (!"active".equals(ZahlungBuchung.text(mandat.path("status")))) return "das SEPA-Mandat nicht aktiv ist";
        if (!"multi_use".equals(ZahlungBuchung.text(mandat.path("type")))) {
            return "das SEPA-Mandat nur für diese eine Abbuchung gilt";
        }
        return null;
    }

    /** Zahlungsvorgang der Rechnung: bis API-Version 2025-03-31 payment_intent, danach unter payments. */
    private String zahlungsvorgang(JsonNode rechnung, String rechnungId) {
        String id = ZahlungBuchung.kennung(rechnung.path("payment_intent"));
        if (id != null || !rechnung.has("parent") || !kennungOk(rechnungId)) return id;
        JsonNode mitZahlungen = api.get("/v1/invoices/" + rechnungId + "?expand[]=payments");
        return ZahlungBuchung.kennung(ZahlungBuchung.bezahlteZahlung(mitZahlungen.path("payments"))
                .path("payment_intent"));
    }

    private void melden(String shopId, String rechnungId, String grund) {
        String name = shops.findById(shopId).map(Shop::getName).orElse(shopId);
        log.warn("[ZAHLUNG] IBAN der Nachzahlung nicht uebernommen: laden={} rechnung={} grund={}",
                shopId, rechnungId, grund);
        hinweise.melden("ZAHLUNGSMITTEL", shopId, name, "Neue IBAN nicht übernommen: " + name,
                name + " (" + shopId + ") hat die Rechnung " + rechnungId + " mit einer anderen IBAN bezahlt. "
                        + "Am Abo bleibt aber die bisherige IBAN, weil " + grund + ". Die nächste Abbuchung "
                        + "läuft also über die bisherige IBAN. Bitte in Stripe prüfen und den Laden bitten, "
                        + "die IBAN unter „Zahlung verwalten“ zu ändern.");
    }

    /**
     * Ist standard ein anderes, spaeter angelegtes Zahlungsmittel als das der
     * Zahlung? Ohne Anlagedatum (nur Kennung geliefert) nein: dann gilt die
     * IBAN der Zahlung, wie bisher.
     */
    private static boolean neuer(JsonNode standard, String neuId, JsonNode neu) {
        String id = ZahlungBuchung.kennung(standard);
        return id != null && !id.equals(neuId) && standard.isObject()
                && standard.path("created").asLong(0) > neu.path("created").asLong(0);
    }

    private static String gespeichert(JsonNode abo) {
        return ZahlungBuchung.text(abo.path("payment_settings").path("save_default_payment_method"));
    }

    /** Kennungen gehen in die Adresse: nur, was wie eine Kennung von Stripe aussieht. */
    private static boolean kennungOk(String id) {
        return id != null && id.matches("[A-Za-z0-9_]+");
    }
}
