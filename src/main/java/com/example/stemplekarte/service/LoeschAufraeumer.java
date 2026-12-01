package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

/**
 * Konto loeschen, Teil 2: jede Nacht die Laeden endgueltig loeschen, deren
 * Antrag Shop.LOESCH_FRIST_TAGE her ist. Nachts, weil dann niemand scannt.
 * Jeder Laden einzeln: ein Fehler (Fremdschluessel, den LadenLoeschung noch
 * nicht kennt) bleibt im Log und haelt die anderen nicht auf.
 */
@Service
public class LoeschAufraeumer {

    private static final Logger log = LoggerFactory.getLogger(LoeschAufraeumer.class);

    private final ShopRepository shops;
    private final LadenLoeschung loeschung;

    public LoeschAufraeumer(ShopRepository shops, LadenLoeschung loeschung) {
        this.shops = shops;
        this.loeschung = loeschung;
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
                loeschung.loeschen(id);
                geloescht++;
            } catch (Exception e) {
                log.error("Laden {} nicht geloescht: {}", id, e.toString(), e);
            }
        }
        if (geloescht > 0) log.info("Loesch-Aufraeumer: {} Laden/Laeden endgueltig geloescht", geloescht);
        return geloescht;
    }
}
