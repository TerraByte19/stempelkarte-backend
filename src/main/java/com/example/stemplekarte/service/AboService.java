package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopPayment;
import com.example.stemplekarte.repository.ShopPaymentRepository;
import com.example.stemplekarte.repository.ShopRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

/**
 * Abo eines Ladens: "bezahlt bis" (Shop.paidUntil) nach einem Zahlungseingang
 * verlaengern.
 *
 * <p>Regeln:
 * <ul>
 *   <li>Gezahlt wird fuer ganze Kalendermonate: das neue Datum ist immer ein
 *       Monatsletzter. Noch bezahlt = der naechste Monat kommt dazu (frueh
 *       zahlen kostet nichts). Schon abgelaufen = der laufende Monat.</li>
 *   <li>Jede Zahlung hat eine Referenz. Dieselbe Referenz ein zweites Mal
 *       aendert nichts und gibt den vorhandenen Stand zurueck.</li>
 *   <li>Wer bezahlt hat, ist nicht mehr in der Testphase: testBis wird geleert,
 *       genau wie "Als bezahlt markieren" im Admin-Panel. Sonst wuerde ein
 *       zahlender Laden am Ende der Testphase gesperrt.</li>
 *   <li>Ein ueberschrittenes Datum sperrt nichts. Es ist nur eine Markierung.</li>
 * </ul>
 */
@Service
public class AboService {

    private static final Logger log = LoggerFactory.getLogger(AboService.class);

    public static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    public static final int MONATE_MIN = 1;
    public static final int MONATE_MAX = 12;
    public static final BigDecimal BETRAG_MAX = new BigDecimal("100000");

    public static final String STATUS_OHNE = "OHNE";
    public static final String STATUS_BEZAHLT = "BEZAHLT";
    public static final String STATUS_UEBERFAELLIG = "UEBERFAELLIG";

    private final ShopRepository shops;
    private final ShopPaymentRepository payments;

    public AboService(ShopRepository shops, ShopPaymentRepository payments) {
        this.shops = shops;
        this.payments = payments;
    }

    /**
     * @param vorher          Datum vor dieser Zahlung (null = der Laden hatte keins)
     * @param nachher         Datum, das jetzt am Laden steht
     * @param bereitsGebucht  true = die Referenz war schon gebucht, nichts geaendert
     * @param testphaseBeendet true = diese Zahlung hat eine laufende Testphase beendet
     */
    public record Ergebnis(Shop shop, LocalDate vorher, LocalDate nachher,
                           boolean bereitsGebucht, boolean testphaseBeendet) {}

    @Transactional
    public Ergebnis verlaengern(String shopId, Integer months, String reference,
                                BigDecimal amount, String quelle) {
        return verlaengern(shopId, months, reference, amount, quelle, LocalDate.now(BERLIN));
    }

