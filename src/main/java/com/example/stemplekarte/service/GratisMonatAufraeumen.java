package com.example.stemplekarte.service;

import com.example.stemplekarte.repository.GratisMonatRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

/**
 * Loescht Gratis-Monat-Merker (gratis_monate), deren letztes Ereignis
 * laenger als die Aufbewahrungsfrist zurueckliegt (Inhaber 05.12.2026:
 * 2 Jahre). Danach bekaeme dieselbe E-Mail wieder einen Gratis-Monat - so
 * gewollt, laenger soll der Pruefwert nicht liegen (Datenschutz).
 *
 * <p>Einmal am Tag nachts, Berliner Zeit (wie RueckholService). Keine
 * Sperre gegen mehrere Instanzen: das Loeschen ist idempotent, ein zweiter
 * Lauf findet nichts mehr.
 */
@Service
public class GratisMonatAufraeumen {

    private static final Logger log = LoggerFactory.getLogger(GratisMonatAufraeumen.class);

    private final GratisMonatRepository gratisMonate;
    private final int tage;

    public GratisMonatAufraeumen(GratisMonatRepository gratisMonate,
                                 @Value("${stempelkarte.gratis-monat-aufbewahrung-tage:730}") int tage) {
        this.gratisMonate = gratisMonate;
        // 0 oder weniger waere "alles sofort loeschen" - dann gaebe es den Merker nicht.
        this.tage = tage > 0 ? tage : 730;
    }

    @Scheduled(cron = "0 30 3 * * *", zone = "Europe/Berlin")
    public void lauf() {
        try {
            lauf(Instant.now());
        } catch (Exception e) {
            log.warn("[GRATIS] Aufraeumen abgebrochen: {}", e.getMessage());
        }
    }

    /** Gibt die Zahl der geloeschten Merker zurueck. Die Transaktion haelt das Repository. */
    public int lauf(Instant jetzt) {
        int weg = gratisMonate.loescheAelterAls(jetzt.minus(Duration.ofDays(tage)));
        if (weg > 0) log.info("[GRATIS] {} Gratis-Monat-Merker nach {} Tagen geloescht", weg, tage);
        return weg;
    }

    int tage() { return tage; }
}
