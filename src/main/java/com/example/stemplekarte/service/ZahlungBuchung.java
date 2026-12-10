package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopPayment;
import com.example.stemplekarte.model.StripeEreignis;
import com.example.stemplekarte.repository.ShopPaymentRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StripeEreignisRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Schreibt den Stand von Stripe an den Laden: Abo, "bezahlt bis", Frist bis
 * zur Sperre. Jede Methode ist eine Transaktion.
 *
 * <p>Reihenfolge in jeder Methode: erst den Laden mit Zeilensperre laden,
 * dann den Stand frisch von Stripe holen, dann schreiben. So arbeiten zwei
 * Meldungen zum selben Laden nacheinander, und die zweite sieht bei Stripe
 * und in der Datenbank, was die erste hinterlassen hat. Stripe liefert
 * Meldungen weder in der richtigen Reihenfolge noch einzeln.
 *
 * <p>Jedes Ereignis wirkt nur einmal (Tabelle stripe_events). Schlaegt die
 * Verarbeitung fehl, rollt auch der Merker zurueck und Stripe schickt das
 * Ereignis erneut.
 */
@Service
public class ZahlungBuchung {

    private static final Logger log = LoggerFactory.getLogger(ZahlungBuchung.class);

    /** So lange laeuft nach einer fehlgeschlagenen Abbuchung noch alles. */
    public static final int FRIST_TAGE = 7;

    private static final Set<String> LAEUFT = Set.of("trialing", "active");
    private static final Set<String> OFFEN = Set.of("past_due", "unpaid");
    private static final Set<String> ENDE = Set.of("canceled", "incomplete_expired");

    public enum Art { EINGERICHTET, FEHLGESCHLAGEN, ZURUECKGEHOLT, BEENDET }

    /**
     * Was nach der Transaktion per Mail rausgeht (ZahlungService).
     * gratisBisAbbuchung: der Gratis-Monat reicht bis zur naechsten Abbuchung.
     * Sonst liegt sie spaeter, weil der Laden vorausbezahlt hat.
     */
    public record Nachricht(Art art, String shopId, String name, String email,
                            Instant gesperrtAb, Instant naechsteAbbuchung, String stripeStatus,
                            boolean selbstAngemeldet, boolean gratisBisAbbuchung) {}

    /**
     * Was die Meldung selbst ueber ihren Laden sagt. Damit wird der Laden
     * gefunden, bevor irgendetwas von Stripe geholt wird. Jedes Feld darf
     * null sein.
     */
    public record Hinweis(String shopId, String aboId, String kunde) {}

    private final ShopRepository shops;
    private final ShopPaymentRepository payments;
    private final StripeEreignisRepository ereignisse;
    private final StripeApi api;

    public ZahlungBuchung(ShopRepository shops, ShopPaymentRepository payments,
                          StripeEreignisRepository ereignisse, StripeApi api) {
        this.shops = shops;
        this.payments = payments;
        this.ereignisse = ereignisse;
        this.api = api;
    }

    /** Abo angelegt, geaendert oder beendet. */
    @Transactional
    public List<Nachricht> aboStand(String ereignisId, String typ, Hinweis hinweis, Instant jetzt) {
        if (!neu(ereignisId, typ)) return List.of();
        Shop shop = sperren(hinweis);
        if (shop == null || hinweis.aboId() == null) return List.of();
        JsonNode abo = abo(hinweis.aboId());
        List<Nachricht> out = new ArrayList<>();
        if (gehoertZu(shop, abo)) uebernehmen(shop, abo, jetzt, out);
        shops.save(shop);
        return out;
    }

