package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Bringt eine Aenderung am Apple-Pass einer Karte (den eigenen Namen neben
 * dem Logo) auf die iPhones, die diese Karte gespeichert haben.
 *
 * Zwei Schritte, bewusst getrennt:
 *
 *  1. Sofort, im Request: updatedAt ALLER Kundenkarten der Karte in einer
 *     UPDATE-Zeile anheben (CustomerCardRepository#passStillAuffrischenFuerKarte).
 *     Geht der Server danach neu an und der geplante Push faellt weg, holt
 *     das iPhone den neuen Namen trotzdem beim naechsten Abgleich (spaetestens
 *     mit dem naechsten Stempel-Push). Ein UPDATE ueberschreibt keinen Stempel,
 *     der gerade am Tresen gebucht wird.
 *  2. Verzoegert, im Hintergrund: stiller Push an die registrierten iPhones.
 *     Erst 10 Minuten nach der LETZTEN Aenderung - wer im Editor dreimal
 *     hintereinander speichert, loest einen Lauf aus, nicht drei. Apple
 *     erlaubt nur wenige Pass-Pushes am Tag; Karten, die heute schon 2 Pushes
 *     hatten (WalletDiagnose), bekommen keinen weiteren - der Name kommt dann
 *     mit dem naechsten Stempel.
 *
 * Der Lauf ist gedrosselt (10 Pushes, dann 5 s Pause): jedes iPhone holt
 * danach seinen Pass, und ein Pass-Bau kostet Server-Zeit.
 */
@Service
public class KartenPaesseAuffrischer {

    private static final Logger log = LoggerFactory.getLogger(KartenPaesseAuffrischer.class);

    static final long VERZOEGERUNG_MS = 10 * 60_000L;
    static final int BATCH = 10;
    static final long PAUSE_MS = 5_000L;
    /** Ab so vielen Pushes heute bekommt eine Kundenkarte keinen weiteren. */
    static final int MAX_PUSHES_HEUTE = 2;

    /** Fuer Tests austauschbar: plant einen Lauf nach einer Verzoegerung. */
    interface Planer { Future<?> planen(Runnable lauf, long verzoegerungMs); }

    /** Fuer Tests austauschbar: die Pause zwischen zwei Batches. */
    interface Schlaefer { void schlafe(long ms) throws InterruptedException; }

    private final AppleDeviceRepository deviceRepo;
    private final CustomerCardRepository customerCardRepo;
    private final ApnsPushService apns;
    private final WalletDiagnose diagnose;
    private final Planer planer;
    private final Schlaefer schlaefer;
    private final ScheduledExecutorService eigenerThread;

    /** Wartender Lauf je Karte. Eine neue Aenderung ersetzt ihn. */
    private final Map<String, Future<?>> wartend = new HashMap<>();

    @Autowired
    public KartenPaesseAuffrischer(AppleDeviceRepository deviceRepo,
                                   CustomerCardRepository customerCardRepo,
                                   ApnsPushService apns, WalletDiagnose diagnose) {
        this(deviceRepo, customerCardRepo, apns, diagnose,
                Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "wallet-karte-auffrischen");
                    t.setDaemon(true);
                    return t;
                }));
    }

    private KartenPaesseAuffrischer(AppleDeviceRepository deviceRepo,
                                    CustomerCardRepository customerCardRepo,
                                    ApnsPushService apns, WalletDiagnose diagnose,
                                    ScheduledExecutorService thread) {
        this(deviceRepo, customerCardRepo, apns, diagnose,
                (lauf, ms) -> thread.schedule(lauf, ms, TimeUnit.MILLISECONDS),
                Thread::sleep, thread);
    }

    KartenPaesseAuffrischer(AppleDeviceRepository deviceRepo,
                            CustomerCardRepository customerCardRepo,
                            ApnsPushService apns, WalletDiagnose diagnose,
                            Planer planer, Schlaefer schlaefer,
                            ScheduledExecutorService eigenerThread) {
        this.deviceRepo = deviceRepo;
        this.customerCardRepo = customerCardRepo;
        this.apns = apns;
        this.diagnose = diagnose;
        this.planer = planer;
        this.schlaefer = schlaefer;
        this.eigenerThread = eigenerThread;
    }

    /**
     * Hebt updatedAt aller Kundenkarten der Karte sofort an und plant den
     * Push in {@link #VERZOEGERUNG_MS}. Ein schon wartender Lauf fuer diese
     * Karte wird ersetzt. Die Aenderung an der Karte muss vorher gespeichert
     * (committet) sein.
     *
     * @return wie viele Kundenkarten aufgefrischt wurden
     */
    public int auffrischen(Card card) {
        String cardId = card.getId();
        int aufgefrischt = customerCardRepo.passStillAuffrischenFuerKarte(cardId, Instant.now());
        planen(cardId);
        log.info("[WALLET-KARTE] karte={} aufgefrischt={} push geplant in {} min",
                cardId, aufgefrischt, VERZOEGERUNG_MS / 60_000L);
        return aufgefrischt;
    }

    private void planen(String cardId) {
        AtomicReference<Future<?>> meiner = new AtomicReference<>();
        Runnable lauf = () -> {
            synchronized (wartend) {
                // Nur laufen, wenn dieser Lauf noch der eingetragene ist. Ein
                // Abbrechen kommt zu spaet, wenn der Lauf gerade startet -
                // dann stuende ein neuerer schon in der Map und beide
                // pushten. Der neuere uebernimmt.
                Future<?> eigener = meiner.get();
                if (eigener == null || wartend.get(cardId) != eigener) {
                    log.info("[WALLET-KARTE] karte={} Lauf ersetzt, uebersprungen", cardId);
                    return;
                }
                wartend.remove(cardId);
            }
            ausfuehren(cardId);
        };
        synchronized (wartend) {
            Future<?> alt = wartend.remove(cardId);
            if (alt != null) {
                alt.cancel(false);
                log.info("[WALLET-KARTE] karte={} wartender Push ersetzt", cardId);
            }
            Future<?> neu = planer.planen(lauf, VERZOEGERUNG_MS);
            meiner.set(neu);
            wartend.put(cardId, neu);
        }
    }

    /** Wie viele Laeufe gerade warten (Tests). */
    int wartendeLaeufe() {
        synchronized (wartend) { return wartend.size(); }
    }

    void ausfuehren(String cardId) {
        // Ein Fehler hier landete sonst still im Future des Zeitplaners.
        try {
            pushen(cardId);
        } catch (RuntimeException e) {
            log.error("[WALLET-KARTE] karte={} Push-Lauf abgebrochen", cardId, e);
        }
    }

    private void pushen(String cardId) {
        if (!apns.aktiv()) {
            log.warn("[WALLET-KARTE] karte={} APNs aus - kein Push, updatedAt ist schon oben", cardId);
            return;
        }
        // Erst jetzt laden: in den 10 Minuten koennen iPhones dazugekommen sein.
        List<String> serials = deviceRepo.findSerialsFuerKarte(cardId);
        int gesendet = 0, ausgelassen = 0, fehler = 0, gepusht = 0;
        try {
            for (String serial : serials) {
                if (diagnose.pushesHeute(serial) >= MAX_PUSHES_HEUTE) {
                    ausgelassen++;
                    continue;
                }
                if (gepusht > 0 && gepusht % BATCH == 0) schlaefer.schlafe(PAUSE_MS);
                gepusht++;
                try {
                    ApnsPushService.PushErgebnis p = apns.pushAnGeraete(serial, true);
                    gesendet += p.gesendet();
                    fehler += p.fehler();
                } catch (ApnsPushService.SchluesselFehler e) {
                    // Gilt fuer jede weitere Karte genauso - aufhoeren.
                    fehler++;
                    log.error("[WALLET-KARTE] karte={} APNs-Schluessel fehlerhaft: {}", cardId, e.getMessage());
                    break;
                } catch (RuntimeException e) {
                    fehler++;
                    log.warn("[WALLET-KARTE] karte={} serial={} fehler={}", cardId, serial, e.getMessage());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            log.info("[WALLET-KARTE] PUSH-ENDE karte={} kundenkarten={} gesendet={} ausgelassenLimit={} fehler={}",
                    cardId, serials.size(), gesendet, ausgelassen, fehler);
        }
    }

    /** Server faehrt herunter: wartende Laeufe verwerfen (updatedAt ist schon oben). */
    @jakarta.annotation.PreDestroy
    void herunterfahren() {
        if (eigenerThread != null) eigenerThread.shutdownNow();
    }
}
