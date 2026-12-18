package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.NoSuchElementException;

/**
 * Konto loeschen (Inhaber, App und Website): sofort sperren, Abo sofort
 * kuendigen, Laden und Betreiber anschreiben. Endgueltig loescht
 * LoeschAufraeumer nach Shop.LOESCH_FRIST_TAGE. Zuruecknehmen kann nur der
 * Admin.
 */
@Service
public class KontoLoeschung {

    private static final Logger log = LoggerFactory.getLogger(KontoLoeschung.class);
    private static final DateTimeFormatter DATUM =
            DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(ZoneId.of("Europe/Berlin"));

    private final ShopRepository shops;
    private final ZahlungService zahlung;
    private final EmailService mail;
    private final TransactionTemplate tx;
    private final String betreiberMail;

    public KontoLoeschung(ShopRepository shops, ZahlungService zahlung, EmailService mail,
                          TransactionTemplate tx,
                          @Value("${stempelkarte.stripe.betreiber-mail:}") String betreiberMail) {
        this.shops = shops;
        this.zahlung = zahlung;
        this.mail = mail;
        this.tx = tx;
        this.betreiberMail = betreiberMail == null ? "" : betreiberMail.strip();
    }

    // Optional nur fuer Tests, die den Dienst von Hand bauen.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private GuthabenService guthaben;

    private record Antrag(Shop shop, boolean neu, String laufendesAbo) {}

    /** Rueckgabe: Tag der endgueltigen Loeschung. Ein zweiter Aufruf aendert nichts. */
    public Instant beantragen(String shopId, Instant jetzt) {
        // Sperre und gemerkter Stand in einer Transaktion mit Zeilensperre,
        // wie in ZahlungBuchung: eine Stripe-Meldung zur selben Zeit schreibt
        // sonst ueber die Loeschsperre oder den gemerkten Stand. Stripe und
        // Mails danach - keine Zeilensperre ueber einen Netzaufruf halten.
        Antrag antrag = tx.execute(status -> {
            Shop s = shops.ladeMitSperre(shopId)
                    .orElseThrow(() -> new NoSuchElementException("Laden nicht gefunden"));
            // Doppelklick, zweites Geraet: nicht noch einmal Mails und Stripe.
            if (s.getLoeschungBeantragtAm() != null) return new Antrag(s, false, null);
            String abo = s.hatLaufendesAbo() ? s.getStripeSubscriptionId() : null;
            // Auf Millisekunden kuerzen: die Datenbank speichert hoechstens
            // Mikrosekunden, Instant.now() hat unter Windows 100 ns. Sonst nennt
            // der zweite Aufruf (aus der Datenbank) ein anderes loeschungAm als der erste.
            s.loeschungBeantragen(jetzt.truncatedTo(ChronoUnit.MILLIS));
            return new Antrag(shops.save(s), true, abo);
        });
        Shop shop = antrag.shop();
        if (!antrag.neu()) return shop.loeschungAm();

        String abo = antrag.laufendesAbo();
        boolean gekuendigt = abo == null || zahlung.aboSofortKuendigen(shop);
        if (abo != null && gekuendigt) aboAlsBeendetMerken(shopId, abo);
        String datum = DATUM.format(shop.loeschungAm());

        EmailService.AboBeiLoeschung aboStand = abo == null ? EmailService.AboBeiLoeschung.KEINS
                : gekuendigt ? EmailService.AboBeiLoeschung.GEKUENDIGT
                : EmailService.AboBeiLoeschung.FEHLGESCHLAGEN;
        // Haben Kunden noch Guthaben, waere ein festes Datum falsch:
        // LoeschAufraeumer laesst den Laden dann stehen.
        long offen = guthaben != null ? guthaben.offenCents(shopId) : 0;
        if (offen > 0) {
            mail.sendLoeschungMail(shop.getEmail(), LadenNameMail.fuer(shop), datum, aboStand, offen);
        } else {
            mail.sendLoeschungMail(shop.getEmail(), LadenNameMail.fuer(shop), datum, aboStand);
        }
        mail.sendBetreiberHinweis(betreiberMail, "Laden löscht sein Konto: " + LadenNameMail.fuer(shop),
                "Laden " + LadenNameMail.fuer(shop) + " (" + shop.getId() + ", " + shop.getEmail() + ") hat "
                        + "\"Konto löschen\" bestätigt. "
                        + (offen > 0 ? "Endgültig gelöscht wird frühestens am " + datum + " und erst, wenn kein Guthaben "
                        + "mehr offen ist. Offen sind noch " + Geld.text(offen) + ". Abbuchen am Scanner geht weiter. "
                        : "Endgültig gelöscht wird am " + datum + ". ")
                        + (gekuendigt ? "Abo ist gekündigt."
                        : "ACHTUNG: Abo " + abo + " konnte nicht gekündigt werden. Bitte in Stripe von Hand kündigen."));
        log.info("Laden {} hat Konto loeschen beantragt, endgueltig am {}, offenes Guthaben {} Cent",
                shop.getId(), datum, offen);
        return shop.loeschungAm();
    }

