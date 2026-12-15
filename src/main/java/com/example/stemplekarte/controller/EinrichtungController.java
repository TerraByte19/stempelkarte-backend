package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.EinrichtungService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Einrichtungs-Assistent nach der Selbst-Anmeldung (EinrichtungService).
 * Nur der Inhaber (Rolle SHOP, /api/shop/**).
 *
 * <p>Aendern geht nur, solange der Assistent offen ist (selbst angemeldet,
 * noch nicht fertig) - sonst 409, siehe EinrichtungService. Vorher konnte
 * jeder Laden, auch einer vom Admin, per PUT /karte jederzeit eine
 * Branchen-Vorlage ueber seine laufende Karte legen.
 *
 * <p>Der Support-Zugang des Betreibers darf schauen, aber weder Vorlagen
 * anwenden noch den Assistenten abschliessen: das entscheidet der Laden
 * selbst. Bewusst 409 wie bei den AGB, nicht 403 - auf 403 meldet das
 * Frontend ab.
 */
@Tag(name = "Einrichtung", description = "Assistent nach der Selbst-Anmeldung")
@RestController
@RequestMapping("/api/shop/me/einrichtung")
public class EinrichtungController {

    private final EinrichtungService service;
    private final JwtService jwt;

    public EinrichtungController(EinrichtungService service, JwtService jwt) {
        this.service = service;
        this.jwt = jwt;
    }

    // inhaber: Vor- und Nachname fuer den AVV. Optional, damit eine aeltere
    // App (ohne das Feld) den Schritt weiter speichern kann; das Frontend
    // verlangt es.
    public record AdresseRequest(String strasse, String plz, String ort, String inhaber) {}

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

    @Operation(summary = "Schritt 1: Inhaber und Adresse speichern und Standort suchen",
            description = "inhaber ist optional (aeltere App), das Frontend verlangt ihn.")
    @PutMapping("/adresse")
    public Map<String, Object> adresse(@RequestBody AdresseRequest req, Authentication auth) {
        EinrichtungService.AdressErgebnis e = service.adresse(laden(auth).getId(),
                req.strasse(), req.plz(), req.ort(), req.inhaber(), Instant.now());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("adresse", e.adresse());
        m.put("inhaber", e.inhaber());
        m.put("standortGefunden", e.standortGefunden());
        m.put("anzeige", e.anzeige());
        return m;
    }

    @Operation(summary = "Schritte 2 bis 6: Karte aus Vorlage anlegen oder aendern")
    @PutMapping("/karte")
    public Map<String, Object> karte(@RequestBody KarteRequest req, Authentication auth,
                                     HttpServletRequest request) {
        keinSupport(request, "Im Support-Zugang kann keine Vorlage angewendet werden. Das macht der Laden selbst.");
        return service.karte(laden(auth).getId(), new EinrichtungService.KartenWunsch(
                req.branche(), req.rewardThreshold(), req.rewardText(),
                req.colorBackground(), req.colorForeground(), req.colorLabel(), req.logoUebernehmen()));
    }

    @Operation(summary = "Assistent abschliessen (auch ueberspringen), legt eine fehlende Karte an")
    @PostMapping("/fertig")
    public Map<String, Object> fertig(Authentication auth, HttpServletRequest request) {
        keinSupport(request, "Im Support-Zugang kann der Assistent nicht abgeschlossen werden. Das macht der Laden selbst.");
        service.fertig(laden(auth).getId(), Instant.now());
        return Map.of("ok", true);
    }

    private void keinSupport(HttpServletRequest request, String text) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ") && jwt.isSupport(header.substring(7).trim())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, text);
        }
    }
}
