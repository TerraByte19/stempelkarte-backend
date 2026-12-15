package com.example.stemplekarte.service;

import com.example.stemplekarte.repository.ScannerMessungRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * Loescht Runden der stillen Scanner-Messung (scanner_messungen), die aelter
 * als sechs Monate sind (Entscheidung des Betreibers vom 15.12.2026). Die
 * Auswertung im Admin schaut ohnehin nur auf die letzten 60 Tage.
 *
 * <p>Die sechs Monate stehen fest im Code. Schalter
 * SCANNER_MESSUNG_LOESCHUNG_AKTIV (Standard aus = nur die Anzahl im Log),
 * Notbremse SCANNER_MESSUNG_LOESCHUNG_MAX_PRO_LAUF. Muster: AdminProtokollLoeschService.
 */
@Service
public class ScannerMessungLoeschService {

    private static final Logger log = LoggerFactory.getLogger(ScannerMessungLoeschService.class);

    static final int FRIST_MONATE = 6;

    private final ScannerMessungRepository messungen;
    private final BetreiberHinweisService hinweise;
    private final boolean aktiv;
    private final int maxProLauf;

    public ScannerMessungLoeschService(ScannerMessungRepository messungen, BetreiberHinweisService hinweise,
            @Value("${stempelkarte.scanner-messung-loeschung.aktiv:false}") boolean aktiv,
            @Value("${stempelkarte.scanner-messung-loeschung.max-pro-lauf:20000}") int maxProLauf) {
        this.messungen = messungen;
        this.hinweise = hinweise;
        this.aktiv = aktiv;
        this.maxProLauf = Math.max(maxProLauf, 0);
        log.info("[SCANMESSUNG] Loeschung nach {} Monaten: {} (hoechstens {} je Lauf)",
                FRIST_MONATE, aktiv ? "AKTIV" : "Trockenlauf", this.maxProLauf);
    }

    /** Taeglich 4:10 Uhr Berlin, nach den anderen naechtlichen Aufgaben (zuletzt 4:05). */
    @Scheduled(cron = "0 10 4 * * *", zone = "Europe/Berlin")
    public void lauf() {
        try {
            lauf(Instant.now());
        } catch (Exception e) {
            log.error("[SCANMESSUNG] Lauf abgebrochen: {}", e.toString(), e);
        }
    }

    /** Fuer Tests mit fester Zeit. Rueckgabe: Zahl der geloeschten Messungen. */
    int lauf(Instant jetzt) {
        // Ganze Berliner Tage wie bei den Anfragen, nur mit sechs Monaten.
        Instant grenze = AnfragenLoeschService.grenze(jetzt, FRIST_MONATE);
        long faellig = messungen.zaehleAelterAls(grenze);
        if (faellig == 0) return 0;

        if (!aktiv) {
            log.info("[SCANMESSUNG] Trockenlauf: wuerde {} Scanner-Messungen loeschen", faellig);
            return 0;
        }
        if (faellig > maxProLauf) {
            // Notbremse: so viele auf einmal ist eher ein Fehler als Alltag.
            log.error("[SCANMESSUNG] ANGEHALTEN: {} Scanner-Messungen faellig, erlaubt sind {} je Lauf. Nichts geloescht.",
                    faellig, maxProLauf);
            hinweise.melden("LOESCHUNG", null, null, "Löschung angehalten (Scanner-Messungen)",
                    faellig + " Scanner-Messungen sind älter als " + FRIST_MONATE
                            + " Monate, erlaubt sind " + maxProLauf + " je Lauf. Es wurde nichts gelöscht. "
                            + "Bitte prüfen (Log [SCANMESSUNG]) und SCANNER_MESSUNG_LOESCHUNG_MAX_PRO_LAUF anpassen, "
                            + "wenn das so stimmt.");
            return 0;
        }

        int weg = messungen.loescheAelterAls(grenze);
        log.info("[SCANMESSUNG] {} Scanner-Messungen nach {} Monaten geloescht", weg, FRIST_MONATE);
        return weg;
    }
}