    /** Rechnung bezahlt: Zahlung buchen, "bezahlt bis" setzen, Frist loeschen. */
    @Transactional
    public List<Nachricht> bezahlt(String ereignisId, String typ, Hinweis hinweis,
                                   String rechnungId, Instant jetzt) {
        if (!neu(ereignisId, typ)) return List.of();
        Shop shop = sperren(hinweis);
        if (shop == null || hinweis.aboId() == null || rechnungId == null) return List.of();
        JsonNode rechnung = api.get("/v1/invoices/" + rechnungId);
        JsonNode abo = abo(hinweis.aboId());
        List<Nachricht> out = new ArrayList<>();
        if (!gehoertZu(shop, abo)) return out;
        // false = Rechnung eines alten, schon ersetzten Abos. Das Geld ist
        // trotzdem da und wird gebucht; nur der Stand des Abos bleibt.
        boolean aktuellesAbo = uebernehmen(shop, abo, jetzt, out);

        String referenz = "STRIPE-" + rechnungId;
        long cent = rechnung.path("amount_paid").asLong(0);
        boolean neuGebucht = payments.findByReference(referenz).isEmpty();
        if (neuGebucht) {
            LocalDate bis = zeitraumEnde(rechnung, abo);
            if (bis == null) bis = jetzt.atZone(AboService.BERLIN).toLocalDate();
            BigDecimal betrag = BigDecimal.valueOf(cent, 2);
            LocalDate vorher = shop.getPaidUntil();
            LocalDate nachher = vorher == null || bis.isAfter(vorher) ? bis : vorher;
            Preis.Zahlweise z = Preis.Zahlweise.von(zahlweise(abo));
            int monate = betrag.signum() == 0 ? 0 : (z != null ? z.monate() : 1);
            payments.save(ShopPayment.create(shop.getId(), referenz, betrag, monate,
                    vorher, nachher, ShopPayment.QUELLE_STRIPE));
            shop.setPaidUntil(nachher);
            log.info("[ZAHLUNG] gebucht: laden={} referenz={} betrag={} bezahltBis={}",
                    shop.getId(), referenz, betrag, nachher);
        }
        if (aktuellesAbo && LAEUFT.contains(shop.getStripeStatus()) && shop.getZahlungsFrist() != null) {
            if (!shop.sperreWegenAusfall()) {
                log.info("[ZAHLUNG] Frist geloescht nach Zahlung: laden={} grund={} warAb={}",
                        shop.getId(), shop.getZahlungsFristGrund(), shop.getZahlungsFrist());
                shop.setZahlungGesperrtAb(null);
            } else if (cent <= 0) {
                // Gratis-Rechnung (Testzeitraum des neuen Abos): kein Geld, kein Ende des Ausfalls.
                log.info("[ZAHLUNG] Rechnung ueber 0 Euro, Frist wegen Ausfall bleibt: laden={} gesperrtAb={}",
                        shop.getId(), shop.getZahlungsFrist());
            } else if (!neuGebucht) {
                // Dieselbe Rechnung, nochmals gemeldet: sie war schon gebucht, als
                // der Ausfall kam - etwa die danach zurueckgeholte Lastschrift.
                log.info("[ZAHLUNG] Rechnung schon gebucht, Frist wegen Ausfall bleibt: laden={} rechnung={}",
                        shop.getId(), rechnungId);
            } else if (!geldDa(rechnung)) {
                // Die Rueckholung kam vor der Meldung "bezahlt" derselben Zahlung an.
                log.warn("[ZAHLUNG] Rechnung bezahlt, Abbuchung aber zurueckgeholt/erstattet - Frist bleibt: "
                        + "laden={} rechnung={} gesperrtAb={}", shop.getId(), rechnungId, shop.getZahlungsFrist());
            } else {
                log.info("[ZAHLUNG] Frist wegen Ausfall geloescht nach Zahlung: laden={} warAb={}",
                        shop.getId(), shop.getZahlungsFrist());
                shop.setZahlungGesperrtAb(null);
            }
        } else if (aktuellesAbo && ENDE.contains(shop.getStripeStatus()) && shop.getZahlungsFrist() != null
                && cent > 0 && neuGebucht && !ausfallOhneGeld(shop, rechnung, rechnungId)) {
            // Abo schon beendet (etwa: Stripe kuendigt nach fehlgeschlagenen
            // Versuchen), die offene Rechnung wird danach doch bezahlt. Der
            // Ausfall ist erledigt; gesperrt wird wie bei jedem beendeten Abo
            // am Ende des bezahlten Zeitraums - und der kann gerade laenger
            // geworden sein. Nur bei frisch gebuchtem Geld: dieselbe Rechnung,
            // nochmals gemeldet, hebt etwa eine danach zurueckgeholte
            // Lastschrift nicht wieder auf.
            Instant alt = shop.getZahlungsFrist();
            Instant ende = endeBezahlt(shop, jetzt);
            if (shop.sperreWegenAusfall()) {
                shop.setZahlungGesperrtAb(ende, Shop.SPERRE_ENDE);
                log.info("[ZAHLUNG] Ausfall nachgezahlt, Abo beendet - Frist jetzt Ende des bezahlten Zeitraums: "
                        + "laden={} vorher={} gesperrtAb={}", shop.getId(), alt, ende);
            } else if (ende.isAfter(alt)) {
                shop.setZahlungGesperrtAb(ende, Shop.SPERRE_ENDE);
                log.info("[ZAHLUNG] Abo beendet, Zahlung verlaengert die Frist: laden={} vorher={} gesperrtAb={}",
                        shop.getId(), alt, ende);
            }
            // Die Mail "Abo beendet" aus dieser Meldung nennt das neue Datum.
            out.replaceAll(n -> nachricht(n.art(), shop));
        }
        shops.save(shop);
        return out;
    }

    /**
     * Sperre nach beendetem Abo: Tag nach "bezahlt bis", 0 Uhr Berlin. Ohne
     * bezahlten Zeitraum dieselbe Frist wie nach einer fehlgeschlagenen
     * Abbuchung. Nie in der Vergangenheit.
     */
    private static Instant endeBezahlt(Shop shop, Instant jetzt) {
        Instant ende = shop.getPaidUntil() != null
                ? shop.getPaidUntil().plusDays(1).atStartOfDay(AboService.BERLIN).toInstant()
                : jetzt.plus(Duration.ofDays(FRIST_TAGE));
        return ende.isBefore(jetzt) ? jetzt : ende;
    }

