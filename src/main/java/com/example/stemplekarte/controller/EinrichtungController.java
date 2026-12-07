package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.EinrichtungService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Einrichtungs-Assistent nach der Selbst-Anmeldung (EinrichtungService).
 * Nur der Inhaber (Rolle SHOP, /api/shop/**). Laeden, die der Admin angelegt
 * hat, duerfen die Endpunkte auch nutzen - sie sehen den Assistenten nur
 * nicht (assistentOffen=false).
 */
@Tag(name = "Einrichtung", description = "Assistent nach der Selbst-Anmeldung")
@RestController
@RequestMapping("/api/shop/me/einrichtung")
public class EinrichtungController {

    private final EinrichtungService service;

    public EinrichtungController(EinrichtungService service) {
        this.service = service;
    }

    public record AdresseRequest(String strasse, String plz, String ort) {}

    public record KarteRequest(String branche, Integer rewardThreshold, String rewardText,
                               String colorBackground, String colorForeground, String colorLabel,
                               Boolean logoUebernehmen) {}

    private static Shop laden(Authentication auth) {
        return ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
    }

    @Operation(summary = "Stand des Assistenten, Karte und Vorlagen je Branche")
    @GetMapping
    public Map<String, Object> stand(Authentication auth) {
        return service.stand(laden(auth).getId());
    }

    @Operation(summary = "Schritt 1: Adresse speichern und Standort suchen")
    @PutMapping("/adresse")
    public Map<String, Object> adresse(@RequestBody AdresseRequest req, Authentication auth) {
        EinrichtungService.AdressErgebnis e = service.adresse(laden(auth).getId(),
                req.strasse(), req.plz(), req.ort(), Instant.now());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("adresse", e.adresse());
        m.put("standortGefunden", e.standortGefunden());
        m.put("anzeige", e.anzeige());
        return m;
    }

    @Operation(summary = "Schritte 2 bis 5: Karte aus Vorlage anlegen oder aendern")
    @PutMapping("/karte")
    public Map<String, Object> karte(@RequestBody KarteRequest req, Authentication auth) {
        return service.karte(laden(auth).getId(), new EinrichtungService.KartenWunsch(
                req.branche(), req.rewardThreshold(), req.rewardText(),
                req.colorBackground(), req.colorForeground(), req.colorLabel(), req.logoUebernehmen()));
    }

    @Operation(summary = "Assistent abschliessen (auch ueberspringen)")
    @PostMapping("/fertig")
    public Map<String, Object> fertig(Authentication auth) {
        service.fertig(laden(auth).getId(), Instant.now());
        return Map.of("ok", true);
    }
}