    /**
     * Gleich merken, nicht erst auf die Meldung von Stripe warten: das
     * Profil zeigt sonst bis dahin "Zahlung laeuft". Frisch geladen mit
     * Zeilensperre, damit kein veralteter Stand gespeichert wird; hat Stripe
     * inzwischen selbst etwas gemeldet (anderes Abo, schon beendet), bleibt es.
     */
    private void aboAlsBeendetMerken(String shopId, String abo) {
        tx.executeWithoutResult(status -> shops.ladeMitSperre(shopId).ifPresent(s -> {
            if (!abo.equals(s.getStripeSubscriptionId()) || !s.hatLaufendesAbo()) return;
            s.setStripeAbo(abo, "canceled", null, null, false);
            shops.save(s);
        }));
    }

    /**
     * Admin: Loeschung zuruecknehmen. Die Sperre wegen Zahlung kommt so
     * zurueck, wie sie ohne den Antrag waere. Das Abo bleibt gekuendigt, der
     * Laden muss die Zahlung neu einrichten - dafuer bekommt er dieselbe
     * Frist wie nach jedem Abo-Ende.
     */
    @Transactional
    public void zuruecknehmen(String shopId) {
        // Auf Millisekunden kuerzen wie beim Antrag: Instant.now() hat unter
        // Windows 100 ns, die Datenbank speichert Mikrosekunden und RUNDET.
        // Gespeichert war die Frist dadurch bis zu 0,5 us spaeter als hier
        // gerechnet und geloggt (LoeschungZuruecknehmenTest war deshalb wackelig).
        zuruecknehmen(shopId, Instant.now().truncatedTo(ChronoUnit.MILLIS));
    }

    @Transactional
    void zuruecknehmen(String shopId, Instant jetzt) {
        // Mit Zeilensperre wie ZahlungBuchung: eine Stripe-Meldung zur selben
        // Zeit soll nicht den alten Stand zurueckschreiben.
        Shop shop = shops.ladeMitSperre(shopId)
                .orElseThrow(() -> new NoSuchElementException("Laden nicht gefunden"));
        if (shop.getLoeschungBeantragtAm() == null) return;
        boolean aboLief = shop.aboLiefBeimLoeschAntrag();
        shop.loeschungZuruecknehmen();
        // Hat erst der Antrag das Abo beendet und kam die Meldung von Stripe
        // nicht an, fehlt die Frist nach Abo-Ende. Lief beim Antrag keins
        // (Ueberweisung, laengst beendet), bekommt der Laden auch jetzt keine.
        if (aboLief && !shop.hatLaufendesAbo()) {
            ZahlungBuchung.endeFristSetzen(shop, jetzt);
        }
        shops.save(shop);
        log.info("Admin: Loeschung von Laden {} zurueckgenommen, gesperrtAb={} grund={}",
                shopId, shop.getZahlungGesperrtAb(), shop.getZahlungSperrGrund());
    }
}