    /** Abbuchung fehlgeschlagen: Frist setzen, wenn noch keine laeuft. */
    @Transactional
    public List<Nachricht> fehlgeschlagen(String ereignisId, String typ, Hinweis hinweis,
                                          String rechnungId, Instant jetzt) {
        if (!neu(ereignisId, typ)) return List.of();
        Shop shop = sperren(hinweis);
        if (shop == null || hinweis.aboId() == null) return List.of();
        JsonNode abo = abo(hinweis.aboId());
        List<Nachricht> out = new ArrayList<>();
        // Frisch geholt: hat Stripe inzwischen doch abgebucht (Status active)
        // oder ist die Rechnung inzwischen bezahlt (etwa nach beendetem Abo
        // im Kundenportal), ist die Meldung ueberholt und setzt keine Frist.
        if (gehoertZu(shop, abo) && uebernehmen(shop, abo, jetzt, out)
                && !LAEUFT.contains(shop.getStripeStatus())) {
            if (rechnungBezahlt(rechnungId)) {
                log.info("[ZAHLUNG] Fehlschlag ueberholt, Rechnung inzwischen bezahlt: laden={} rechnung={}",
                        shop.getId(), rechnungId);
            } else {
                fristSetzen(shop, jetzt, out);
            }
        }
        shops.save(shop);
        return out;
    }

    /** Der Laden hat eine Lastschrift bei seiner Bank zurueckgeholt. */
    @Transactional
    public List<Nachricht> zurueckgeholt(String ereignisId, String typ, String kundenId, Instant jetzt) {
        if (!neu(ereignisId, typ)) return List.of();
        Shop shop = sperren(new Hinweis(null, null, kundenId));
        if (shop == null) return List.of();
        // Wie fehlgeschlagen: in 7 Tagen gesperrt. Laeuft schon eine kuerzere
        // Frist, bleibt sie; eine laengere (etwa Ende des bezahlten Zeitraums
        // nach beendetem Abo) wird gekuerzt - das Geld dafuer ist ja wieder weg.
        // Die Frist faellt ab jetzt nur noch mit Geld, nicht mit einem neuen Abo.
        Instant sieben = jetzt.plus(Duration.ofDays(FRIST_TAGE));
        Instant ab = shop.getZahlungsFrist() != null && shop.getZahlungsFrist().isBefore(sieben)
                ? shop.getZahlungsFrist() : sieben;
        shop.setZahlungGesperrtAb(ab, Shop.SPERRE_AUSFALL);
        shops.save(shop);
        log.warn("[ZAHLUNG] Lastschrift zurueckgeholt: laden={} gesperrtAb={}",
                shop.getId(), shop.getZahlungsFrist());
        return List.of(nachricht(Art.ZURUECKGEHOLT, shop));
    }

    /**
     * Stripe-Kunde des Ladens, einmal je Laden angelegt. Mit Zeilensperre:
     * zwei Klicks zur selben Zeit legen nicht zwei Kunden an, und gespeichert
     * wird der frisch geladene Laden, kein veralteter Stand.
     */
    @Transactional
    public String kunde(String shopId) {
        Shop shop = shops.ladeMitSperre(shopId)
                .orElseThrow(() -> new java.util.NoSuchElementException("Laden nicht gefunden"));
        if (shop.getStripeCustomerId() != null) return shop.getStripeCustomerId();
        java.util.Map<String, String> f = new java.util.LinkedHashMap<>();
        f.put("email", shop.getEmail());
        f.put("name", shop.getName());
        f.put("metadata[shopId]", shop.getId());
        String id = text(api.post("/v1/customers", f).path("id"));
        if (id == null) throw new StripeFehler(0, "kein_kunde", "Stripe hat keinen Kunden angelegt");
        shop.setStripeCustomerId(id);
        shops.save(shop);
        return id;
    }

    // ── intern ──────────────────────────────────────────────────────────

    private boolean neu(String ereignisId, String typ) {
        if (ereignisId == null || ereignisId.isBlank()) return true;
        if (ereignisse.existsById(ereignisId)) {
            log.info("[ZAHLUNG] Ereignis schon verarbeitet: {}", ereignisId);
            return false;
        }
        ereignisse.save(StripeEreignis.create(ereignisId, typ));
        return true;
    }

    /** Immer frisch von Stripe - und erst, wenn die Sperre am Laden gehalten wird. */
    private JsonNode abo(String aboId) {
        return api.get("/v1/subscriptions/" + aboId);
    }

    /** Rechnung frisch von Stripe; null = keine Kennung oder bei Stripe unbekannt. */
    private JsonNode rechnungFrisch(String rechnungId) {
        if (rechnungId == null) return null;
        try {
            return api.get("/v1/invoices/" + rechnungId);
        } catch (StripeFehler e) {
            if (e.nichtGefunden()) return null;
            throw e;
        }
    }

    private boolean rechnungBezahlt(String rechnungId) {
        JsonNode r = rechnungFrisch(rechnungId);
        return r != null && "paid".equals(text(r.path("status")));
    }

