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
 * mit Ablauf des dritten Kalenderjahres nach dem Loeschen des Ladens, also
 * ab dem 1.1. des vierten Jahres (Berliner Zeit). Begruendung: regelmaessige
 * Verjaehrung, drei Jahre ab Jahresende (§§ 195, 199 BGB) - so lange kann
 * noch streitig werden, ob und welchem Text der Laden zugestimmt hat.
 * Solange der Laden besteht, bleibt der Nachweis.
 *
 * <p>Der Vermerk laden_geloescht_am kommt beim Loeschen des Ladens
 * (LadenLoeschung, alle Wege: Admin-Panel, 30 Tage nach Vertragsende,
 * Nichtzahler, "Konto loeschen"). Zeilen, deren Laden schon vorher weg war,
 * markiert dieser Lauf mit dem Zeitpunkt des Laufs - das geschieht auch im
 * Trockenlauf, denn es loescht nichts und haelt nur fest, dass der Laden fehlt.
 *
 * <p>Die Frist steht fest im Code. Schalter ZUSTIMMUNG_NACHWEIS_LOESCHUNG_AKTIV (Standard aus = nur
 * die Anzahl im Log), Notbremse ZUSTIMMUNG_NACHWEIS_LOESCHUNG_MAX_PRO_LAUF.
 * Muster: ScannerMessungLoeschService.
 */
@Service
public class ZustimmungNachweisLoeschService {

    private static final Logger log = LoggerFactory.getLogger(ZustimmungNachweisLoeschService.class);

    /** Volle Kalenderjahre nach dem Jahr der Loeschung. */
    static final int FRIST_JAHRE = 3;
    private static final java.time.ZoneId BERLIN = java.time.ZoneId.of("Europe/Berlin");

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
        log.info("[NACHWEIS] Loeschung mit Ablauf des 3. Kalenderjahres nach Loeschung des Ladens: {} (hoechstens {} je Lauf)",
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
            log.info("[NACHWEIS] {} Nachweise ohne Laden gefunden, ab heute gilt die Frist", verwaist);
        }

        Instant grenze = grenze(jetzt);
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
                    faellig + " Nachweise der Zustimmung zu AGB und AVV sind fällig (Laden vor mehr als "
                            + "3 vollen Kalenderjahren gelöscht), erlaubt sind " + maxProLauf + " je Lauf. Es wurde nichts "
                            + "gelöscht. Bitte prüfen (Log [NACHWEIS]) und ZUSTIMMUNG_NACHWEIS_LOESCHUNG_MAX_PRO_LAUF "
                            + "anpassen, wenn das so stimmt.");
            return 0;
        }

        int weg = nachweise.loescheLadenGeloeschtVor(grenze);
        log.info("[NACHWEIS] {} Nachweise der Zustimmung nach Ablauf der Frist geloescht", weg);
        return weg;
    }

    /**
     * Faellig ist, was vor dieser Grenze geloescht wurde: 1.1. 0:00 Uhr Berlin
     * des Jahres (heute - 3). Laden geloescht im Jahr Y = faellig ab 1.1. Y+4.
     */
    static Instant grenze(Instant jetzt) {
        int jahr = jetzt.atZone(BERLIN).getYear();
        return java.time.LocalDate.of(jahr - FRIST_JAHRE, 1, 1).atStartOfDay(BERLIN).toInstant();
    }
}
