package com.example.stemplekarte.controller;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.wallet.WalletVorschau;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;

/**
 * "In meinem Wallet testen" (WalletVorschau).
 *
 * POST unter /api/shop/** - nur mit Laden-Login (Rolle SHOP: Inhaber und
 * Support-Zugang des Betreibers). Unterkonten der Filialen (FILIALE) und
 * Kunden kommen nicht heran (SecurityConfig).
 *
 * GET unter /api/public/** ohne Login: das Handy oeffnet den Link aus dem
 * Editor oder dem QR-Code. Er ist zufaellig, gilt zehn Minuten und zeigt nur
 * das Design der Karte mit einem erfundenen Kunden.
 */
@Tag(name = "Wallet-Vorschau", description = "Testkarte mit dem aktuellen Design ins eigene Wallet")
@RestController
public class WalletVorschauController {

    private final WalletVorschau vorschau;

    public WalletVorschauController(WalletVorschau vorschau) {
        this.vorschau = vorschau;
    }

    private static Shop laden(Authentication auth) {
        return ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
    }

    @Operation(summary = "Apple-Testkarte bauen",
            description = "Design aus dem Editor (auch ungespeichert) im Body. Antwort: Link zum .pkpass, "
                    + "10 Minuten gueltig. Hoechstens 5 je Minute und 30 je Stunde und Laden.")
    @PostMapping("/api/shop/cards/{cardId}/wallet-vorschau/apple")
    public WalletVorschau.Link apple(@PathVariable String cardId,
                                    @RequestBody(required = false) WalletVorschau.Design design,
                                    Authentication auth) throws Exception {
        return vorschau.apple(laden(auth), cardId, design, Instant.now());
    }

    /**
     * Sprache der Hinweisseite aus Accept-Language: die erste, die wir
     * haben (de, en, ar, tr), sonst Deutsch. Unsinn im Kopf ergibt Deutsch.
     */
    static String sprache(String acceptLanguage) {
        if (acceptLanguage == null || acceptLanguage.isBlank()) return Texts.STANDARD;
        try {
            for (Locale.LanguageRange r : Locale.LanguageRange.parse(acceptLanguage)) {
                if (r.getWeight() <= 0) continue;
                String l = Texts.gewaehlt(r.getRange().split("-")[0]);
                if (l != null) return l;
            }
        } catch (IllegalArgumentException e) {
            // kaputter Kopf: Standard
        }
        return Texts.STANDARD;
    }

    @Operation(summary = "Google-Testkarte bauen",
            description = "Wie apple, aber eigene Google-Klasse je Karte (nie die des Ladens). "
                    + "Antwort: Link, der zu Google weiterleitet, 10 Minuten gueltig.")
    @PostMapping("/api/shop/cards/{cardId}/wallet-vorschau/google")
    public WalletVorschau.Link google(@PathVariable String cardId,
                                     @RequestBody(required = false) WalletVorschau.Design design,
                                     Authentication auth) {
        return vorschau.google(laden(auth), cardId, design, Instant.now());
    }

    @Operation(summary = "Testkarte abholen (ohne Login)",
            description = "Apple: der .pkpass (application/vnd.apple.pkpass). Google: Weiterleitung "
                    + "zu pay.google.com. Abgelaufen: Hinweisseite (404).")
    @GetMapping(WalletVorschau.PFAD + "{token}")
    public ResponseEntity<?> abholen(@PathVariable String token,
                                     @RequestHeader(value = HttpHeaders.ACCEPT_LANGUAGE, required = false)
                                     String acceptLanguage) {
        var abholung = vorschau.abholen(token, Instant.now()).orElse(null);
        if (abholung == null) {
            String lang = sprache(acceptLanguage);
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .cacheControl(CacheControl.noStore())
                    .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                    .body(HinweisSeite.html(lang, Texts.t(lang, "preview.expired_title"),
                            Texts.t(lang, "preview.expired_text"), null, false, ""));
        }
        if (abholung.googleUrl() != null) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .cacheControl(CacheControl.noStore())
                    .location(java.net.URI.create(abholung.googleUrl()))
                    .build();
        }
        // Wie der echte Pass (CustomerController#applePass): mit diesem Typ
        // oeffnet Safari auf dem iPhone direkt "Zu Apple Wallet hinzufuegen".
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.apple.pkpass"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + abholung.dateiname() + "\"")
                .cacheControl(CacheControl.noStore())
                .body(abholung.pkpass());
    }
}
