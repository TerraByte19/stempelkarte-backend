package com.example.stemplekarte.controller;

import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.KundenExportService;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

/**
 * CSV-Export der Kundendaten (KundenExportService).
 *
 * <p>Nur der Inhaber: /api/shop/** verlangt ROLE_SHOP (SecurityConfig).
 * Filial-Logins (ROLE_FILIALE) und Scanner-Geraete (ROLE_STAFF) kommen hier
 * nicht hin - sie sollen die Kundendaten der ganzen Kette nicht mitnehmen
 * koennen. Bewusst OHNE TarifPruefung: ein gesperrter Laden darf seine Daten
 * weiter holen.
 */
@RestController
public class KundenExportController {

    private final KundenExportService dienst;

    public KundenExportController(KundenExportService dienst) {
        this.dienst = dienst;
    }

    @Operation(summary = "Kundendaten als CSV",
            description = "Alle Kundenkarten des Ladens (bei einer Kette alle Filialen). UTF-8 mit BOM, "
                    + "Trennzeichen ';'. lang (de, en, tr, ar) gilt nur fuer die Kopfzeile und ja/nein.")
    @GetMapping("/api/shop/kunden/export")
    public ResponseEntity<byte[]> export(@RequestParam(defaultValue = "de") String lang, Authentication auth) {
        var shop = ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
        KundenExportService.Datei datei = dienst.export(shop, lang);
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(datei.name()).build().toString())
                // Personenbezogene Daten: nicht in Zwischenspeichern liegen lassen.
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(datei.inhalt());
    }
}