    /** Mit festem "heute" - fuer Tests. */
    @Transactional
    public Ergebnis verlaengern(String shopId, Integer months, String reference,
                                BigDecimal amount, String quelle, LocalDate heute) {
        int monate = pruefeMonate(months);
        String ref = pruefeReferenz(reference);
        BigDecimal betrag = pruefeBetrag(amount);

        // Sperre zuerst: zwei Aufrufe mit derselben Referenz laufen so
        // nacheinander, der zweite findet die Zahlung des ersten.
        Shop shop = shops.ladeMitSperre(shopId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Laden nicht gefunden"));

        Optional<ShopPayment> schonDa = payments.findByReference(ref);
        if (schonDa.isPresent()) {
            ShopPayment p = schonDa.get();
            if (!p.getShopId().equals(shop.getId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Diese Zahlungsreferenz ist schon bei einem anderen Laden gebucht");
            }
            log.info("[ABO] Referenz schon gebucht, nichts geaendert: laden={} referenz={}", shop.getId(), ref);
            return new Ergebnis(shop, p.getPaidUntilVorher(), shop.getPaidUntil(), true, false);
        }

        LocalDate vorher = shop.getPaidUntil();
        LocalDate nachher = neuesDatum(vorher, heute, monate);

        try {
            payments.saveAndFlush(ShopPayment.create(shop.getId(), ref, betrag, monate, vorher, nachher, quelle));
        } catch (DataIntegrityViolationException e) {
            // Dieselbe Referenz kam gleichzeitig fuer einen anderen Laden herein.
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Diese Zahlungsreferenz ist schon gebucht");
        }

        boolean testphaseBeendet = shop.getTestBis() != null;
        if (testphaseBeendet) shop.setTestBis(null);
        // Von Hand bezahlt: eine Frist nach fehlgeschlagener Abbuchung ist damit erledigt.
        if (shop.getZahlungGesperrtAb() != null) shop.setZahlungGesperrtAb(null);
        shop.setPaidUntil(nachher);
        shops.save(shop);

        log.info("[ABO] verlaengert: laden={} monate={} referenz={} betrag={} vorher={} nachher={} quelle={} testphaseBeendet={}",
                shop.getId(), monate, ref, betrag, vorher, nachher, quelle, testphaseBeendet);
        return new Ergebnis(shop, vorher, nachher, false, testphaseBeendet);
    }

    /**
     * Gezahlt wird immer fuer ganze Kalendermonate, "bezahlt bis" ist der
     * Monatsletzte. Ist der Laden noch bezahlt, zaehlt der Monat nach dem
     * bisherigen Datum; sonst der laufende Monat.
     */
    static LocalDate neuesDatum(LocalDate vorher, LocalDate heute, int monate) {
        boolean nochBezahlt = vorher != null && !vorher.isBefore(heute);
        LocalDate ersterTag = nochBezahlt ? vorher.plusDays(1) : heute;
        return java.time.YearMonth.from(ersterTag).plusMonths(monate - 1L).atEndOfMonth();
    }

    // ── Stand fuer Listen ───────────────────────────────────────────────

    public static LocalDate heute() {
        return LocalDate.now(BERLIN);
    }

    /** OHNE = kein Datum erfasst, BEZAHLT = Datum heute oder spaeter, sonst UEBERFAELLIG. */
    public static String status(Shop shop, LocalDate heute) {
        LocalDate bis = shop.getPaidUntil();
        if (bis == null) return STATUS_OHNE;
        return bis.isBefore(heute) ? STATUS_UEBERFAELLIG : STATUS_BEZAHLT;
    }

    /** Tage seit dem bezahlten Datum. Null = kein Datum, 0 = nicht ueberfaellig. */
    public static Long ueberfaelligTage(Shop shop, LocalDate heute) {
        LocalDate bis = shop.getPaidUntil();
        if (bis == null) return null;
        return Math.max(0, ChronoUnit.DAYS.between(bis, heute));
    }

    // ── Eingaben ────────────────────────────────────────────────────────

    private static int pruefeMonate(Integer months) {
        if (months == null || months < MONATE_MIN || months > MONATE_MAX) {
            throw new IllegalArgumentException("months muss zwischen " + MONATE_MIN + " und " + MONATE_MAX + " liegen");
        }
        return months;
    }

    private static String pruefeReferenz(String reference) {
        String ref = reference == null ? "" : reference.strip();
        if (ref.isEmpty()) {
            throw new IllegalArgumentException("paymentReference fehlt");
        }
        if (ref.length() > ShopPayment.REFERENZ_MAX) {
            throw new IllegalArgumentException("paymentReference darf höchstens "
                    + ShopPayment.REFERENZ_MAX + " Zeichen haben");
        }
        // Keine Steuerzeichen: die Referenz landet im Log.
        if (ref.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("paymentReference enthält ungültige Zeichen");
        }
        return ref;
    }

    /** Betrag ist freiwillig (Knopf im Admin-Panel schickt keinen). */
    private static BigDecimal pruefeBetrag(BigDecimal amount) {
        if (amount == null) return null;
        if (amount.signum() < 0) {
            throw new IllegalArgumentException("amount darf nicht negativ sein");
        }
        if (amount.compareTo(BETRAG_MAX) > 0 || amount.stripTrailingZeros().scale() > 2) {
            throw new IllegalArgumentException("amount ist kein gültiger Euro-Betrag");
        }
        return amount.setScale(2, java.math.RoundingMode.UNNECESSARY);
    }
}