    /**
     * Frist wegen Ausfall, aber das Geld dieser Rechnung ist nicht (mehr) da.
     * Nur bei einer Ausfall-Frist wird bei Stripe nachgesehen.
     */
    private boolean ausfallOhneGeld(Shop shop, JsonNode rechnung, String rechnungId) {
        if (!shop.sperreWegenAusfall() || geldDa(rechnung)) return false;
        log.warn("[ZAHLUNG] Nachzahlung, Abbuchung aber zurueckgeholt/erstattet - Frist wegen Ausfall bleibt: "
                + "laden={} rechnung={} gesperrtAb={}", shop.getId(), rechnungId, shop.getZahlungsFrist());
        return true;
    }

    /**
     * Ist das Geld einer bezahlten Rechnung wirklich da? Nein, wenn nichts
     * gezahlt wurde oder die Abbuchung angefochten (Lastschrift
     * zurueckgeholt) oder erstattet ist. Stripe meldet die Rueckholung nicht
     * zwingend nach "bezahlt": kam sie zuerst, darf die schon zurueckgeholte
     * Rechnung die Frist nicht aufheben.
     *
     * <p>Die Abbuchung: charge bzw. payment_intent -> latest_charge, in
     * der neuen API-Form unter payments (zahlungDerRechnung). Ohne Abbuchung
     * (ausserhalb von Stripe bezahlt, Guthaben) zaehlt amount_paid. Nicht lesbar (404 und andere dauerhafte
     * 4xx): nein, die Frist bleibt. Voruebergehende Fehler (429, 5xx, nicht
     * erreichbar) fliegen weiter - Stripe stellt erneut zu.
     */
    private boolean geldDa(JsonNode rechnung) {
        if (rechnung == null || rechnung.path("amount_paid").asLong(0) <= 0) return false;
        RechnungsZahlung z = zahlungDerRechnung(rechnung, "paid", this::stripeObjekt);
        if (!z.lesbar()) return false;
        String abbuchung = z.abbuchung();
        String zahlung = z.vorgang();
        if (abbuchung == null && zahlung != null) {
            JsonNode intent = stripeObjekt("/v1/payment_intents/", zahlung, "");
            if (intent == null) return false;
            abbuchung = kennung(intent.path("latest_charge"));
        }
        if (abbuchung == null) return true;
        JsonNode charge = stripeObjekt("/v1/charges/", abbuchung, "");
        if (charge == null) return false;
        // disputed bleibt auch nach einer gewonnenen Anfechtung true - die Frist
        // faellt dann erst mit der naechsten Zahlung (oder von Hand). refunded
        // heisst voll erstattet; eine Teilerstattung zaehlt als "Geld da".
        return !charge.path("disputed").asBoolean(false) && !charge.path("refunded").asBoolean(false);
    }

    /**
     * Aus invoice.payments eine mit diesem Status - bei mehreren die
     * Standard-Zahlung (is_default), sonst die erste davon -, ohne solche
     * die erste ueberhaupt; das Feld payment daraus.
     */
    static JsonNode zahlungAusListe(JsonNode zahlungen, String status) {
        JsonNode erste = null;
        JsonNode ersteMitStatus = null;
        for (JsonNode z : zahlungen.path("data")) {
            if (erste == null) erste = z;
            if (!status.equals(text(z.path("status")))) continue;
            if (z.path("is_default").asBoolean(false)) return z.path("payment");
            if (ersteMitStatus == null) ersteMitStatus = z;
        }
        JsonNode gewaehlt = ersteMitStatus != null ? ersteMitStatus : erste;
        return gewaehlt == null ? MissingNode.getInstance() : gewaehlt.path("payment");
    }

    /**
     * Zahlung einer Rechnung bei Stripe: Abbuchung (ch_...) und/oder
     * Zahlungsvorgang (pi_...). lesbar = false: die Rechnung liess sich
     * bei Stripe nicht nachlesen, es ist also offen, ob es eine gibt.
     */
    record RechnungsZahlung(String abbuchung, String vorgang, boolean lesbar) {
        static final RechnungsZahlung KEINE = new RechnungsZahlung(null, null, true);
        static final RechnungsZahlung UNLESBAR = new RechnungsZahlung(null, null, false);

        boolean gefunden() { return abbuchung != null || vorgang != null; }
    }

