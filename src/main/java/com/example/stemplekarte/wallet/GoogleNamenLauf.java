package com.example.stemplekarte.wallet;

import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.wallet.GoogleWalletService.NamenErgebnis;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Einmal-Lauf: Namen aus den Google-Objekten von Kunden nehmen, die ihre Karte
 * gar nicht in Google Wallet haben. Bis zum Merker google_geholt legte schon
 * das Anzeigen der Kartenseite ein Objekt mit Namen an, auch fuer iPhones.
 *
 * <p>Schalter GOOGLE_NAMEN_LEEREN_AKTIV, Standard aus = keine Abfrage, kein
 * Aufruf. An: laeuft zur naechsten vollen Stunde (Minute 40) los, hoechstens
 * 5 Anfragen je Sekunde (GoogleTakt). Jede behandelte Karte wird in
 * google_altlast_am abgehakt: nach Neustart oder Abbruch geht es dort weiter,
 * ist alles durch, passiert nichts mehr. Fehler bleiben offen und kommen in
 * der naechsten Stunde wieder dran.
 *
 * <p>Arbeitet nur, wenn auch GOOGLE_ALTKARTEN_STOPPEN_AKTIV an ist. Sonst ist
 * hasUsers noch nicht am echten Handy geprueft, und der naechste Stempel
 * schriebe den Namen ohnehin wieder hin.
 *
 * <p>Angefasst wird nur der Name und nur bei ausdruecklichem hasUsers = false.
 * Speichert der Kunde die Karte spaeter doch, schreibt
 * GoogleWalletService#generateSaveUrl ihn wieder hinein.
 */
@Service
public class GoogleNamenLauf {

    private static final Logger log = LoggerFactory.getLogger(GoogleNamenLauf.class);

    static final int PAKET = 100;

    private final CustomerCardRepository kundenkarten;
    private final GoogleWalletService google;
    private final GoogleTakt takt;
    private final boolean aktiv;
    private final AtomicBoolean laeuft = new AtomicBoolean();

    public GoogleNamenLauf(CustomerCardRepository kundenkarten, GoogleWalletService google, GoogleTakt takt,
                           @Value("${stempelkarte.google-namen-leeren.aktiv:false}") boolean aktiv) {
        this.kundenkarten = kundenkarten;
        this.google = google;
        this.takt = takt;
        this.aktiv = aktiv;
    }

    @Scheduled(cron = "0 40 * * * *", zone = "Europe/Berlin")
    public void starte() {
        if (!aktiv) return;
        if (!google.altkartenStoppen()) {
            log.warn("[GOOGLE-NAMEN] Laeuft nicht: erst GOOGLE_ALTKARTEN_STOPPEN_AKTIV einschalten");
            return;
        }
        GoogleTakt.imHintergrund("google-namen", laeuft, this::lauf);
    }

    void lauf() {
        if (!aktiv || !google.altkartenStoppen() || !google.istBereit()) return;
        try {
            alle();
        } catch (Exception e) {
            // Nur die Art des Fehlers: Meldungen von Google enthalten die Objekt-ID.
            log.warn("[GOOGLE-NAMEN] Lauf abgebrochen: {}", e.getClass().getSimpleName());
        }
    }

    private void alle() {
        Map<NamenErgebnis, Integer> zahlen = new EnumMap<>(NamenErgebnis.class);
        int amStueck = 0;
        String nach = "";
        List<String> paket;
        while (amStueck < GoogleLoeschungen.FEHLER_GRENZE
                && !(paket = kundenkarten.googleAltlasten(nach, PageRequest.of(0, PAKET))).isEmpty()) {
            for (String id : paket) {
                nach = id;
                NamenErgebnis e = google.leereNamenOhneNutzer(id, takt::warte);
                zahlen.merge(e, 1, Integer::sum);
                amStueck = e == NamenErgebnis.NICHT_ERREICHBAR ? amStueck + 1 : 0;
                if (amStueck >= GoogleLoeschungen.FEHLER_GRENZE) break;
                if (e != NamenErgebnis.FEHLER && e != NamenErgebnis.NICHT_ERREICHBAR) abhaken(id, e);
            }
            log.info("[GOOGLE-NAMEN] bisher: {}", zahlen);
        }
        if (zahlen.isEmpty()) return;
        boolean offen = zahlen.containsKey(NamenErgebnis.FEHLER) || zahlen.containsKey(NamenErgebnis.NICHT_ERREICHBAR);
        log.info("[GOOGLE-NAMEN] {}: {}", offen ? "Nicht alles geschafft, weiter in einer Stunde" : "Lauf fertig", zahlen);
    }

    private void abhaken(String id, NamenErgebnis e) {
        boolean dazwischenGedrueckt = kundenkarten.googleAltlastErledigt(id, Instant.now()) == 0;
        // Genau jetzt doch gespeichert: den Namen gleich wieder hinschreiben.
        if (e == NamenErgebnis.GELEERT_JETZT_MIT_NUTZER
                || (e == NamenErgebnis.GELEERT && dazwischenGedrueckt && kundenkarten.existsById(id))) {
            google.notifyUpdate(id);
        }
    }
}
