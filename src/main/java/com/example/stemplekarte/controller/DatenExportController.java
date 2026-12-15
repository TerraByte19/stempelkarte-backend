package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.DatenExportService;
import com.example.stemplekarte.service.Drossel;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.BufferedOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.DirectoryStream;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;

/**
 * "Alle Daten herunterladen" als ZIP (DatenExportService), fuer den
 * Anbieterwechsel nach dem EU Data Act.
 *
 * <p>Wer darf:
 * <ul>
 *   <li>Inhaber (ROLE_SHOP): ja, bei einer Kette mit allen Filialen. Die
 *       Filialen sind Orte DESSELBEN Ladens, Vertragspartner und
 *       Verantwortlicher ist der Inhaber.</li>
 *   <li>Filial-Login (ROLE_FILIALE), Scanner-Geraet, Schnittstelle: nein,
 *       /api/shop/** verlangt ROLE_SHOP (SecurityConfig). Eine Filiale soll
 *       die Kunden der ganzen Kette nicht mitnehmen koennen.</li>
 *   <li>Support-Zugang des Betreibers: nein (409, nicht 403 - darauf meldet
 *       das Frontend ab). Die ZIP waere eine Kopie aller Kundendaten auf dem
 *       Rechner des Betreibers, ohne dass der Laden das angewiesen hat.
 *       Den Export holt der Laden selbst.</li>
 * </ul>
 *
 * <p>Bewusst OHNE TarifPruefung: auch gesperrt (Testphase vorbei, Zahlung
 * offen) und nach "Konto loeschen" bis zur endgueltigen Loeschung. Nur ein
 * vom Admin deaktivierter Laden (Shop.active = false) kommt nicht hinein,
 * weil er sich gar nicht anmelden kann.
 *
 * <p>Ablauf in zwei Schritten, damit ein langsamer Client weder Datenbank-
 * Verbindung noch Transaktion festhalten kann (Slow-Read):
 * <ol>
 *   <li>Die ZIP entsteht in einer Temp-Datei (Rechte nur fuer den Prozess,
 *       createTempFile). Danach sind Verbindung und Transaktion sofort frei.
 *       Hoechstens MAX_GLEICHZEITIG Laeden gleichzeitig in diesem Schritt,
 *       ohne Warten. Grenzen: HOECHSTDAUER und MAX_BYTES (bei jedem
 *       Schreiben geprueft). Vorher wird Platz vorgemerkt: frei muss
 *       mindestens alles schon Vorgemerkte + MAX_BYTES + Reserve sein. Die
 *       Vormerkung bleibt bis die Datei weg ist, auch beim Senden: das
 *       begrenzt die Platte. Bewusst keine feste Zahl an Dateien - die
 *       Sende-Phase steuert der Client, ein paar langsame Laeden duerften
 *       sonst den Export fuer alle sperren.
 *       Wird die ZIP nicht fertig: 503 mit Text, Datei weg.</li>
 *   <li>Die Datei geht in Bloecken an den Client, mit Content-Length. Die
 *       HOECHSTDAUER gilt ab dem Start fuer alles: wird sie beim Senden
 *       ueberschritten, bricht der Export ab (Protokollzeile). Ein Client,
 *       der gar nicht mehr liest, blockiert ein einzelnes Schreiben
 *       hoechstens bis zum Schreib-Zeitlimit von Tomcat (connectionTimeout,
 *       Standard 60 s) - danach IOException. Die Datei wird im finally
 *       geloescht.</li>
 * </ol>
 *
 * <p>Grenzen (429 mit eigenem Text):
 * <ul>
 *   <li>Hoechstens 1 laufender Export je Laden (beide Schritte).</li>
 *   <li>Hoechstens MAX_VERSUCHE_JE_STUNDE Starts je Laden, gezaehlt VOR dem
 *       Erstellen - auch absichtlich abgebrochene. Sonst liesse sich die
 *       Grenze unten durch Abbrechen umgehen, und jeder Start liest alle
 *       Tabellen.</li>
 *   <li>Hoechstens MAX_JE_STUNDE vollstaendig ausgelieferte Exporte je
 *       Laden. Ein Abbruch im Mobilnetz verbraucht davon nichts.</li>
 * </ul>
 *
 * <p>Synchron, kein StreamingResponseBody: der liefe asynchron mit dem
 * Async-Zeitlimit des Servers.
 */