    /**
     * Zahlung einer Rechnung, egal in welcher API-Form. Bis Version
     * 2025-03-31 (basil) stehen charge und payment_intent an der Rechnung,
     * danach nur unter payments (InvoicePayment) - und das nur mit
     * expand[]=payments. Meldungen kommen in der Version des
     * Webhook-Endpunkts, unsere Anfragen in STRIPE_API_VERSION; beide
     * koennen verschieden sein. Deshalb:
     * <ol>
     *   <li>charge/payment_intent/payments an der Rechnung selbst,</li>
     *   <li>sonst - nur bei der neuen Form (parent) - die Rechnung frisch
     *       holen: in der alten Version hat sie charge/payment_intent wieder,</li>
     *   <li>hat auch sie die neue Form, mit expand[]=payments nachfragen (die
     *       alte Version lehnte dieses expand ab, deshalb erst danach).</li>
     * </ol>
     * Aus payments zaehlt eine mit Status bevorzugt (paid fuer eine
     * bezahlte, open fuer eine geplatzte Rechnung; bei mehreren die mit
     * is_default), sonst die erste.
     *
     * @param holen Pfad -> Objekt frisch von Stripe; null = nicht lesbar
     */
    static RechnungsZahlung zahlungDerRechnung(JsonNode rechnung, String bevorzugt,
                                               java.util.function.Function<String, JsonNode> holen) {
        if (rechnung == null) return RechnungsZahlung.KEINE;
        RechnungsZahlung direkt = zahlungAn(rechnung, bevorzugt);
        // Alte Form ohne Kennung heisst wirklich: keine Abbuchung.
        if (direkt.gefunden() || !rechnung.has("parent")) return direkt;
        String rechnungId = text(rechnung.path("id"));
        // Neue Form ohne brauchbare Kennung: ob es eine Zahlung gibt, ist offen.
        if (rechnungId == null || !rechnungId.matches("[A-Za-z0-9_]+")) return RechnungsZahlung.UNLESBAR;
        JsonNode frisch = holen.apply("/v1/invoices/" + rechnungId);
        if (frisch == null) return RechnungsZahlung.UNLESBAR;
        RechnungsZahlung z = zahlungAn(frisch, bevorzugt);
        if (z.gefunden() || !frisch.has("parent")) return z;
        JsonNode mitZahlungen = holen.apply("/v1/invoices/" + rechnungId + "?expand[]=payments");
        if (mitZahlungen == null) return RechnungsZahlung.UNLESBAR;
        return zahlungAn(mitZahlungen, bevorzugt);
    }

    private static RechnungsZahlung zahlungAn(JsonNode rechnung, String bevorzugt) {
        String abbuchung = kennung(rechnung.path("charge"));
        String vorgang = kennung(rechnung.path("payment_intent"));
        if (abbuchung == null && vorgang == null) {
            JsonNode zahlung = zahlungAusListe(rechnung.path("payments"), bevorzugt);
            abbuchung = kennung(zahlung.path("charge"));
            vorgang = kennung(zahlung.path("payment_intent"));
        }
        return new RechnungsZahlung(abbuchung, vorgang, true);
    }

    /**
     * Objekt frisch von Stripe. null = Kennung sieht nicht wie eine von
     * Stripe aus, Stripe kennt das Objekt nicht (404) oder verweigert es
     * dauerhaft (andere 4xx, etwa 403 bei eingeschraenktem Schluessel).
     * Nur voruebergehende Fehler (429, 5xx, nicht erreichbar) fliegen weiter:
     * Ein dauerhafter Fehler wuerde die ganze Buchung zurueckrollen, Stripe
     * wiederholte drei Tage lang vergeblich, und die Zahlung waere verloren.
     *
     * <p>Kein Betreiber-Hinweis von hier: Hinweise gehen erst nach der
     * Transaktion raus (ZahlungService); hier bleibt es beim log.error.
     */
    private JsonNode stripeObjekt(String pfad, String id, String zusatz) {
        // Die Kennung geht in die Adresse: nur, was wie eine Kennung von Stripe aussieht.
        if (!id.matches("[A-Za-z0-9_]+")) {
            log.warn("[ZAHLUNG] Ungueltige Kennung von Stripe, nicht abgefragt: {}{}", pfad, id);
            return null;
        }
        try {
            return api.get(pfad + id + zusatz);
        } catch (StripeFehler e) {
            if (e.nichtGefunden()) return null;
            int status = e.getStatus();
            if (status == 0 || status == 429 || status >= 500) throw e;
            log.error("[ZAHLUNG] Stripe verweigert {}{} dauerhaft (status={} code={} meldung={}): "
                    + "Frist wegen Ausfall bleibt, bitte von Hand pruefen", pfad, id, status, e.getCode(), e.getMessage());
            return null;
        }
    }

    /**
     * Wie stripeObjekt(pfad, id, zusatz), aber mit einem Pfad samt Kennung
     * und Zusatz, etwa /v1/invoices/in_1?expand[]=payments.
     */
    private JsonNode stripeObjekt(String pfadMitKennung) {
        int frage = pfadMitKennung.indexOf('?');
        String vorne = frage < 0 ? pfadMitKennung : pfadMitKennung.substring(0, frage);
        int schnitt = vorne.lastIndexOf('/') + 1;
        return stripeObjekt(vorne.substring(0, schnitt), vorne.substring(schnitt),
                frage < 0 ? "" : pfadMitKennung.substring(frage));
    }

    /**
     * Laden zur Meldung, mit Zeilensperre. Null = gehoert zu keinem Laden.
     * Vor der Sperre wird nur die Kennung gesucht, nie der Laden geladen.
     */
    private Shop sperren(Hinweis h) {
        String shopId = h.shopId() != null && shops.existsById(h.shopId()) ? h.shopId() : null;
        if (shopId == null && h.aboId() != null) shopId = einzige(shops.idsZuStripeAbo(h.aboId()));
        if (shopId == null && h.kunde() != null) shopId = einzige(shops.idsZuStripeKunde(h.kunde()));
        Shop shop = shopId == null ? null : shops.ladeMitSperre(shopId).orElse(null);
        if (shop == null) {
            log.warn("[ZAHLUNG] Meldung ohne passenden Laden: abo={} kunde={}", h.aboId(), h.kunde());
        }
        return shop;
    }

