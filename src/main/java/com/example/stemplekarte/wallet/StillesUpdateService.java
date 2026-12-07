package com.example.stemplekarte.wallet;

import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.WalletGrabsteinRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Stilles Update fuer Apple-Wallet-Paesse: jedes iPhone holt seinen Pass neu,
 * ohne dass beim Kunden etwas aufpoppt.
 *
 * Wozu: der Pass traegt webServiceURL = baseUrl + "/wallet/". Zieht das
 * Backend auf eine neue Domain um (APP_BASE_URL), bekommen bestehende Paesse
 * die neue Adresse erst, wenn das iPhone den Pass neu laedt. Dieser Dienst
 * stoesst genau das an.
 *
 * Je Karte zwei Schritte, in dieser Reihenfolge:
 *  1. updatedAt anheben (CustomerCardRepository#passStillAuffrischen) und
 *     committen. Sonst meldet passesUpdatedSince die Karte nicht als
 *     geaendert und der Pass-Cache liefert den alten Pass.
 *  2. Push mit leerem Payload an alle registrierten Geraete.
 *
 * Was NICHT passiert: kein Stempel, keine Punkte, kein Nachrichtentext, kein
 * Eintrag bei kampagneAm/winbackSentAt - das Nachrichtenlimit (1 pro Tag,
 * KampagnenService#heuteSchon) bleibt unberuehrt. Der neue Pass hat
 * dieselben Feldwerte wie der alte, also zeigt iOS auch kein changeMessage.
 *
 * Massenlauf: eigener Hintergrund-Thread, gedrosselt (Batches mit Pause), nie
 * zwei Laeufe gleichzeitig. Gedrosselt wird weniger wegen APNs (das verkraftet
 * viel) als wegen der Rueckwelle: jedes iPhone holt danach seinen Pass, und
 * ein Pass-Bau kostet ~1-3 s CPU auf dem Server.
 */
@Service
public class StillesUpdateService {

    private static final Logger log = LoggerFactory.getLogger(StillesUpdateService.class);

    // Konservativ: 10 Karten, dann 30 s Pause -> 20 Karten/Minute.
    public static final int BATCH_STANDARD = 10;
    public static final long PAUSE_STANDARD_MS = 30_000L;
    public static final int BATCH_MAX = 200;
    public static final long PAUSE_MIN_MS = 5_000L;
    public static final long PAUSE_MAX_MS = 10 * 60_000L;
    /** Die Pause wird in Stuecken geschlafen, damit Abbrechen sofort greift. */
    static final long PAUSE_STUECK_MS = 250L;

    /** Fuer Tests austauschbar: die Pause zwischen zwei Batches. */
    interface Schlaefer { void schlafe(long ms) throws InterruptedException; }

    public static class LaeuftSchon extends RuntimeException {
        LaeuftSchon(String laufId) { super("Es laeuft schon ein stilles Update (lauf " + laufId + ")"); }
    }

    public static class ApnsAus extends RuntimeException {
        ApnsAus() { super("APNs ist deaktiviert (APNS_ENABLED) - es wuerde kein Push rausgehen"); }
        ApnsAus(String grund) { super(grund); }
    }

    public enum Zustand { LAEUFT, FERTIG, ABGEBROCHEN, FEHLER }

    public record Einzel(String serial, boolean karteGefunden, boolean aufgefrischt,
                         int geraete, int gesendet, int fehler, int unregistered) {}

    /** Ein Massenlauf. Zaehler werden vom Lauf-Thread geschrieben und vom Status-Aufruf gelesen. */
    public static final class Lauf {
        final String id = UUID.randomUUID().toString().substring(0, 8);
        final Instant gestartet = Instant.now();
        volatile int karten;
        volatile long registrierungen;
        final int batchGroesse;
        final long pauseMs;
        final AtomicInteger kartenFertig = new AtomicInteger();
        final AtomicInteger aufgefrischt = new AtomicInteger();
        final AtomicInteger ohneKarte = new AtomicInteger();
        final AtomicInteger entwertet = new AtomicInteger();
        final AtomicInteger gesendet = new AtomicInteger();
        final AtomicInteger fehler = new AtomicInteger();
        final AtomicInteger unregistered = new AtomicInteger();
        volatile Zustand zustand = Zustand.LAEUFT;
        volatile Instant beendet;
        volatile boolean abbruch;

        Lauf(int batchGroesse, long pauseMs) {
            this.batchGroesse = batchGroesse;
            this.pauseMs = pauseMs;
        }

        public String id() { return id; }
        public Zustand zustand() { return zustand; }

        public Map<String, Object> alsMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("laufId", id);
            m.put("zustand", zustand.name());
            m.put("gestartet", gestartet.toString());
            m.put("beendet", beendet != null ? beendet.toString() : null);
            m.put("karten", karten);
            m.put("registrierungen", registrierungen);
            m.put("kartenFertig", kartenFertig.get());
            m.put("aufgefrischt", aufgefrischt.get());
            m.put("ohneKarte", ohneKarte.get());
            m.put("entwertet", entwertet.get());
            m.put("gesendet", gesendet.get());
            m.put("fehler", fehler.get());
            m.put("unregistered", unregistered.get());
            m.put("batchGroesse", batchGroesse);
            m.put("pauseMs", pauseMs);
            return m;
        }
    }

    private final AppleDeviceRepository deviceRepo;
    private final CustomerCardRepository customerCardRepo;
    private final ApnsPushService apns;
    private final Executor executor;
    private volatile boolean heruntergefahren;
    private final Schlaefer schlaefer;

    // Grabsteine geloeschter Karten (WalletEntwertung). Optional, damit die
    // Tests, die den Dienst von Hand bauen, bleiben, wie sie sind.
    @Autowired(required = false)
    private WalletGrabsteinRepository grabsteine;

    void grabsteine(WalletGrabsteinRepository g) { this.grabsteine = g; }

    private final AtomicReference<Lauf> laufend = new AtomicReference<>();
    private volatile Lauf letzter;

    @Autowired
    public StillesUpdateService(AppleDeviceRepository deviceRepo,
                                CustomerCardRepository customerCardRepo,
                                ApnsPushService apns) {
        this(deviceRepo, customerCardRepo, apns,
                Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "wallet-stilles-update");
                    t.setDaemon(true);
                    return t;
                }),
                Thread::sleep);
    }

    StillesUpdateService(AppleDeviceRepository deviceRepo,
                         CustomerCardRepository customerCardRepo,
                         ApnsPushService apns, Executor executor, Schlaefer schlaefer) {
        this.deviceRepo = deviceRepo;
        this.customerCardRepo = customerCardRepo;
        this.apns = apns;
        this.executor = executor;
        this.schlaefer = schlaefer;
    }

    // ── Einzelkarte ─────────────────────────────────────────────────────

    /** Stilles Update fuer genau eine Karte, synchron. Zum Testen mit der eigenen Karte. */
    public Einzel einzel(String serial) {
        if (!apns.aktiv()) throw new ApnsAus();
        boolean gefunden = customerCardRepo.existsById(serial);
        if (!gefunden) {
            log.warn("[WALLET-STILL] EINZEL serial={} -> Karte unbekannt, nichts gesendet", serial);
            return new Einzel(serial, false, false, 0, 0, 0, 0);
        }
        boolean aufgefrischt = customerCardRepo.passStillAuffrischen(serial, Instant.now()) > 0;
        // Nicht leise: bei der Einzelkarte will man jede Zeile sehen.
        ApnsPushService.PushErgebnis p = apns.pushAnGeraete(serial, false);
        log.info("[WALLET-STILL] EINZEL serial={} aufgefrischt={} geraete={} gesendet={} fehler={} unregistered={}",
                serial, aufgefrischt, p.geraete(), p.gesendet(), p.fehler(), p.unregistered());
        return new Einzel(serial, true, aufgefrischt, p.geraete(), p.gesendet(), p.fehler(), p.unregistered());
    }

    // ── Alle Karten ─────────────────────────────────────────────────────

    /** Nur zaehlen: wie viele Karten/Registrierungen ein Lauf treffen wuerde. Aendert nichts. */
    public Map<String, Object> trockenlauf(int batchGroesse, long pauseMs) {
        int batch = batch(batchGroesse);
        long pause = pause(pauseMs);
        int karten = deviceRepo.findAlleSerials().size();
        long registrierungen = deviceRepo.count();
        long batches = karten == 0 ? 0 : (karten + batch - 1) / batch;
        long dauerSek = Math.max(0, batches - 1) * pause / 1000;
        log.info("[WALLET-STILL] TROCKENLAUF karten={} registrierungen={} batch={} pauseMs={} geschaetztSek={}",
                karten, registrierungen, batch, pause, dauerSek);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("trockenlauf", true);
        m.put("karten", karten);
        m.put("registrierungen", registrierungen);
        m.put("batchGroesse", batch);
        m.put("pauseMs", pause);
        m.put("geschaetzteDauerSek", dauerSek);
        m.put("apnsAktiv", apns.aktiv());
        m.put("laeuftGerade", laufend.get() != null);
        return m;
    }

    /**
     * Startet den Massenlauf im Hintergrund und kehrt sofort zurueck.
     *
     * @throws LaeuftSchon wenn schon ein Lauf aktiv ist
     * @throws ApnsAus     wenn APNs abgeschaltet ist
     */
    public Lauf starte(int batchGroesse, long pauseMs) {
        if (!apns.aktiv()) throw new ApnsAus();
        if (heruntergefahren) throw new ApnsAus("Server faehrt herunter");
        int batch = batch(batchGroesse);
        long pause = pause(pauseMs);
        // Den Lauf zuerst eintragen, noch ohne Zahlen: zwei gleichzeitige
        // Starts duerfen nicht beide die Liste laden und loslaufen. Dasselbe
        // Objekt laeuft danach weiter - ein Abbrechen in dieser Phase geht
        // also nicht verloren.
        Lauf lauf = new Lauf(batch, pause);
        if (!laufend.compareAndSet(null, lauf)) {
            Lauf anderer = laufend.get();
            throw new LaeuftSchon(anderer != null ? anderer.id : "?");
        }
        List<String> serials;
        try {
            // Schluessel einmal vorab pruefen: ein kaputter APNs-Schluessel
            // soll den Start verhindern, nicht hunderte Karten lang scheitern.
            try {
                apns.pruefeSchluessel();
            } catch (ApnsPushService.SchluesselFehler e) {
                throw new ApnsAus(e.getMessage());
            }
            serials = deviceRepo.findAlleSerials();
            lauf.karten = serials.size();
            lauf.registrierungen = deviceRepo.count();
        } catch (RuntimeException e) {
            laufend.set(null);
            throw e;
        }
        letzter = lauf;
        log.info("[WALLET-STILL] LAUF-START lauf={} karten={} registrierungen={} batch={} pauseMs={}",
                lauf.id, lauf.karten, lauf.registrierungen, batch, pause);
        try {
            executor.execute(() -> ausfuehren(lauf, serials));
        } catch (RuntimeException e) {
            lauf.zustand = Zustand.FEHLER;
            lauf.beendet = Instant.now();
            laufend.set(null);
            throw e;
        }
        return lauf;
    }

    /** Laufender oder letzter Lauf; leer, wenn seit dem Start keiner lief. */
    public Map<String, Object> status() {
        Lauf l = letzter;
        if (l == null) return Map.of("zustand", "KEIN_LAUF");
        return l.alsMap();
    }

    /**
     * Stoppt den laufenden Lauf: eine Pause endet sofort, eine gerade
     * laufende Karte wird noch fertig (hoechstens ein APNs-Aufruf, 15 s).
     */
    public boolean abbrechen() {
        Lauf l = laufend.get();
        if (l == null) return false;
        l.abbruch = true;
        return true;
    }

    /** Server faehrt herunter: Lauf stoppen und den Thread nicht haengen lassen. */
    @jakarta.annotation.PreDestroy
    void herunterfahren() {
        heruntergefahren = true;
        Lauf l = laufend.get();
        if (l != null) l.abbruch = true;
        if (executor instanceof java.util.concurrent.ExecutorService es) es.shutdownNow();
    }

    void ausfuehren(Lauf lauf, List<String> serials) {
        try {
            for (int i = 0; i < serials.size(); i++) {
                if (i > 0 && i % lauf.batchGroesse == 0) {
                    pause(lauf);
                }
                if (lauf.abbruch) {
                    lauf.zustand = Zustand.ABGEBROCHEN;
                    break;
                }
                eineKarte(lauf, serials.get(i));
                lauf.kartenFertig.incrementAndGet();
            }
            if (lauf.zustand == Zustand.LAEUFT) lauf.zustand = Zustand.FERTIG;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            lauf.zustand = Zustand.ABGEBROCHEN;
        } catch (ApnsPushService.SchluesselFehler e) {
            // Gilt fuer jede weitere Karte genauso - sofort aufhoeren, EINE Zeile.
            lauf.zustand = Zustand.FEHLER;
            log.error("[WALLET-STILL] LAUF-FEHLER lauf={} grund={}", lauf.id, e.getMessage());
        } catch (RuntimeException e) {
            lauf.zustand = Zustand.FEHLER;
            log.error("[WALLET-STILL] LAUF-FEHLER lauf={}", lauf.id, e);
        } finally {
            lauf.beendet = Instant.now();
            laufend.set(null);
            // Die eine Zeile, die den Lauf im Log zusammenfasst.
            log.info("[WALLET-STILL] LAUF-ENDE lauf={} zustand={} karten={} fertig={} aufgefrischt={} "
                            + "ohneKarte={} entwertet={} gesendet={} fehler={} unregistered={} dauerSek={}",
                    lauf.id, lauf.zustand, lauf.karten, lauf.kartenFertig.get(), lauf.aufgefrischt.get(),
                    lauf.ohneKarte.get(), lauf.entwertet.get(), lauf.gesendet.get(), lauf.fehler.get(), lauf.unregistered.get(),
                    Duration.between(lauf.gestartet, lauf.beendet).toSeconds());
        }
    }

    /** Schlaeft die Pause in kleinen Stuecken und hoert beim Abbruch sofort auf. */
    private void pause(Lauf lauf) throws InterruptedException {
        long rest = lauf.pauseMs;
        while (rest > 0 && !lauf.abbruch) {
            long stueck = Math.min(PAUSE_STUECK_MS, rest);
            schlaefer.schlafe(stueck);
            rest -= stueck;
        }
    }

    private void eineKarte(Lauf lauf, String serial) {
        try {
            if (customerCardRepo.passStillAuffrischen(serial, Instant.now()) > 0) {
                lauf.aufgefrischt.incrementAndGet();
            } else if (!customerCardRepo.existsById(serial)) {
                if (grabsteine != null && grabsteine.existsById(serial)) {
                    // Geloeschte Karte MIT Grabstein: auch pushen. Das iPhone holt
                    // dann den ungueltigen Pass (Poll-Liste meldet den Grabstein,
                    // solange es ihn noch nicht abgeholt hat). So heilt ein stiller
                    // Lauf einen Neustart mitten in der gedrosselten Push-Schlange
                    // nach einer Loeschung (WalletEntwertung#versende).
                    lauf.entwertet.incrementAndGet();
                } else {
                    // Weder Karte noch Grabstein: kein Push, das iPhone bekaeme
                    // beim Abruf ohnehin nur eine Ablehnung.
                    lauf.ohneKarte.incrementAndGet();
                    return;
                }
            }
            ApnsPushService.PushErgebnis p = apns.pushAnGeraete(serial, true);
            lauf.gesendet.addAndGet(p.gesendet());
            lauf.fehler.addAndGet(p.fehler());
            lauf.unregistered.addAndGet(p.unregistered());
        } catch (ApnsPushService.SchluesselFehler e) {
            throw e;
        } catch (RuntimeException e) {
            // Eine kaputte Karte haelt den Lauf nicht auf.
            lauf.fehler.incrementAndGet();
            log.warn("[WALLET-STILL] KARTE-FEHLER lauf={} serial={} grund={}", lauf.id, serial, e.getMessage());
        }
    }

    static int batch(int wunsch) {
        if (wunsch <= 0) return BATCH_STANDARD;
        return Math.min(wunsch, BATCH_MAX);
    }

    static long pause(long wunsch) {
        return Math.max(PAUSE_MIN_MS, Math.min(wunsch, PAUSE_MAX_MS));
    }
}
