package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

/**
 * Konto loeschen, Teil 2: jede Nacht die Laeden endgueltig loeschen, deren
 * Antrag Shop.LOESCH_FRIST_TAGE her ist. Nachts, weil dann niemand scannt.
 * Jeder Laden einzeln: ein Fehler (Fremdschluessel, den LadenLoeschung noch
 * nicht kennt) bleibt im Log und haelt die anderen nicht auf.
 *
 * Laeuft das Stripe-Abo noch (die Kuendigung beim Antrag schlug fehl), wird
 * vorher noch einmal gekuendigt. Klappt das wieder nicht, bleibt der Laden
 * bis zur naechsten Nacht: ohne Laden kaeme jede weitere Abbuchung bei
 * niemandem mehr an, die Stripe-Meldungen faenden keinen Laden und
 * verschwaenden still.
 */
@Service
public class LoeschAufraeumer {

    private static final Logger log = LoggerFactory.getLogger(LoeschAufraeumer.class);

    private final ShopRepository shops;
    private final LadenLoeschung loeschung;
    private final ZahlungService zahlung;
    private final EmailService mail;
    private final String betreiberMail;

    public LoeschAufraeumer(ShopRepository shops, LadenLoeschung loeschung, ZahlungService zahlung,
                            EmailService mail,
                            @Value("${stempelkarte.stripe.betreiber-mail:}") String betreiberMail) {
        this.shops = shops;
        this.loeschung = loeschung;
        this.zahlung = zahlung;
        this.mail = mail;
        this.betreiberMail = betreiberMail == null ? "" : betreiberMail.strip();
    }

    @Scheduled(cron = "0 30 3 * * *", zone = "Europe/Berlin")
    public void lauf() {
        try {
            lauf(Instant.now());
        } catch (Exception e) {
            log.error("Loesch-Aufraeumer fehlgeschlagen: {}", e.toString(), e);
        }
    }

    /** Fuer Tests mit fester Zeit. Rueckgabe: Zahl der geloeschten Laeden. */
    int lauf(Instant jetzt) {
        Instant grenze = jetzt.minus(Duration.ofDays(Shop.LOESCH_FRIST_TAGE));
        int geloescht = 0;
        for (Shop shop : shops.findByLoeschungBeantragtAmBefore(grenze)) {
            String id = shop.getId();
            try {
                if (!aboIstBeendet(shop)) continue;
                // Erneut pruefen in der Loesch-Transaktion: ein Zuruecknehmen
                // waehrend des Laufs soll den Laden retten.
                LadenLoeschung.Ergebnis e = loeschung.loeschenWennFaellig(id, grenze);
                if (e != null) {
                    geloescht++;
                    // Bilder erst nach dem Commit (rollt der zurueck, bleiben sie).
                    loeschung.bilderLoeschen(e);
                }
            } catch (Exception e) {
                log.error("Laden {} nicht geloescht: {}", id, e.toString(), e);
            }
        }
        if (geloescht > 0) log.info("Loesch-Aufraeumer: {} Laden/Laeden endgueltig geloescht", geloescht);
        return geloescht;
    }

    /**
     * true = kein Abo laeuft mehr, loeschen darf sein. Dieselbe Kuendigung wie
     * KontoLoeschung. Eine Ausnahme zaehlt wie ein Nein: dann erst recht
     * nicht loeschen, sondern dem Betreiber schreiben.
     */
    private boolean aboIstBeendet(Shop shop) {
        if (!shop.hatLaufendesAbo()) return true;
        String abo = shop.getStripeSubscriptionId();
        boolean gekuendigt;
        try {
            gekuendigt = zahlung.aboSofortKuendigen(shop);
        } catch (Exception e) {
            log.error("Abo {} von Laden {} nicht gekuendigt: {}", abo, shop.getId(), e.toString(), e);
            gekuendigt = false;
        }
        if (gekuendigt) {
            log.info("Abo {} von Laden {} vor dem Loeschen nachtraeglich gekuendigt", abo, shop.getId());
            return true;
        }
        log.error("Laden {} NICHT geloescht: Abo {} laeuft noch und liess sich wieder nicht kuendigen. "
                + "Naechster Versuch in der naechsten Nacht.", shop.getId(), abo);
        mail.sendBetreiberHinweis(betreiberMail, "Löschung verschoben, Abo läuft noch: " + shop.getName(),
                "Laden " + shop.getName() + " (" + shop.getId() + ", " + shop.getEmail() + ") sollte heute "
                        + "endgültig gelöscht werden. ACHTUNG: Abo " + abo + " läuft bei Stripe noch und "
                        + "konnte wieder nicht gekündigt werden. Bitte in Stripe von Hand kündigen. "
                        + "Der Laden bleibt bis dahin stehen, die nächtliche Aufgabe versucht es jede Nacht neu.");
        return false;
    }
}