    private static String einzige(List<String> ids) {
        return ids.size() == 1 ? ids.get(0) : null;
    }

    /** Das Abo gehoert dem Stripe-Kunden dieses Ladens (oder der Laden hat noch keinen). */
    private boolean gehoertZu(Shop shop, JsonNode abo) {
        String kunde = kennung(abo.path("customer"));
        if (shop.getStripeCustomerId() != null && kunde != null && !shop.getStripeCustomerId().equals(kunde)) {
            log.warn("[ZAHLUNG] Abo gehoert zu einem anderen Stripe-Kunden, ignoriert: laden={} abo={}",
                    shop.getId(), text(abo.path("id")));
            return false;
        }
        if (shop.getStripeCustomerId() == null && kunde != null) shop.setStripeCustomerId(kunde);
        return true;
    }

    /**
     * Stand des Abos an den Laden schreiben. false = das Abo ist ein altes,
     * schon ersetztes - dann aendert sich am Stand nichts.
     */
    private boolean uebernehmen(Shop shop, JsonNode abo, Instant jetzt, List<Nachricht> out) {
        String aboId = text(abo.path("id"));
        String status = text(abo.path("status"));
        if (aboId == null || status == null) return false;

        boolean dasselbe = aboId.equals(shop.getStripeSubscriptionId());
        if (shop.getStripeSubscriptionId() != null && !dasselbe && ENDE.contains(status)) {
            log.info("[ZAHLUNG] Altes Abo beendet, ignoriert: laden={} abo={}", shop.getId(), aboId);
            return false;
        }
        if (shop.hatLaufendesAbo() && !dasselbe) {
            // Zwei Bezahlseiten wurden abgeschlossen: bei Stripe laufen jetzt zwei Abos.
            log.error("[ZAHLUNG] ZWEITES ABO fuer Laden {}: alt={} neu={} - eines bitte in Stripe kuendigen",
                    shop.getId(), shop.getStripeSubscriptionId(), aboId);
        }
        String statusAlt = dasselbe ? shop.getStripeStatus() : null;
        boolean liefSchon = statusAlt != null && (LAEUFT.contains(statusAlt) || OFFEN.contains(statusAlt));

        shop.setStripeAbo(aboId, status, zahlweise(abo), periodeBis(abo), kuendigung(abo));
        promo(shop, abo);

        if (LAEUFT.contains(status)) {
            // Erst mit der ersten Abbuchung endet die Testphase. Solange das
            // Abo selbst noch gratis laeuft (trialing), bleibt sie stehen:
            // kuendigt der Laden vorher, gilt wieder der normale Gratis-Monat.
            if ("active".equals(status) && shop.getTestBis() != null) shop.setTestBis(null);
            if (!liefSchon) {
                if (shop.sperreWegenAusfall()) {
                    // Ein SEPA-Abo ist sofort active, das Geld kommt erst Tage
                    // spaeter. Fiele die Sperre hier, koennte ein Laden mit
                    // geplatzter Lastschrift kuendigen, neu abschliessen und
                    // waere frei - und beim naechsten Platzen gaebe es wieder
                    // 7 Tage. Deshalb bleibt die Frist bis zur bezahlten Rechnung.
                    log.warn("[ZAHLUNG] neues Abo nach Ausfall, Frist bleibt bis zur Zahlung: laden={} gesperrtAb={}",
                            shop.getId(), shop.getZahlungsFrist());
                } else {
                    shop.setZahlungGesperrtAb(null);
                }
                out.add(nachricht(Art.EINGERICHTET, shop));
                log.info("[ZAHLUNG] eingerichtet: laden={} abo={} status={} zahlweise={}",
                        shop.getId(), aboId, status, shop.getZahlweise());
            } else if ("active".equals(status) && OFFEN.contains(statusAlt) && shop.sperreWegenAusfall()) {
                // Offenes Abo wieder active. Kam invoice.paid, als Stripe das
                // Abo noch als past_due/unpaid zeigte, hat diese Meldung die
                // Frist nicht geloescht. Ist die letzte Rechnung mit Geld
                // bezahlt, ist der Ausfall erledigt.
                JsonNode letzte = rechnungFrisch(kennung(abo.path("latest_invoice")));
                if (letzte != null && "paid".equals(text(letzte.path("status"))) && geldDa(letzte)) {
                    log.info("[ZAHLUNG] Frist geloescht, Abo wieder active und letzte Rechnung bezahlt: "
                            + "laden={} warAb={}", shop.getId(), shop.getZahlungsFrist());
                    shop.setZahlungGesperrtAb(null);
                }
            }
        } else if (OFFEN.contains(status)) {
            fristSetzen(shop, jetzt, out);
        } else if (ENDE.contains(status)) {
            // Nur beim Wechsel auf beendet: eine spaete oder doppelte Meldung zum
            // selben, schon beendeten Abo setzt keine Frist neu - sonst kaeme
            // nach einer Aufhebung durch den Admin die Sperre (und das
            // Vertragsende) zurueck.
            if (!status.equals(statusAlt)) endeFristSetzen(shop, jetzt);
            if (!status.equals(statusAlt)) {
                out.add(nachricht(Art.BEENDET, shop));
                log.info("[ZAHLUNG] Abo beendet: laden={} gesperrtAb={}", shop.getId(), shop.getZahlungsFrist());
            }
        }
        return true;
    }

