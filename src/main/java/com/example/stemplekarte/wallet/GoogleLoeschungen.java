package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.GoogleLoeschung;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.GoogleLoeschungRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Geloeschte Kundenkarten auch bei Google leeren. Loeschen kann man ein Objekt
 * dort nicht (FAQ: "you cannot delete classes or objects"), also bleibt nur
 * eine leere, abgelaufene Huelle ohne Namen, Stand, QR-Code und Kartenlink.
 *
 * <p>Gilt fuer JEDE geloeschte Karte, auch wenn der Kunde nie "Zu Google
 * Wallet" gedrueckt hat (google_geholt = false): lief zwischendurch ein
 * aelterer Serverstand (Rollback), hat der beim Anzeigen der Kartenseite
 * trotzdem ein Objekt mit Namen angelegt. Gibt es keines, antwortet Google 404
 * und hat nur die zufaellige Kartennummer gesehen.
 *
 * <p>Die Vormerkung liegt in der Datenbank, in derselben Transaktion wie die
 * Loeschung: danach kennt niemand mehr die Kartennummer. Geleert wird sofort
 * nach dem Commit. Abgehakt wird erst beim zweiten Durchgang, fruehestens eine
 * Stunde spaeter. Der holt nach, was ein Neustart oder ein Fehler bei Google
 * verhindert hat, und faengt ein Update ab, das beim Loeschen gerade unterwegs
 * war und den Namen noch einmal hingeschrieben hat.
 */
@Service
public class GoogleLoeschungen {

    private static final Logger log = LoggerFactory.getLogger(GoogleLoeschungen.class);

    static final Duration NACHKONTROLLE = Duration.ofHours(1);
    static final int PAKET = 100;
    /** So oft hintereinander nicht erreichbar: Schluss, naechste Stunde wieder. */
    static final int FEHLER_GRENZE = 5;

    private final GoogleLoeschungRepository repo;
    private final CustomerCardRepository kundenkarten;
    private final GoogleWalletService google;
    private final GoogleTakt takt;
    private final AtomicBoolean laeuft = new AtomicBoolean();

    public GoogleLoeschungen(GoogleLoeschungRepository repo, CustomerCardRepository kundenkarten,
                             GoogleWalletService google, GoogleTakt takt) {
        this.repo = repo;
        this.kundenkarten = kundenkarten;
        this.google = google;
        this.takt = takt;
    }

    /** In der Transaktion der Loeschung aufrufen. */
    @Transactional
    public void vormerken(Collection<String> ids) {
        Instant jetzt = Instant.now();
        repo.saveAll(ids.stream().map(id -> GoogleLoeschung.von(id, jetzt)).toList());
    }

    /** Erster Durchgang, nach dem Commit. Die Vormerkung bleibt fuer die Nachkontrolle. */
    public void sofort(List<String> ids) {
        durchgang(ids, false);
    }

    /** Stuendlich: Nachkontrolle, danach ist die Vormerkung weg. */
    @Scheduled(cron = "0 25 * * * *", zone = "Europe/Berlin")
    public void nachkontrolle() {
        GoogleTakt.imHintergrund("google-loeschungen", laeuft, () -> {
            try {
                nachkontrolle(Instant.now());
            } catch (Exception e) {
                log.warn("[GOOGLE-LOESCHUNG] Nachkontrolle abgebrochen: {}", e.getClass().getSimpleName());
            }
        });
    }

    void nachkontrolle(Instant jetzt) {
        if (!google.istBereit()) return;
        String nach = "";
        while (true) {
            List<String> paket = repo.offen(jetzt.minus(NACHKONTROLLE), nach, PageRequest.of(0, PAKET));
            if (paket.isEmpty() || !durchgang(paket, true)) return;
            nach = paket.get(paket.size() - 1);
        }
    }

    /** @return false = abgebrochen, Google ist nicht erreichbar */
    private boolean durchgang(List<String> ids, boolean abhaken) {
        if (!google.istBereit() || ids.isEmpty()) return true;
        int geleert = 0, sauber = 0, fehler = 0, amStueck = 0;
        for (String id : ids) {
            // Letzte Sicherung: eine Karte, die es noch gibt, nie leeren.
            if (kundenkarten.existsById(id)) {
                log.warn("[GOOGLE-LOESCHUNG] Vorgemerkte Karte gibt es noch, Vormerkung verworfen");
                repo.deleteById(id);
                continue;
            }
            GoogleWalletService.Leerung l = google.leereGeloeschtes(id, takt::warte);
            amStueck = l == GoogleWalletService.Leerung.NICHT_ERREICHBAR ? amStueck + 1 : 0;
            switch (l) {
                case GELEERT -> geleert++;
                case NICHTS_ZU_TUN -> sauber++;
                case FEHLER, NICHT_ERREICHBAR -> fehler++;
            }
            boolean erledigt = l == GoogleWalletService.Leerung.GELEERT || l == GoogleWalletService.Leerung.NICHTS_ZU_TUN;
            if (erledigt && abhaken) repo.deleteById(id);
            if (amStueck >= FEHLER_GRENZE) break;
        }
        boolean abgebrochen = amStueck >= FEHLER_GRENZE;
        // Nur Zahlen: wessen Karten das waren, gehoert nach der Loeschung nicht ins Log.
        log.info("[GOOGLE-LOESCHUNG] {}: karten={} geleert={} nichtsZuTun={} fehler={}{}",
                abhaken ? "Nachkontrolle" : "Sofort", ids.size(), geleert, sauber, fehler,
                abgebrochen ? " ABGEBROCHEN, naechster Versuch in einer Stunde" : "");
        return !abgebrochen;
    }
}
