package com.example.stemplekarte.service;

import com.example.stemplekarte.repository.BetreiberHinweisRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * Loescht Zahlungs-Hinweise an den Betreiber (betreiber_hinweis) nach zwoelf
 * Monaten, gelesen oder nicht (Entscheidung des Inhabers vom 10.12.2026).
 *
 * <p>Die Hinweise sind Merkzettel fuer das Admin-Panel, keine Belege. Alles
 * fuer Rechnung und Buchhaltung steht woanders und wird hier NICHT angefasst:
 * shop_payments, stripe_gebuehren, stripe_events und die Rechnungen bei
 * Stripe.
 *
 * <p>Hinweise der Art LOESCHUNG bleiben: sie sind der einzige Nachweis, dass
 * ein Laden geloescht wurde, und enthalten nur seine ID und Zahlen.
 *
 * <p>Schalter HINWEIS_LOESCHUNG_AKTIV (Standard aus = nur die Anzahl im
 * Log), Notbremse HINWEIS_LOESCHUNG_MAX_PRO_LAUF. Muster: AnfragenLoeschService.
 */
@Service
public class HinweisLoeschService {

    private static final Logger log = LoggerFactory.getLogger(HinweisLoeschService.class);

    private final BetreiberHinweisRepository eintraege;
    private final BetreiberHinweisService hinweise;
    private final boolean aktiv;
    private final int maxProLauf;

    public HinweisLoeschService(BetreiberHinweisRepository eintraege, BetreiberHinweisService hinweise,
            @Value("${stempelkarte.hinweis-loeschung.aktiv:false}") boolean aktiv,
            @Value("${stempelkarte.hinweis-loeschung.max-pro-lauf:50}") int maxProLauf) {
        this.eintraege = eintraege;
        this.hinweise = hinweise;
        this.aktiv = aktiv;
        this.maxProLauf = Math.max(maxProLauf, 0);
        log.info("[HINWEIS] Loeschung nach {} Monaten: {} (hoechstens {} je Lauf)",
                AnfragenLoeschService.FRIST_MONATE, aktiv ? "AKTIV" : "Trockenlauf", this.maxProLauf);
    }

    /** Taeglich 4:00 Uhr Berlin, nach den anderen naechtlichen Aufgaben. */
    @Scheduled(cron = "0 0 4 * * *", zone = "Europe/Berlin")
    public void lauf() {
        try {
            lauf(Instant.now());
        } catch (Exception e) {
            log.error("[HINWEIS] Lauf abgebrochen: {}", e.toString(), e);
        }
    }

    /** Fuer Tests mit fester Zeit. Rueckgabe: Zahl der geloeschten Eintraege. */
    int lauf(Instant jetzt) {
        // Dieselbe Rechnung wie bei den Anfragen: ganze Berliner Tage.
        Instant grenze = AnfragenLoeschService.grenze(jetzt);
        long faellig = eintraege.zaehleAelterAls(grenze);
        if (faellig == 0) return 0;

        if (!aktiv) {
            log.info("[HINWEIS] Trockenlauf: wuerde {} Zahlungs-Hinweis(e) loeschen", faellig);
            return 0;
        }
        if (faellig > maxProLauf) {
            // Notbremse: so viele auf einmal ist eher ein Fehler als Alltag.
            log.error("[HINWEIS] ANGEHALTEN: {} Zahlungs-Hinweis(e) faellig, erlaubt sind {} je Lauf. Nichts geloescht.",
                    faellig, maxProLauf);
            hinweise.melden("LOESCHUNG", null, null, "Löschung angehalten (Zahlungs-Hinweise)",
                    faellig + " Zahlungs-Hinweise sind älter als " + AnfragenLoeschService.FRIST_MONATE
                            + " Monate, erlaubt sind " + maxProLauf + " je Lauf. Es wurde nichts gelöscht. "
                            + "Bitte prüfen (Log [HINWEIS]) und HINWEIS_LOESCHUNG_MAX_PRO_LAUF anpassen, "
                            + "wenn das so stimmt.");
            return 0;
        }

        int weg = eintraege.loescheAelterAls(grenze);
        log.info("[HINWEIS] {} Zahlungs-Hinweis(e) nach {} Monaten geloescht", weg, AnfragenLoeschService.FRIST_MONATE);
        return weg;
    }
}
