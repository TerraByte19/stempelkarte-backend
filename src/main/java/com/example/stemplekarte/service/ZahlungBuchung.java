package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopPayment;
import com.example.stemplekarte.model.StripeEreignis;
import com.example.stemplekarte.repository.ShopPaymentRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StripeEreignisRepository;
import com.fasterxml.jackson.databind.JsonNode;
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

    /** Was nach der Transaktion per Mail rausgeht (ZahlungService). */
    public record Nachricht(Art art, String shopId, String name, String email,
                            Instant gesperrtAb, Instant naechsteAbbuchung, String stripeStatus) {}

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
        if (aktuellesAbo && LAEUFT.contains(shop.getStripeStatus()) && shop.getZahlungGesperrtAb() != null) {
            if (shop.sperreWegenAusfall() && cent <= 0) {
                // Gratis-Rechnung (Testzeitraum des neuen Abos): kein Geld, kein Ende des Ausfalls.
                log.info("[ZAHLUNG] Rechnung ueber 0 Euro, Frist wegen Ausfall bleibt: laden={} gesperrtAb={}",
                        shop.getId(), shop.getZahlungGesperrtAb());
            } else {
                log.info("[ZAHLUNG] Frist geloescht nach Zahlung: laden={} grund={} warAb={}",
                        shop.getId(), shop.getZahlungSperrGrund(), shop.getZahlungGesperrtAb());
                shop.setZahlungGesperrtAb(null);
            }
        } else if (aktuellesAbo && ENDE.contains(shop.getStripeStatus()) && shop.getZahlungGesperrtAb() != null
                && cent > 0 && neuGebucht) {
            // Abo schon beendet (etwa: Stripe kuendigt nach fehlgeschlagenen
            // Versuchen), die offene Rechnung wird danach doch bezahlt. Der
            // Ausfall ist erledigt; gesperrt wird wie bei jedem beendeten Abo
            // am Ende des bezahlten Zeitraums - und der kann gerade laenger
            // geworden sein. Nur bei frisch gebuchtem Geld: dieselbe Rechnung,
            // nochmals gemeldet, hebt etwa eine danach zurueckgeholte
            // Lastschrift nicht wieder auf.
            Instant alt = shop.getZahlungGesperrtAb();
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
        Instant ab = shop.getZahlungGesperrtAb() != null && shop.getZahlungGesperrtAb().isBefore(sieben)
                ? shop.getZahlungGesperrtAb() : sieben;
        shop.setZahlungGesperrtAb(ab, Shop.SPERRE_AUSFALL);
        shops.save(shop);
        log.warn("[ZAHLUNG] Lastschrift zurueckgeholt: laden={} gesperrtAb={}",
                shop.getId(), shop.getZahlungGesperrtAb());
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
                            shop.getId(), shop.getZahlungGesperrtAb());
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
                if (letzte != null && "paid".equals(text(letzte.path("status")))
                        && letzte.path("amount_paid").asLong(0) > 0) {
                    log.info("[ZAHLUNG] Frist geloescht, Abo wieder active und letzte Rechnung bezahlt: "
                            + "laden={} warAb={}", shop.getId(), shop.getZahlungGesperrtAb());
                    shop.setZahlungGesperrtAb(null);
                }
            }
        } else if (OFFEN.contains(status)) {
            fristSetzen(shop, jetzt, out);
        } else if (ENDE.contains(status)) {
            // Laeuft der Gratis-Monat noch, regelt er die Sperre (Shop.schonfristBis).
            if (shop.getZahlungGesperrtAb() == null && shop.getTestBis() == null) {
                // Bis zum Ende des bezahlten Zeitraums; ohne bezahlten Zeitraum
                // dieselbe Frist wie nach einer fehlgeschlagenen Abbuchung.
                shop.setZahlungGesperrtAb(endeBezahlt(shop, jetzt), Shop.SPERRE_ENDE);
            }
            if (!status.equals(statusAlt)) {
                out.add(nachricht(Art.BEENDET, shop));
                log.info("[ZAHLUNG] Abo beendet: laden={} gesperrtAb={}", shop.getId(), shop.getZahlungGesperrtAb());
            }
        }
        return true;
    }

    private void fristSetzen(Shop shop, Instant jetzt, List<Nachricht> out) {
        if (shop.getZahlungGesperrtAb() != null) {
            // Datum bleibt (keine neuen 7 Tage), aber der Grund ist jetzt Ausfall.
            shop.setZahlungGesperrtAb(shop.getZahlungGesperrtAb(), Shop.SPERRE_AUSFALL);
            return;
        }
        shop.setZahlungGesperrtAb(jetzt.plus(Duration.ofDays(FRIST_TAGE)), Shop.SPERRE_AUSFALL);
        out.add(nachricht(Art.FEHLGESCHLAGEN, shop));
        log.warn("[ZAHLUNG] Abbuchung fehlgeschlagen: laden={} gesperrtAb={}",
                shop.getId(), shop.getZahlungGesperrtAb());
    }

    private static Nachricht nachricht(Art art, Shop shop) {
        return new Nachricht(art, shop.getId(), shop.getName(), shop.getEmail(),
                shop.schonfristBis(), shop.getStripePeriodeBis(), shop.getStripeStatus());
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
