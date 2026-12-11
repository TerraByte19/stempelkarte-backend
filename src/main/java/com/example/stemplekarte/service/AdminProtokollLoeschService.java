package com.example.stemplekarte.service;

import com.example.stemplekarte.repository.AdminZugriffRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * Loescht Eintraege aus dem Protokoll der Admin-Zugriffe (admin_zugriff), die
 * aelter als zwoelf Monate sind (Entscheidung des Inhabers vom 10.12.2026).
 *
 * <p>Das Protokoll selbst laeuft IMMER und hat absichtlich keinen Schalter:
 * AdminZugangService und AdminKettenService schreiben jeden Zugriff mit. Auch
 * die zwoelf Monate stehen fest im Code - mit einer einstellbaren Frist
 * liesse sich ein frischer Zugriff wieder verstecken.
 *
 * <p>Der Schalter ADMIN_PROTOKOLL_LOESCHUNG_AKTIV (Standard aus = nur die
 * Anzahl im Log) gilt nur fuer das Loeschen alter Eintraege, Notbremse
 * ADMIN_PROTOKOLL_LOESCHUNG_MAX_PRO_LAUF. Muster: AnfragenLoeschService.
 */
@Service
public class AdminProtokollLoeschService {

    private static final Logger log = LoggerFactory.getLogger(AdminProtokollLoeschService.class);

    private final AdminZugriffRepository eintraege;
    private final BetreiberHinweisService hinweise;
    private final boolean aktiv;
    private final int maxProLauf;

    public AdminProtokollLoeschService(AdminZugriffRepository eintraege, BetreiberHinweisService hinweise,
            @Value("${stempelkarte.admin-protokoll-loeschung.aktiv:false}") boolean aktiv,
            @Value("${stempelkarte.admin-protokoll-loeschung.max-pro-lauf:200}") int maxProLauf) {
        this.eintraege = eintraege;
        this.hinweise = hinweise;
        this.aktiv = aktiv;
        this.maxProLauf = Math.max(maxProLauf, 0);
        log.info("[PROTOKOLL] Loeschung nach {} Monaten: {} (hoechstens {} je Lauf)",
                AnfragenLoeschService.FRIST_MONATE, aktiv ? "AKTIV" : "Trockenlauf", this.maxProLauf);
    }

    /** Taeglich 4:05 Uhr Berlin, nach den anderen naechtlichen Aufgaben. */
    @Scheduled(cron = "0 5 4 * * *", zone = "Europe/Berlin")
    public void lauf() {
        try {
            lauf(Instant.now());
        } catch (Exception e) {
            log.error("[PROTOKOLL] Lauf abgebrochen: {}", e.toString(), e);
        }
    }

    /** Fuer Tests mit fester Zeit. Rueckgabe: Zahl der geloeschten Eintraege. */
    int lauf(Instant jetzt) {
        // Dieselbe Rechnung wie bei den Anfragen: ganze Berliner Tage.
        Instant grenze = AnfragenLoeschService.grenze(jetzt);
        long faellig = eintraege.zaehleAelterAls(grenze);
        if (faellig == 0) return 0;

        if (!aktiv) {
            log.info("[PROTOKOLL] Trockenlauf: wuerde {} Eintraege im Zugriffsprotokoll loeschen", faellig);
            return 0;
        }
        if (faellig > maxProLauf) {
            // Notbremse: so viele auf einmal ist eher ein Fehler als Alltag.
            log.error("[PROTOKOLL] ANGEHALTEN: {} Eintraege im Zugriffsprotokoll faellig, erlaubt sind {} je Lauf. Nichts geloescht.",
                    faellig, maxProLauf);
            hinweise.melden("LOESCHUNG", null, null, "Löschung angehalten (Zugriffsprotokoll)",
                    faellig + " Einträge im Zugriffsprotokoll sind älter als " + AnfragenLoeschService.FRIST_MONATE
                            + " Monate, erlaubt sind " + maxProLauf + " je Lauf. Es wurde nichts gelöscht. "
                            + "Bitte prüfen (Log [PROTOKOLL]) und ADMIN_PROTOKOLL_LOESCHUNG_MAX_PRO_LAUF anpassen, "
                            + "wenn das so stimmt.");
            return 0;
        }

        int weg = eintraege.loescheAelterAls(grenze);
        log.info("[PROTOKOLL] {} Eintraege im Zugriffsprotokoll nach {} Monaten geloescht", weg, AnfragenLoeschService.FRIST_MONATE);
        return weg;
    }
}
