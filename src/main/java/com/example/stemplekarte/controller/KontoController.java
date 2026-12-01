package com.example.stemplekarte.controller;

import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.KontoLoeschung;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Map;

/**
 * Konto loeschen. /api/shop/** ist nur fuer ROLE_SHOP offen (SecurityConfig):
 * Mitarbeiter-Geraete und Filialen bekommen dort schon 403. Der
 * Support-Token des Betreibers traegt ebenfalls ROLE_SHOP und wird hier
 * abgewiesen.
 */
@Tag(name = "Konto", description = "Konto des Ladens löschen")
@RestController
@RequestMapping("/api/shop/konto")
public class KontoController {

    private final KontoLoeschung loeschung;
    private final JwtService jwt;

    public KontoController(KontoLoeschung loeschung, JwtService jwt) {
        this.loeschung = loeschung;
        this.jwt = jwt;
    }

    public record LoeschenRequest(String bestaetigung) {}

    @Operation(summary = "Konto löschen",
            description = "Nur der Inhaber. Body {\"bestaetigung\":\"LOESCHEN\"}. Sperrt sofort, kündigt das Abo, "
                    + "löscht nach 30 Tagen endgültig. Antwort: loeschungAm.")
    @PostMapping("/loeschen")
    public Map<String, String> loeschen(@RequestBody(required = false) LoeschenRequest req, Authentication auth,
                                        @RequestHeader(value = "Authorization", required = false) String kopf) {
        if (kopf != null && kopf.startsWith("Bearer ") && jwt.isSupport(kopf.substring(7).trim())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Im Support-Zugang lässt sich kein Konto löschen.");
        }
        if (req == null || !"LOESCHEN".equals(req.bestaetigung())) {
            throw new IllegalArgumentException("Bitte bestätige die Löschung.");
        }
        String shopId = ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop().getId();
        return Map.of("loeschungAm", loeschung.beantragen(shopId, Instant.now()).toString());
    }
}