@RestController
public class DatenExportController {

    private static final Logger log = LoggerFactory.getLogger(DatenExportController.class);

    public static final int MAX_JE_STUNDE = 5;
    public static final int MAX_VERSUCHE_JE_STUNDE = 20;
    /** Gleichzeitig erstellte Exporte ueber alle Laeden (Hikari-Pool: Standard 10 Verbindungen). */
    public static final int MAX_GLEICHZEITIG = 2;
    /**
     * Mindestdurchsatz beim Senden: kommen in einem Fenster von
     * MIN_FENSTER weniger als MIN_BYTES_JE_FENSTER beim Client an, bricht der
     * Export ab. Haelt Slow-Reader davon ab, Datei und Vormerkung bis zur
     * HOECHSTDAUER festzuhalten.
     */
    public static final Duration MIN_FENSTER = Duration.ofSeconds(60);
    public static final long MIN_BYTES_JE_FENSTER = 64 * 1024;
    public static final Duration HOECHSTDAUER = Duration.ofMinutes(10);
    /** Groesste ZIP. Ein Laden mit 100.000 Kunden und einer Million Scans liegt weit darunter. */
    public static final long MAX_BYTES = 300L * 1024 * 1024;
    /** So viel muss im Temp-Ordner frei bleiben, zusaetzlich zur groessten ZIP. */
    static final long RESERVE_BYTES = 100L * 1024 * 1024;
    private static final int BLOCK = 64 * 1024;
    /** Kleinere Bloecke beim Senden, damit der Durchsatz fein genug gemessen wird. */
    private static final int SENDE_BLOCK = 16 * 1024;

    public static final String ZU_OFT =
            "Du hast deine Daten in der letzten Stunde schon mehrmals heruntergeladen. Bitte versuch es später noch einmal.";
    public static final String BESCHAEFTIGT =
            "Gerade wird schon ein Export erstellt. Bitte warte, bis er fertig ist, und versuch es dann noch einmal.";
    public static final String NICHT_FERTIG =
            "Der Export konnte gerade nicht erstellt werden. Bitte versuch es später noch einmal oder schreib uns an info@stampit-app.de.";
    /** Maschinenlesbarer Grund neben dem Text, damit das Frontend 429 unterscheiden kann. */
    public static final String GRUND_ZU_OFT = "ZU_OFT";
    public static final String GRUND_BESCHAEFTIGT = "BESCHAEFTIGT";
    public static final String GRUND_NICHT_FERTIG = "NICHT_FERTIG";
    public static final String GRUND_SUPPORT = "SUPPORT";
    static final String PRAEFIX = "stampit-export-";
    public static final String KEIN_SUPPORT =
            "Im Support-Zugang lassen sich nicht alle Daten herunterladen. Das macht der Laden selbst.";

    private final DatenExportService dienst;
    private final JwtService jwt;
    private final Drossel fertige = new Drossel(MAX_JE_STUNDE, Duration.ofHours(1));
    private final Drossel versuche = new Drossel(MAX_VERSUCHE_JE_STUNDE, Duration.ofHours(1));
    private final Semaphore plaetze = new Semaphore(MAX_GLEICHZEITIG);
    private final Set<String> laufend = ConcurrentHashMap.newKeySet();
    /**
     * Bytes, die laufende Exporte fuer sich vorgemerkt haben: im Bau
     * MAX_BYTES, danach die echte Groesse, bis die Datei geloescht ist.
     * Bewusst vorsichtig: fertige Dateien stecken auch schon in
     * getUsableSpace und zaehlen damit doppelt - lieber einmal 503 als eine
     * volle Platte, auf der dann auch anderes scheitert.
     */
    private final AtomicLong reserviert = new AtomicLong();
    private final Object platzSperre = new Object();

    // Fuer Tests verstellbar.
    Duration hoechstdauer = HOECHSTDAUER;
    Duration minFenster = MIN_FENSTER;
    long minBytesJeFenster = MIN_BYTES_JE_FENSTER;
    long maxBytes = MAX_BYTES;
    long reserveBytes = RESERVE_BYTES;
    Path tempOrdner = null;   // null = java.io.tmpdir

    public DatenExportController(DatenExportService dienst, JwtService jwt) {
        this.dienst = dienst;
        this.jwt = jwt;
    }

