package com.example.stemplekarte.controller;

import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.DatenExportService;
import com.example.stemplekarte.service.Drossel;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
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
 * <p>Schutz der Datenbank (429 mit eigenem Text):
 * <ul>
 *   <li>Ein Export haelt seine Datenbank-Verbindung, bis der Client die
 *       letzte Zeile abgeholt hat - bei langsamem Mobilnetz lange. Deshalb
 *       hoechstens 1 laufender Export je Laden und hoechstens
 *       MAX_GLEICHZEITIG insgesamt, ohne Warten (sonst blockierten
 *       wartende Anfragen ihrerseits Threads und Verbindungen).</li>
 *   <li>Hoechstens MAX_JE_STUNDE vollstaendige Exporte je Laden und Stunde.
 *       Abgebrochene Downloads zaehlen nicht: ein Abbruch im Mobilnetz soll
 *       nicht eine Stunde sperren. Gegen Dauerfeuer reicht die Grenze oben.</li>
 * </ul>
 *
 * <p>Synchron in die Antwort geschrieben wie der CSV-Export: ein
 * StreamingResponseBody liefe asynchron und das Async-Zeitlimit koennte
 * einen grossen Export mittendrin abbrechen.
 */
@RestController
public class DatenExportController {

    public static final int MAX_JE_STUNDE = 5;
    /** Gleichzeitig laufende Exporte ueber alle Laeden (Hikari-Pool: Standard 10 Verbindungen). */
    public static final int MAX_GLEICHZEITIG = 2;
    public static final String ZU_OFT =
            "Du hast deine Daten in der letzten Stunde schon mehrmals heruntergeladen. Bitte versuch es später noch einmal.";
    public static final String BESCHAEFTIGT =
            "Gerade wird schon ein Export erstellt. Bitte warte, bis er fertig ist, und versuch es dann noch einmal.";
    public static final String KEIN_SUPPORT =
            "Im Support-Zugang lassen sich nicht alle Daten herunterladen. Das macht der Laden selbst.";

    private final DatenExportService dienst;
    private final JwtService jwt;
    private final Drossel drossel = new Drossel(MAX_JE_STUNDE, Duration.ofHours(1));
    private final Semaphore plaetze = new Semaphore(MAX_GLEICHZEITIG);
    private final Set<String> laufend = ConcurrentHashMap.newKeySet();

    public DatenExportController(DatenExportService dienst, JwtService jwt) {
        this.dienst = dienst;
        this.jwt = jwt;
    }

    @Operation(summary = "Alle Daten des Ladens als ZIP",
            description = "Nur der Inhaber, auch bei Sperre und bis zur Löschung. ZIP mit LIESMICH.txt, "
                    + "laden.json, karten.json und CSV-Dateien (Kunden, Stempel- und Punkteverlauf, Kampagnen, "
                    + "Team, Filialen ...). Höchstens " + MAX_JE_STUNDE + " je Stunde (429). "
                    + "Support-Zugang: 409.")
    @GetMapping("/api/shop/daten/export")
    public void export(Authentication auth,
                       @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String kopf,
                       HttpServletResponse antwort) throws IOException {
        if (kopf != null && kopf.startsWith("Bearer ") && jwt.isSupport(kopf.substring(7).trim())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, KEIN_SUPPORT);
        }
        var shop = ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
        if (drossel.voll(shop.getId(), Instant.now())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, ZU_OFT);
        }
        // Erst den Laden, dann einen der globalen Plaetze; beides ohne Warten.
        if (!laufend.add(shop.getId())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, BESCHAEFTIGT);
        }
        boolean platz = false;
        try {
            platz = plaetze.tryAcquire();
            if (!platz) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, BESCHAEFTIGT);
            antwort.setContentType("application/zip");
            antwort.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition.attachment().filename(DatenExportService.dateiname()).build().toString());
            // Personenbezogene Daten: nicht in Zwischenspeichern liegen lassen.
            antwort.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            DatenExportService.Ergebnis e;
            try {
                e = dienst.schreibe(shop, antwort.getOutputStream());
            } catch (RuntimeException fehler) {
                // Noch nichts gesendet (z. B. Datenbank weg vor der ersten
                // Zeile): ZIP-Koepfe weg, damit der GlobalExceptionHandler ein
                // sauberes 500 als JSON schreibt - nicht etwas, das ueber
                // /error als 403 endet (darauf meldet das Frontend ab).
                if (!antwort.isCommitted()) antwort.reset();
                throw fehler;
            }
            if (e.vollstaendig()) drossel.merke(shop.getId(), Instant.now());
        } finally {
            if (platz) plaetze.release();
            laufend.remove(shop.getId());
        }
    }
}
