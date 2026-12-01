package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
    private final String betreiberMail;

    public KontoLoeschung(ShopRepository shops, ZahlungService zahlung, EmailService mail,
                          @Value("${stempelkarte.stripe.betreiber-mail:}") String betreiberMail) {
        this.shops = shops;
        this.zahlung = zahlung;
        this.mail = mail;
        this.betreiberMail = betreiberMail == null ? "" : betreiberMail.strip();
    }

    /** Rueckgabe: Tag der endgueltigen Loeschung. Ein zweiter Aufruf aendert nichts. */
    public Instant beantragen(String shopId, Instant jetzt) {
        Shop shop = shops.findById(shopId)
                .orElseThrow(() -> new NoSuchElementException("Laden nicht gefunden"));
        // Doppelklick, zweites Geraet: nicht noch einmal Mails und Stripe.
        if (shop.getLoeschungBeantragtAm() != null) return shop.loeschungAm();

        // Auf Millisekunden kuerzen: die Datenbank speichert hoechstens
        // Mikrosekunden, Instant.now() hat unter Windows 100 ns. Sonst nennt
        // der zweite Aufruf (aus der Datenbank) ein anderes loeschungAm als der erste.
        shop.loeschungBeantragen(jetzt.truncatedTo(ChronoUnit.MILLIS));
        shop = shops.save(shop);

        String abo = shop.getStripeSubscriptionId();
        boolean gekuendigt = zahlung.aboSofortKuendigen(shop);
        String datum = DATUM.format(shop.loeschungAm());

        mail.sendLoeschungMail(shop.getEmail(), shop.getName(), datum);
        mail.sendBetreiberHinweis(betreiberMail, "Laden löscht sein Konto: " + shop.getName(),
                "Laden " + shop.getName() + " (" + shop.getId() + ", " + shop.getEmail() + ") hat "
                        + "\"Konto löschen\" bestätigt. Endgültig gelöscht wird am " + datum + ". "
                        + (gekuendigt ? "Abo ist gekündigt."
                        : "ACHTUNG: Abo " + abo + " konnte nicht gekündigt werden. Bitte in Stripe von Hand kündigen."));
        log.info("Laden {} hat Konto loeschen beantragt, endgueltig am {}", shop.getId(), datum);
        return shop.loeschungAm();
    }

    /**
     * Admin: Loeschung zuruecknehmen. Die Sperre von vor dem Antrag kommt
     * zurueck. Das Abo bleibt gekuendigt, der Laden muss die Zahlung neu
     * einrichten - dafuer bekommt er dieselbe Frist wie nach jedem Abo-Ende.
     */
    @Transactional
    public void zuruecknehmen(String shopId) {
        zuruecknehmen(shopId, Instant.now());
    }

    @Transactional
    void zuruecknehmen(String shopId, Instant jetzt) {
        // Mit Zeilensperre wie ZahlungBuchung: eine Stripe-Meldung zur selben
        // Zeit soll nicht den alten Stand zurueckschreiben.
        Shop shop = shops.ladeMitSperre(shopId)
                .orElseThrow(() -> new NoSuchElementException("Laden nicht gefunden"));
        if (shop.getLoeschungBeantragtAm() == null) return;
        shop.loeschungZuruecknehmen();
        // Die Kuendigung beim Antrag beendet das Abo; die Meldung von Stripe
        // dazu kam waehrend der Loeschsperre und hat keine Frist gesetzt.
        // Nur bei Laeden mit Stripe-Abo: wer von Hand zahlt (AboService,
        // paidUntil) hatte vorher keine Frist und bekommt auch jetzt keine.
        if (shop.getStripeSubscriptionId() != null && !shop.hatLaufendesAbo()) {
            ZahlungBuchung.endeFristSetzen(shop, jetzt);
        }
        shops.save(shop);
        log.info("Admin: Loeschung von Laden {} zurueckgenommen, gesperrtAb={} grund={}",
                shopId, shop.getZahlungGesperrtAb(), shop.getZahlungSperrGrund());
    }
}