    @Operation(summary = "Alle Daten des Ladens als ZIP",
            description = "Nur der Inhaber, auch bei Sperre und bis zur Löschung. ZIP mit LIESMICH.txt, "
                    + "laden.json, karten.json und CSV-Dateien (Kunden, Stempel- und Punkteverlauf, Kampagnen, "
                    + "Team, Filialen ...). Höchstens " + MAX_JE_STUNDE + " fertige Exporte und "
                    + MAX_VERSUCHE_JE_STUNDE + " Versuche je Stunde, einer gleichzeitig (429). "
                    + "Nicht fertig geworden: 503. Support-Zugang: 409. Fehler als JSON mit error (Text) "
                    + "und grund (ZU_OFT, BESCHAEFTIGT, NICHT_FERTIG, SUPPORT).")
    @GetMapping("/api/shop/daten/export")
    public void export(Authentication auth,
                       @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String kopf,
                       HttpServletResponse antwort) throws IOException {
        if (kopf != null && kopf.startsWith("Bearer ") && jwt.isSupport(kopf.substring(7).trim())) {
            throw new Abgelehnt(HttpStatus.CONFLICT, KEIN_SUPPORT, GRUND_SUPPORT);
        }
        var shop = ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
        // Zuerst den Laden belegen, dann die Zaehler pruefen: so prueft und
        // zaehlt nie eine zweite Anfrage desselben Ladens zur selben Zeit.
        if (!laufend.add(shop.getId())) {
            throw new Abgelehnt(HttpStatus.TOO_MANY_REQUESTS, BESCHAEFTIGT, GRUND_BESCHAEFTIGT);
        }
        Temp datei = null;
        try {
            Instant jetzt = Instant.now();
            if (fertige.voll(shop.getId(), jetzt)) {
                throw new Abgelehnt(HttpStatus.TOO_MANY_REQUESTS, ZU_OFT, GRUND_ZU_OFT);
            }
            // Gezaehlt wird jeder Start, der wirklich Platz bekommt (in
            // erstellen): "beschaeftigt" und "kein Platz" kosten keinen Versuch.
            if (versuche.voll(shop.getId(), jetzt)) {
                throw new Abgelehnt(HttpStatus.TOO_MANY_REQUESTS, ZU_OFT, GRUND_ZU_OFT);
            }
            long frist = System.nanoTime() + hoechstdauer.toNanos();

            // Fehler bis hier (auch aus dem Dienst) kommen, bevor ein ZIP-Kopf
            // gesetzt ist: kein reset() noetig, das die CORS-Koepfe mit
            // loeschen wuerde - der Handler schreibt 500 als JSON dazu.
            datei = erstellen(shop, frist, jetzt);

            antwort.setContentType("application/zip");
            antwort.setContentLengthLong(datei.bytes);
            antwort.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition.attachment().filename(DatenExportService.dateiname()).build().toString());
            // Personenbezogene Daten: nicht in Zwischenspeichern liegen lassen.
            antwort.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            if (senden(shop.getId(), datei.pfad, antwort, frist)) {
                fertige.merke(shop.getId(), Instant.now());
            }
        } finally {
            if (datei != null) loeschen(datei);
            laufend.remove(shop.getId());
        }
    }

    /** Eine fertige Temp-Datei und die Bytes, die fuer sie vorgemerkt sind. */
    private record Temp(Path pfad, long bytes) {}

    /**
     * Datei loeschen und ihre Vormerkung freigeben. Laesst sie sich nicht
     * loeschen, bleibt sie vorgemerkt - sie liegt ja noch auf der Platte.
     */
    private void loeschen(Temp t) {
        try {
            Files.deleteIfExists(t.pfad());
            reserviert.addAndGet(-t.bytes());
        } catch (IOException e) {
            log.error("[EXPORT] Temp-Datei {} liess sich nicht loeschen: {}", t.pfad(), e.toString());
        }
    }

    /** Abgelehnter Export: Status, Text fuer den Nutzer und ein fester Grund. */
    static final class Abgelehnt extends ResponseStatusException {
        final String grund;

        Abgelehnt(HttpStatus status, String text, String grund) {
            super(status, text);
            this.grund = grund;
        }
    }

    /** Wie GlobalExceptionHandler ("error"), dazu "grund". JSON fest, egal welcher Accept-Kopf. */
    @ExceptionHandler(Abgelehnt.class)
    ResponseEntity<Map<String, String>> abgelehnt(Abgelehnt e) {
        return ResponseEntity.status(e.getStatusCode()).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", e.getReason(), "grund", e.grund));
    }

    /**
     * Temp-Dateien, die ein harter Absturz (kill -9, Speicher voll) liegen
     * gelassen hat: die enthalten Kundendaten. Beim Start und danach alle
     * 15 Minuten. Nur Dateien, die aelter als HOECHSTDAUER + 5 Minuten sind:
     * eine laufende Datei ist nie so alt (sie entsteht nach dem Start, und
     * nach HOECHSTDAUER ist jeder Export beendet), auch nicht die eines
     * zweiten Servers mit demselben Temp-Ordner.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void beimStartAufraeumen() {
        aufraeumen();
    }

    @Scheduled(fixedDelay = 15 * 60_000, initialDelay = 15 * 60_000)
    public void regelmaessigAufraeumen() {
        aufraeumen();
    }

    int aufraeumen() {
        Path ordner = tempOrdner != null ? tempOrdner : Path.of(System.getProperty("java.io.tmpdir"));
        Instant grenze = Instant.now().minus(hoechstdauer).minus(Duration.ofMinutes(5));
        int weg = 0;
        try (DirectoryStream<Path> dateienImOrdner = Files.newDirectoryStream(ordner, PRAEFIX + "*.zip")) {
            for (Path p : dateienImOrdner) {
                try {
                    if (Files.isRegularFile(p) && Files.getLastModifiedTime(p).toInstant().isBefore(grenze)) {
                        Files.deleteIfExists(p);
                        weg++;
                    }
                } catch (IOException e) {
                    log.error("[EXPORT] Alte Temp-Datei {} liess sich nicht loeschen: {}", p, e.toString());
                }
            }
        } catch (IOException e) {
            log.error("[EXPORT] Temp-Ordner {} liess sich nicht lesen: {}", ordner, e.toString());
        }
        if (weg > 0) log.warn("[EXPORT] {} liegen gebliebene Export-Datei(en) geloescht", weg);
        return weg;
    }

    /** Fuer Tests: wie viele Bytes gerade vorgemerkt sind. */
    long reserviertBytes() {
        return reserviert.get();
    }

    /**
     * Schritt 1: ZIP in eine Temp-Datei. Rueckgabe nur, wenn sie vollstaendig
     * ist; sonst ist die Datei schon geloescht und es kommt 429 oder 503.
     */
    private Temp erstellen(Shop shop, long frist, Instant jetzt) throws IOException {
        Path ordner = tempOrdner != null ? tempOrdner : Path.of(System.getProperty("java.io.tmpdir"));
        if (!plaetze.tryAcquire()) {
            throw new Abgelehnt(HttpStatus.TOO_MANY_REQUESTS, BESCHAEFTIGT, GRUND_BESCHAEFTIGT);
        }
        long vorgemerkt = 0;
        Path datei = null;
        boolean fertig = false;
        try {
            // Pruefen und vormerken in einem Schritt: zwei Exporte duerfen
            // nicht beide denselben freien Platz fuer sich zaehlen.
            synchronized (platzSperre) {
                long frei = Files.getFileStore(ordner).getUsableSpace();
                if (frei < reserviert.get() + maxBytes + reserveBytes) {
                    log.error("[EXPORT] Laden {}: zu wenig Platz im Temp-Ordner ({} MB frei, {} MB vorgemerkt)",
                            shop.getId(), frei / (1024 * 1024), reserviert.get() / (1024 * 1024));
                    throw new Abgelehnt(HttpStatus.SERVICE_UNAVAILABLE, NICHT_FERTIG, GRUND_NICHT_FERTIG);
                }
                reserviert.addAndGet(maxBytes);
                vorgemerkt = maxBytes;
            }
            versuche.merke(shop.getId(), jetzt);
            datei = Files.createTempFile(ordner, PRAEFIX, ".zip");
            DatenExportService.Ergebnis e;
            try (OutputStream out = new Begrenzt(new BufferedOutputStream(Files.newOutputStream(datei), BLOCK),
                    frist, maxBytes)) {
                e = dienst.schreibe(shop, out);
            } catch (jakarta.persistence.QueryTimeoutException
                     | org.springframework.dao.QueryTimeoutException t) {
                log.warn("[EXPORT] Laden {}: Abfrage nach {} Minuten abgebrochen ({})", shop.getId(),
                        DatenExportService.ABFRAGE_TIMEOUT.toMinutes(), t.getMessage());
                throw new Abgelehnt(HttpStatus.SERVICE_UNAVAILABLE, NICHT_FERTIG, GRUND_NICHT_FERTIG);
            }
            if (!e.vollstaendig()) {
                // Zeitlimit oder Groesse (Begrenzt): der Dienst hat die Ursache protokolliert.
                throw new Abgelehnt(HttpStatus.SERVICE_UNAVAILABLE, NICHT_FERTIG, GRUND_NICHT_FERTIG);
            }
            // Vormerkung auf die echte Groesse korrigieren.
            long groesse = Files.size(datei);
            reserviert.addAndGet(groesse - vorgemerkt);
            vorgemerkt = groesse;
            fertig = true;
            return new Temp(datei, groesse);
        } finally {
            plaetze.release();
            if (!fertig) {
                if (datei != null) {
                    try {
                        Files.deleteIfExists(datei);
                    } catch (IOException e) {
                        log.error("[EXPORT] Temp-Datei {} liess sich nicht loeschen: {}", datei, e.toString());
                        vorgemerkt = 0;   // liegt noch da: vorgemerkt lassen
                    }
                }
                reserviert.addAndGet(-vorgemerkt);
            }
        }
    }

    /** Schritt 2: Datei in Bloecken senden. true = vollstaendig beim Client. */
    private boolean senden(String shopId, Path datei, HttpServletResponse antwort, long frist) {
        long gesendet = 0;
        try (InputStream in = Files.newInputStream(datei)) {
            OutputStream out = antwort.getOutputStream();
            byte[] puffer = new byte[SENDE_BLOCK];
            long fensterStart = System.nanoTime();
            long imFenster = 0;
            int n;
            while ((n = in.read(puffer)) > 0) {
                if (System.nanoTime() - frist > 0) {
                    log.warn("[EXPORT] Laden {}: Zeitlimit von {} Minuten beim Senden erreicht, nach {} Bytes "
                            + "abgebrochen", shopId, hoechstdauer.toMinutes(), gesendet);
                    return false;
                }
                out.write(puffer, 0, n);
                gesendet += n;
                imFenster += n;
                long jetzt = System.nanoTime();
                if (jetzt - fensterStart >= minFenster.toNanos()) {
                    if (imFenster < minBytesJeFenster) {
                        log.warn("[EXPORT] Laden {}: Client liest zu langsam ({} Bytes in {} s), nach {} Bytes "
                                + "abgebrochen", shopId, imFenster, (jetzt - fensterStart) / 1_000_000_000L, gesendet);
                        return false;
                    }
                    fensterStart = jetzt;
                    imFenster = 0;
                }
            }
            out.flush();
            return true;
        } catch (IOException e) {
            // Tab zu, Netz weg oder Schreib-Zeitlimit von Tomcat. Kein Fehler im
            // Server; nicht weiterwerfen, die Antwort ist schon als ZIP unterwegs.
            log.warn("[EXPORT] Laden {}: Senden nach {} Bytes abgebrochen ({}: {})", shopId, gesendet,
                    e.getClass().getSimpleName(), e.getMessage());
            return false;
        }
    }

    /**
     * Prueft bei jedem Schreiben Frist und Groesse und wirft dann eine
     * IOException - der Dienst behandelt sie wie einen Abbruch.
     */
    static final class Begrenzt extends FilterOutputStream {
        private final long frist;
        private final long max;
        private long geschrieben;

        Begrenzt(OutputStream out, long frist, long max) {
            super(out);
            this.frist = frist;
            this.max = max;
        }

        @Override
        public void write(int b) throws IOException {
            pruefe(1);
            out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            pruefe(len);
            out.write(b, off, len);
        }

        private void pruefe(int len) throws IOException {
            if (System.nanoTime() - frist > 0) throw new IOException("Zeitlimit für den Export erreicht");
            geschrieben += len;
            if (geschrieben > max) throw new IOException("Export größer als " + max + " Bytes");
        }
    }
}