    // ── Rabatt / Promo-Code ─────────────────────────────────────────────

    /**
     * Rabatt des Abos an den Laden schreiben (nur zur Anzeige im Admin).
     * Faellt der Rabatt weg, bleibt der letzte Code stehen.
     * Wirft nie: ein Fehler hier darf die Buchung nicht kippen, dann bleibt
     * der alte Stand stehen.
     *
     * Bis API-Version 2025-03-31 steht der Rabatt als Objekt unter discount,
     * danach nur noch unter discounts - je nach Version als Objekte oder nur
     * als Kennungen. Dann wird das Abo mit expand[]=discounts nachgeladen.
     * Ohne Promo-Code (Gutschein direkt im Dashboard angehaengt) steht der
     * Name des Gutscheins da.
     */
    private void promo(Shop shop, JsonNode abo) {
        try {
            List<JsonNode> rabatte = rabatte(abo);
            if (rabatte.isEmpty() && hatRabattKennungen(abo)) {
                String aboId = text(abo.path("id"));
                // Die Kennung geht in die Adresse: nur, was wie eine Kennung von Stripe aussieht.
                if (aboId == null || !aboId.matches("[A-Za-z0-9_]+")) return;
                rabatte = rabatte(api.get("/v1/subscriptions/" + aboId + "?expand[]=discounts"));
            }
            JsonNode rabatt = rabatte.stream()
                    .filter(r -> kennung(r.path("promotion_code")) != null)
                    .findFirst().orElse(rabatte.isEmpty() ? null : rabatte.get(0));
            // Kein Rabatt (mehr): der zuletzt benutzte Code bleibt stehen. Stripe
            // nimmt einen befristeten Rabatt nach Ablauf vom Abo; im Admin soll
            // trotzdem sichtbar bleiben, mit welchem Code der Laden gekommen ist.
            if (rabatt == null) return;
            String promoId = kennung(rabatt.path("promotion_code"));
            String id;
            String code;
            if (promoId != null) {
                id = promoId;
                code = text(rabatt.path("promotion_code").path("code"));
                if (code == null && promoId.equals(shop.getStripePromoId()) && shop.getStripePromoCode() != null
                        && !promoId.equals(shop.getStripePromoCode())) {
                    code = shop.getStripePromoCode();
                }
                if (code == null) code = promoCodeText(promoId);
            } else {
                JsonNode gutschein = rabatt.path("coupon");
                if (gutschein.isMissingNode() || gutschein.isNull()) gutschein = rabatt.path("source").path("coupon");
                id = kennung(gutschein);
                code = text(gutschein.path("name"));
                if (code == null) code = id;
            }
            if (id == null) return;
            // Spaltenbreiten: zu lang darf die Buchung nicht kippen. Nur zur Anzeige.
            if (id.length() > 64) id = id.substring(0, 64);
            if (code != null && code.length() > 100) code = code.substring(0, 100);
            if (!id.equals(shop.getStripePromoId()) || !java.util.Objects.equals(code, shop.getStripePromoCode())) {
                shop.setStripePromo(id, code);
                log.info("[ZAHLUNG] Rabatt am Abo: laden={} id={} code={}", shop.getId(), id, code);
            }
        } catch (RuntimeException e) {
            log.warn("[ZAHLUNG] Rabatt nicht gelesen, Buchung laeuft weiter: laden={} fehler={}",
                    shop.getId(), e.getMessage());
        }
    }

    /** Rabatte als Objekte, aus discount (alt) und discounts (neu), ohne Doppelte. */
    static List<JsonNode> rabatte(JsonNode abo) {
        List<JsonNode> out = new ArrayList<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        List<JsonNode> kandidaten = new ArrayList<>();
        kandidaten.add(abo.path("discount"));
        abo.path("discounts").forEach(kandidaten::add);
        for (JsonNode r : kandidaten) {
            if (!r.isObject()) continue;
            String id = text(r.path("id"));
            if (id == null || ids.add(id)) out.add(r);
        }
        return out;
    }

    private static boolean hatRabattKennungen(JsonNode abo) {
        for (JsonNode r : abo.path("discounts")) {
            if (r.isTextual() && !r.asText().isBlank()) return true;
        }
        return false;
    }

    /** Text des Promo-Codes, wie der Laden ihn eingetippt hat; die Kennung, wenn Stripe ihn nicht liefert. */
    private String promoCodeText(String promoId) {
        if (!promoId.matches("[A-Za-z0-9_]+")) return null;
        try {
            String code = text(api.get("/v1/promotion_codes/" + promoId).path("code"));
            return code != null ? code : promoId;
        } catch (RuntimeException e) {
            log.warn("[ZAHLUNG] Promo-Code {} nicht geladen: {}", promoId, e.getMessage());
            return promoId;
        }
    }

