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
import org.springframework.security.core.Authentication;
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
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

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
 *       Schreiben geprueft), vorher genug freier Platz im Temp-Ordner.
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
    public static final Duration HOECHSTDAUER = Duration.ofMinutes(10);
    /** Groesste ZIP. Ein Laden mit 100.000 Kunden und einer Million Scans liegt weit darunter. */
    public static final long MAX_BYTES = 300L * 1024 * 1024;
    /** So viel muss im Temp-Ordner frei bleiben, zusaetzlich zur groessten ZIP. */
    static final long RESERVE_BYTES = 100L * 1024 * 1024;
    private static final int BLOCK = 64 * 1024;

    public static final String ZU_OFT =
            "Du hast deine Daten in der letzten Stunde schon mehrmals heruntergeladen. Bitte versuch es später noch einmal.";
    public static final String BESCHAEFTIGT =
            "Gerade wird schon ein Export erstellt. Bitte warte, bis er fertig ist, und versuch es dann noch einmal.";
    public static final String NICHT_FERTIG =
            "Der Export konnte gerade nicht erstellt werden. Bitte versuch es später noch einmal oder schreib uns an info@stampit-app.de.";
    public static final String KEIN_SUPPORT =
            "Im Support-Zugang lassen sich nicht alle Daten herunterladen. Das macht der Laden selbst.";

    private final DatenExportService dienst;
    private final JwtService jwt;
    private final Drossel fertige = new Drossel(MAX_JE_STUNDE, Duration.ofHours(1));
    private final Drossel versuche = new Drossel(MAX_VERSUCHE_JE_STUNDE, Duration.ofHours(1));
    private final Semaphore plaetze = new Semaphore(MAX_GLEICHZEITIG);
    private final Set<String> laufend = ConcurrentHashMap.newKeySet();

    // Fuer Tests verstellbar.
    Duration hoechstdauer = HOECHSTDAUER;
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
                    + "Nicht fertig geworden: 503. Support-Zugang: 409.")
    @GetMapping("/api/shop/daten/export")
    public void export(Authentication auth,
                       @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String kopf,
                       HttpServletResponse antwort) throws IOException {
        if (kopf != null && kopf.startsWith("Bearer ") && jwt.isSupport(kopf.substring(7).trim())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, KEIN_SUPPORT);
        }
        var shop = ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
        // Zuerst den Laden belegen, dann die Zaehler pruefen: so prueft und
        // zaehlt nie eine zweite Anfrage desselben Ladens zur selben Zeit.
        if (!laufend.add(shop.getId())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, BESCHAEFTIGT);
        }
        Path datei = null;
        try {
            Instant jetzt = Instant.now();
            if (fertige.voll(shop.getId(), jetzt)) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, ZU_OFT);
            }
            // Jeder Start zaehlt, auch wenn er spaeter abbricht.
            if (versuche.voll(shop.getId(), jetzt)) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, ZU_OFT);
            }
            versuche.merke(shop.getId(), jetzt);
            long frist = System.nanoTime() + hoechstdauer.toNanos();

            // Fehler bis hier (auch aus dem Dienst) kommen, bevor ein ZIP-Kopf
            // gesetzt ist: kein reset() noetig, das die CORS-Koepfe mit
            // loeschen wuerde - der Handler schreibt 500 als JSON dazu.
            datei = erstellen(shop, frist);

            antwort.setContentType("application/zip");
            antwort.setContentLengthLong(Files.size(datei));
            antwort.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition.attachment().filename(DatenExportService.dateiname()).build().toString());
            // Personenbezogene Daten: nicht in Zwischenspeichern liegen lassen.
            antwort.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            if (senden(shop.getId(), datei, antwort, frist)) {
                fertige.merke(shop.getId(), Instant.now());
            }
        } finally {
            laufend.remove(shop.getId());
            if (datei != null) {
                try {
                    Files.deleteIfExists(datei);
                } catch (IOException e) {
                    log.error("[EXPORT] Temp-Datei {} liess sich nicht loeschen: {}", datei, e.toString());
                }
            }
        }
    }

    /**
     * Schritt 1: ZIP in eine Temp-Datei. Rueckgabe nur, wenn sie vollstaendig
     * ist; sonst ist die Datei schon geloescht und es kommt 429 oder 503.
     */
    private Path erstellen(Shop shop, long frist) throws IOException {
        Path ordner = tempOrdner != null ? tempOrdner : Path.of(System.getProperty("java.io.tmpdir"));
        long frei = Files.getFileStore(ordner).getUsableSpace();
        if (frei < maxBytes + reserveBytes) {
            log.error("[EXPORT] Laden {}: zu wenig Platz im Temp-Ordner ({} MB frei)", shop.getId(),
                    frei / (1024 * 1024));
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, NICHT_FERTIG);
        }
        if (!plaetze.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, BESCHAEFTIGT);
        }
        Path datei = null;
        boolean fertig = false;
        try {
            datei = Files.createTempFile(ordner, "stampit-export-", ".zip");
            DatenExportService.Ergebnis e;
            try (OutputStream out = new Begrenzt(new BufferedOutputStream(Files.newOutputStream(datei), BLOCK),
                    frist, maxBytes)) {
                e = dienst.schreibe(shop, out);
            }
            if (!e.vollstaendig()) {
                // Zeitlimit oder Groesse (Begrenzt): der Dienst hat die Ursache protokolliert.
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, NICHT_FERTIG);
            }
            fertig = true;
            return datei;
        } finally {
            plaetze.release();
            if (!fertig && datei != null) Files.deleteIfExists(datei);
        }
    }

    /** Schritt 2: Datei in Bloecken senden. true = vollstaendig beim Client. */
    private boolean senden(String shopId, Path datei, HttpServletResponse antwort, long frist) {
        long gesendet = 0;
        try (InputStream in = Files.newInputStream(datei)) {
            OutputStream out = antwort.getOutputStream();
            byte[] puffer = new byte[BLOCK];
            int n;
            while ((n = in.read(puffer)) > 0) {
                if (System.nanoTime() - frist > 0) {
                    log.warn("[EXPORT] Laden {}: Zeitlimit von {} Minuten beim Senden erreicht, nach {} Bytes "
                            + "abgebrochen", shopId, hoechstdauer.toMinutes(), gesendet);
                    return false;
                }
                out.write(puffer, 0, n);
                gesendet += n;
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
