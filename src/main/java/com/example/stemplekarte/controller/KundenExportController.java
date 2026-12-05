package com.example.stemplekarte.controller;

import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.KundenExportService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

/**
 * CSV-Export der Kundendaten (KundenExportService).
 *
 * <p>Nur der Inhaber: /api/shop/** verlangt ROLE_SHOP (SecurityConfig).
 * Filial-Logins (ROLE_FILIALE) und Scanner-Geraete (ROLE_STAFF) kommen hier
 * nicht hin - sie sollen die Kundendaten der ganzen Kette nicht mitnehmen
 * koennen. Bewusst OHNE TarifPruefung: ein gesperrter Laden darf seine Daten
 * weiter holen.
 *
 * <p>Schreibt direkt in die Antwort, Zeile fuer Zeile, statt erst ein
 * byte[] zu bauen. Bewusst synchron und nicht als StreamingResponseBody:
 * der liefe asynchron, und das Async-Zeitlimit des Servers koennte einen
 * grossen Export mittendrin abbrechen. Auf virtuellen Threads kostet das
 * Warten nichts.
 */
@RestController
public class KundenExportController {

    private final KundenExportService dienst;

    public KundenExportController(KundenExportService dienst) {
        this.dienst = dienst;
    }

    @Operation(summary = "Kundendaten als CSV",
            description = "Alle Kundenkarten des Ladens (bei einer Kette alle Filialen, mit Filiale des ersten "
                    + "Besuchs). UTF-8 mit BOM. lang (de, en, tr, ar) waehlt Kopfzeile, ja/nein und Trennzeichen: "
                    + "';' mit Dezimalkomma, bei en ',' mit Dezimalpunkt.")
    @GetMapping("/api/shop/kunden/export")
    public void export(@RequestParam(defaultValue = "de") String lang, Authentication auth,
                       HttpServletResponse antwort) throws IOException {
        var shop = ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
        antwort.setContentType("text/csv;charset=UTF-8");
        antwort.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(KundenExportService.dateiname()).build().toString());
        // Personenbezogene Daten: nicht in Zwischenspeichern liegen lassen.
        antwort.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        dienst.schreibe(shop, lang, antwort.getOutputStream());
    }
}
