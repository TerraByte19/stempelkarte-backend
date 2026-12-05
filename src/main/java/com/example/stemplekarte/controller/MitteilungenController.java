package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.LadenMitteilung;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.LadenMitteilungService;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Mitteilungen des Betreibers im Dashboard des Ladens (Balken oben) und im
 * Bereich der Filial-Logins. Nur lesen; /api/shop/** verlangt ROLE_SHOP,
 * /api/filiale/** ROLE_FILIALE (SecurityConfig). Ohne TarifPruefung: auch
 * ein gesperrter Laden soll eine Wartung mitbekommen. Ob ein Balken
 * weggeklickt wurde, merkt sich das Geraet.
 */
@RestController
public class MitteilungenController {

    private final LadenMitteilungService dienst;

    public MitteilungenController(LadenMitteilungService dienst) {
        this.dienst = dienst;
    }

    @Operation(summary = "Aktuelle Mitteilungen von Stampit",
            description = "An alle Laeden oder an diesen, gerade im Zeitraum. Neueste zuerst. "
                    + "Der Text ist reiner Text (kein HTML) in der Sprache, in der der Betreiber ihn schrieb.")
    @GetMapping("/api/shop/mitteilungen")
    public Map<String, Object> aktuelle(Authentication auth) {
        return antwort(((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop());
    }

    @Operation(summary = "Aktuelle Mitteilungen von Stampit fuer ein Filial-Login",
            description = "Dieselben wie fuer den Laden, zu dem die Filiale gehoert: an alle Laeden oder an "
                    + "diesen. Der Laden kommt aus dem Login, nie aus der Anfrage. Text ist reiner Text.")
    @GetMapping("/api/filiale/mitteilungen")
    public Map<String, Object> fuerFiliale(Authentication auth) {
        return antwort(FilialeController.filiale(auth).shop());
    }

    private Map<String, Object> antwort(Shop shop) {
        List<Map<String, Object>> liste = dienst.sichtbar(shop, Instant.now()).stream()
                .map(MitteilungenController::eintrag).toList();
        return Map.of("mitteilungen", liste);
    }

    private static Map<String, Object> eintrag(LadenMitteilung m) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("id", m.getId());
        e.put("art", m.getArt());
        e.put("text", m.getText());
        e.put("sichtbarVon", m.getSichtbarVon().toString());
        e.put("sichtbarBis", m.getSichtbarBis().toString());
        return e;
    }
}
