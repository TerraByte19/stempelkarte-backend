package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Bringt eine Aenderung am Apple-Pass einer Karte (z. B. den eigenen Namen
 * neben dem Logo) auf alle iPhones, die diese Karte gespeichert haben.
 *
 * Je Kundenkarte wie beim stillen Update (StillesUpdateService): erst
 * updatedAt anheben (CustomerCardRepository#passStillAuffrischen, eine
 * UPDATE-Zeile - ueberschreibt keinen Stempel, der gerade am Tresen gebucht
 * wird), dann Push mit leerem Payload. Kein changeMessage, kein
 * Nachrichtenlimit beruehrt.
 *
 * Gedrosselt im eigenen Hintergrund-Thread: jedes iPhone holt nach dem Push
 * seinen Pass, und ein Pass-Bau kostet Server-Zeit. Eine Filialkarte kann
 * einige hundert Kunden haben - ohne Pause kaeme die ganze Welle auf einmal.
 * Mehrere Aenderungen hintereinander laufen nacheinander ab (ein Thread).
 *
 * Jeder Push zaehlt bei Apple gegen das Tageslimit des Passes - deshalb ruft
 * der Controller das nur, wenn sich der Wert wirklich geaendert hat.
 */
@Service
public class KartenPaesseAuffrischer {

    private static final Logger log = LoggerFactory.getLogger(KartenPaesseAuffrischer.class);

    static final int BATCH = 10;
    static final long PAUSE_MS = 5_000L;

    /** Fuer Tests austauschbar: die Pause zwischen zwei Batches. */
    interface Schlaefer { void schlafe(long ms) throws InterruptedException; }

    private final AppleDeviceRepository deviceRepo;
    private final CustomerCardRepository customerCardRepo;
    private final ApnsPushService apns;
    private final Executor executor;
    private final Schlaefer schlaefer;

    @Autowired
    public KartenPaesseAuffrischer(AppleDeviceRepository deviceRepo,
                                   CustomerCardRepository customerCardRepo,
                                   ApnsPushService apns) {
        this(deviceRepo, customerCardRepo, apns,
                Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "wallet-karte-auffrischen");
                    t.setDaemon(true);
                    return t;
                }),
                Thread::sleep);
    }

    KartenPaesseAuffrischer(AppleDeviceRepository deviceRepo,
                            CustomerCardRepository customerCardRepo,
                            ApnsPushService apns, Executor executor, Schlaefer schlaefer) {
        this.deviceRepo = deviceRepo;
        this.customerCardRepo = customerCardRepo;
        this.apns = apns;
        this.executor = executor;
        this.schlaefer = schlaefer;
    }

    /**
     * Startet das Auffrischen im Hintergrund und kehrt sofort zurueck. Die
     * Aenderung an der Karte muss vorher gespeichert (committet) sein, sonst
     * holt das iPhone noch den alten Stand.
     *
     * @return wie viele Kundenkarten mit iPhone betroffen sind
     */
    public int auffrischen(Card card) {
        String cardId = card.getId();
        List<String> serials = deviceRepo.findSerialsFuerKarte(cardId);
        if (serials.isEmpty()) {
            log.info("[WALLET-KARTE] karte={} keine iPhones registriert, nichts aufzufrischen", cardId);
            return 0;
        }
        log.info("[WALLET-KARTE] START karte={} kundenkarten={}", cardId, serials.size());
        executor.execute(() -> ausfuehren(cardId, serials));
        return serials.size();
    }

    void ausfuehren(String cardId, List<String> serials) {
        int aufgefrischt = 0, gesendet = 0, fehler = 0;
        boolean pushen = apns.aktiv();
        if (!pushen) {
            log.warn("[WALLET-KARTE] karte={} APNs aus - nur updatedAt angehoben, kein Push", cardId);
        }
        try {
            for (int i = 0; i < serials.size(); i++) {
                if (i > 0 && i % BATCH == 0) schlaefer.schlafe(PAUSE_MS);
                String serial = serials.get(i);
                try {
                    if (customerCardRepo.passStillAuffrischen(serial, Instant.now()) > 0) aufgefrischt++;
                    if (pushen) {
                        ApnsPushService.PushErgebnis p = apns.pushAnGeraete(serial, true);
                        gesendet += p.gesendet();
                        fehler += p.fehler();
                    }
                } catch (ApnsPushService.SchluesselFehler e) {
                    // Gilt fuer jede weitere Karte genauso: nicht weiter pushen,
                    // updatedAt aber weiter anheben - das iPhone holt dann beim
                    // naechsten eigenen Abgleich den neuen Pass.
                    pushen = false;
                    fehler++;
                    log.error("[WALLET-KARTE] karte={} APNs-Schluessel fehlerhaft: {}", cardId, e.getMessage());
                } catch (RuntimeException e) {
                    fehler++;
                    log.warn("[WALLET-KARTE] karte={} serial={} fehler={}", cardId, serial, e.getMessage());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            log.info("[WALLET-KARTE] ENDE karte={} kundenkarten={} aufgefrischt={} gesendet={} fehler={}",
                    cardId, serials.size(), aufgefrischt, gesendet, fehler);
        }
    }

    /** Server faehrt herunter: den Thread nicht haengen lassen. */
    @jakarta.annotation.PreDestroy
    void herunterfahren() {
        if (executor instanceof java.util.concurrent.ExecutorService es) es.shutdownNow();
    }
}