    /**
     * Frist nach dem Ende eines Abos (Grund ENDE). Auch KontoLoeschung
     * braucht sie: nimmt der Admin eine Loeschung zurueck, ist das Abo
     * gekuendigt, und die Stripe-Meldung dazu kam waehrend der Loeschsperre
     * und hat nichts gesetzt.
     */
    static void endeFristSetzen(Shop shop, Instant jetzt) {
        // Laeuft schon eine Frist, oder regelt der Gratis-Monat die Sperre
        // (Shop.schonfristBis), bleibt es dabei. Sonderpreis 0 Euro: das Abo
        // endet gewollt (ZahlungService.nullEuroBeenden), keine Frist.
        if (shop.getZahlungsFrist() != null || shop.getTestBis() != null || shop.isKostenlos()) return;
        // Bis zum Ende des bezahlten Zeitraums; ohne bezahlten Zeitraum
        // dieselbe Frist wie nach einer fehlgeschlagenen Abbuchung.
        shop.setZahlungGesperrtAb(endeBezahlt(shop, jetzt), Shop.SPERRE_ENDE);
    }

    private void fristSetzen(Shop shop, Instant jetzt, List<Nachricht> out) {
        if (shop.getZahlungsFrist() != null) {
            // Datum bleibt (keine neuen 7 Tage), aber der Grund ist jetzt Ausfall.
            shop.setZahlungGesperrtAb(shop.getZahlungsFrist(), Shop.SPERRE_AUSFALL);
            return;
        }
        shop.setZahlungGesperrtAb(jetzt.plus(Duration.ofDays(FRIST_TAGE)), Shop.SPERRE_AUSFALL);
        out.add(nachricht(Art.FEHLGESCHLAGEN, shop));
        log.warn("[ZAHLUNG] Abbuchung fehlgeschlagen: laden={} gesperrtAb={}",
                shop.getId(), shop.getZahlungsFrist());
    }

    private static Nachricht nachricht(Art art, Shop shop) {
        return new Nachricht(art, shop.getId(), shop.getName(), shop.getEmail(),
                shop.schonfristBis(), shop.getStripePeriodeBis(), shop.getStripeStatus(),
                shop.getSelbstAngemeldetAm() != null, gratisBisAbbuchung(shop));
    }

    /** Stripe rechnet in ganzen Sekunden, testBis ist genauer - deshalb der Vergleich in Sekunden. */
    private static boolean gratisBisAbbuchung(Shop shop) {
        Instant gratis = shop.getTestBis();
        Instant abbuchung = shop.getStripePeriodeBis();
        return gratis != null && abbuchung != null && gratis.getEpochSecond() >= abbuchung.getEpochSecond();
    }

    // ── JSON von Stripe ─────────────────────────────────────────────────
    // Neuere API-Versionen haben Felder verschoben; gelesen wird an beiden Stellen.

    static String zahlweise(JsonNode abo) {
        Preis.Zahlweise z = Preis.Zahlweise.von(text(abo.path("metadata").path("zahlweise")));
        return z == null ? null : z.name();
    }

    static Instant periodeBis(JsonNode abo) {
        JsonNode ende = abo.path("current_period_end");
        if (!ende.isNumber()) ende = abo.path("items").path("data").path(0).path("current_period_end");
        if (!ende.isNumber()) ende = abo.path("trial_end");
        return ende.isNumber() ? Instant.ofEpochSecond(ende.asLong()) : null;
    }

    static boolean kuendigung(JsonNode abo) {
        return abo.path("cancel_at_period_end").asBoolean(false) || abo.path("cancel_at").isNumber();
    }

    /** Abo einer Rechnung: frueher invoice.subscription, heute unter parent. */
    static String aboDerRechnung(JsonNode rechnung) {
        String id = kennung(rechnung.path("subscription"));
        if (id == null) id = kennung(rechnung.path("parent").path("subscription_details").path("subscription"));
        return id;
    }

    /**
     * Letzter Tag, fuer den die Rechnung gilt (Berliner Datum). Das Ende bei
     * Stripe ist der Augenblick, in dem der naechste Zeitraum beginnt - der
     * letzte bezahlte Tag ist also der Tag eine Sekunde davor.
     */
    static LocalDate zeitraumEnde(JsonNode rechnung, JsonNode abo) {
        long max = 0;
        for (JsonNode zeile : rechnung.path("lines").path("data")) {
            JsonNode ende = zeile.path("period").path("end");
            if (ende.isNumber()) max = Math.max(max, ende.asLong());
        }
        Instant bis = max > 0 ? Instant.ofEpochSecond(max) : periodeBis(abo);
        return bis == null ? null : bis.minusSeconds(1).atZone(AboService.BERLIN).toLocalDate();
    }

    /** Stripe liefert Verweise als Text oder als ganzes Objekt mit id. */
    static String kennung(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) return null;
        if (n.isTextual()) return n.asText().isBlank() ? null : n.asText();
        return text(n.path("id"));
    }

    static String text(JsonNode n) {
        return n == null || !n.isTextual() || n.asText().isBlank() ? null : n.asText();
    }
}
