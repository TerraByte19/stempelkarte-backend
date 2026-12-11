package com.example.stemplekarte.service;

import com.example.stemplekarte.repository.GeoVorfallRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Loescht die alten Eintraege ueber abgelehnte Scans (geo_vorfall). Neue
 * entstehen seit 10.12.2026 nicht mehr (GeoPruefung), der Inhaber will auch
 * die vorhandenen nicht behalten.
 *
 * <p>Schalter GEO_VORFAELLE_LOESCHUNG_AKTIV (Standard aus). Aus = nur die
 * Anzahl im Log. An = ALLE Eintraege weg, ohne Altersgrenze und ohne
 * Obergrenze wie bei AnfragenLoeschService: hier ist "alles auf einmal" der
 * Zweck, und nichts anderes haengt an der Tabelle. Danach findet der Lauf
 * nichts mehr und bleibt still.
 */
@Service
public class GeoVorfallLoeschService {

    private static final Logger log = LoggerFactory.getLogger(GeoVorfallLoeschService.class);

    private final GeoVorfallRepository vorfaelle;
    private final boolean aktiv;

    public GeoVorfallLoeschService(GeoVorfallRepository vorfaelle,
                                   @Value("${stempelkarte.geo-vorfaelle-loeschung.aktiv:false}") boolean aktiv) {
        this.vorfaelle = vorfaelle;
        this.aktiv = aktiv;
        log.info("[GEO] Alte abgelehnte Scans loeschen: {}", aktiv ? "AKTIV" : "Trockenlauf");
    }

    /** Taeglich 3:55 Uhr Berlin, nach AnfragenLoeschService. */
    @Scheduled(cron = "0 55 3 * * *", zone = "Europe/Berlin")
    public void lauf() {
        try {
            loeschen();
        } catch (Exception e) {
            log.error("[GEO] Loeschen der alten Eintraege abgebrochen: {}", e.toString(), e);
        }
    }

    /** Rueckgabe: Zahl der geloeschten Eintraege. */
    int loeschen() {
        long da = vorfaelle.count();
        if (da == 0) return 0;
        if (!aktiv) {
            log.info("[GEO] Trockenlauf: wuerde {} alte Eintraege ueber abgelehnte Scans loeschen", da);
            return 0;
        }
        int weg = vorfaelle.loescheAlle();
        log.info("[GEO] {} alte Eintraege ueber abgelehnte Scans geloescht", weg);
        return weg;
    }
}
