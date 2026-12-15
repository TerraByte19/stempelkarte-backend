package com.example.stemplekarte.service;

import com.example.stemplekarte.repository.ZustimmungNachweisRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * Loescht den Nachweis der Zustimmung zu AGB und AVV (zustimmung_nachweis)
 * drei Jahre nach dem Loeschen des Ladens. Begruendung: regelmaessige
 * Verjaehrung (§ 195 BGB) - so lange kann noch streitig werden, ob und
 * welchem Text der Laden zugestimmt hat. Solange der Laden besteht, bleibt
 * der Nachweis.
 *
 * <p>Der Vermerk laden_geloescht_am kommt beim Loeschen des Ladens
 * (LadenLoeschung, alle Wege: Admin-Panel, 30 Tage nach Vertragsende,
 * Nichtzahler, "Konto loeschen"). Zeilen, deren Laden schon vorher weg war,
 * markiert dieser Lauf mit dem Zeitpunkt des Laufs - das geschieht auch im
 * Trockenlauf, denn es loescht nichts und haelt nur fest, dass der Laden fehlt.
 *
 * <p>Die drei Jahre stehen fest im Code (ganze Berliner Tage wie bei den
 * Anfragen). Schalter ZUSTIMMUNG_NACHWEIS_LOESCHUNG_AKTIV (Standard aus = nur
 * die Anzahl im Log), Notbremse ZUSTIMMUNG_NACHWEIS_LOESCHUNG_MAX_PRO_LAUF.
 * Muster: ScannerMessungLoeschService.
 */
@Service
public class ZustimmungNachweisLoeschService {

    private static final Logger log = LoggerFactory.getLogger(ZustimmungNachweisLoeschService.class);

    static final int FRIST_MONATE = 36;

    private final ZustimmungNachweisRepository nachweise;
    private final BetreiberHinweisService hinweise;
    private final boolean aktiv;
    private final int maxProLauf;

    public ZustimmungNachweisLoeschService(ZustimmungNachweisRepository nachweise, BetreiberHinweisService hinweise,
            @Value("${stempelkarte.zustimmung-nachweis-loeschung.aktiv:false}") boolean aktiv,
            @Value("${stempelkarte.zustimmung-nachweis-loeschung.max-pro-lauf:500}") int maxProLauf) {
        this.nachweise = nachweise;
        this.hinweise = hinweise;
        this.aktiv = aktiv;
        this.maxProLauf = Math.max(maxProLauf, 0);
        log.info("[NACHWEIS] Loeschung 3 Jahre nach Loeschung des Ladens: {} (hoechstens {} je Lauf)",
                aktiv ? "AKTIV" : "AUS (Trockenlauf)", this.maxProLauf);
    }

    /** Taeglich 4:20 Uhr Berlin, nach den anderen naechtlichen Aufgaben (zuletzt 4:10). */
    @Scheduled(cron = "0 20 4 * * *", zone = "Europe/Berlin")
    public void lauf() {
        try {
            lauf(Instant.now());
        } catch (Exception e) {
            log.error("[NACHWEIS] Lauf abgebrochen: {}", e.toString(), e);
        }
    }

    /** Fuer Tests mit fester Zeit. Rueckgabe: Zahl der geloeschten Nachweise. */
    int lauf(Instant jetzt) {
        int verwaist = nachweise.markiereVerwaiste(jetzt);
        if (verwaist > 0) {
            log.info("[NACHWEIS] {} Nachweise ohne Laden gefunden, ab heute laufen die 3 Jahre", verwaist);
        }

        Instant grenze = AnfragenLoeschService.grenze(jetzt, FRIST_MONATE);
        long faellig = nachweise.zaehleLadenGeloeschtVor(grenze);
        if (faellig == 0) return 0;

        if (!aktiv) {
            log.info("[NACHWEIS] Trockenlauf: wuerde {} Nachweise der Zustimmung loeschen", faellig);
            return 0;
        }
        if (faellig > maxProLauf) {
            // Notbremse: so viele auf einmal ist eher ein Fehler als Alltag.
            log.error("[NACHWEIS] ANGEHALTEN: {} Nachweise faellig, erlaubt sind {} je Lauf. Nichts geloescht.",
                    faellig, maxProLauf);
            hinweise.melden("LOESCHUNG", null, null, "Löschung angehalten (Nachweis der Zustimmung)",
                    faellig + " Nachweise der Zustimmung zu AGB und AVV sind fällig (Laden seit mehr als "
                            + "3 Jahren gelöscht), erlaubt sind " + maxProLauf + " je Lauf. Es wurde nichts "
                            + "gelöscht. Bitte prüfen (Log [NACHWEIS]) und ZUSTIMMUNG_NACHWEIS_LOESCHUNG_MAX_PRO_LAUF "
                            + "anpassen, wenn das so stimmt.");
            return 0;
        }

        int weg = nachweise.loescheLadenGeloeschtVor(grenze);
        log.info("[NACHWEIS] {} Nachweise der Zustimmung 3 Jahre nach Loeschung des Ladens geloescht", weg);
        return weg;
    }
}
