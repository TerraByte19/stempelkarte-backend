package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.LadenMitteilung;
import com.example.stemplekarte.service.LadenMitteilungService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin: Mitteilungen an die Laeden (Wartung, Info) anlegen, auflisten,
 * loeschen. Liegt unter /api/admin und ist damit ueber SecurityConfig nur
 * mit Admin-Token erreichbar (hasRole("ADMIN")) - nur der Betreiber
 * schreibt, die Laeden lesen ueber /api/shop/mitteilungen.
 */
// KEIN @CrossOrigin hier - CORS laeuft global ueber SecurityConfig
@Tag(name = "Admin", description = "Admin-Endpoints")
@RestController
@RequestMapping("/api/admin/mitteilungen")
public class AdminMitteilungenController {

    private final LadenMitteilungService dienst;

    public AdminMitteilungenController(LadenMitteilungService dienst) {
        this.dienst = dienst;
    }

    /** shopId leer = an alle Laeden. von leer = sofort. Zeiten als ISO-Instant ("2026-12-10T21:00:00Z"). */
    public record AnlegenRequest(String text, String art, Instant von, Instant bis, String shopId) {}

    @Operation(summary = "Mitteilungen an die Laeden", description = "Die neuesten 200, juengster Beginn zuerst.")
    @GetMapping
    public Map<String, Object> liste() {
        Instant jetzt = Instant.now();
        List<Map<String, Object>> liste = dienst.liste().stream().map(m -> eintrag(m, jetzt)).toList();
        return Map.of("mitteilungen", liste, "textMax", LadenMitteilung.TEXT_MAX);
    }

    @Operation(summary = "Mitteilung anlegen", description = "Fuer alle Laeden oder einen (shopId). Art WARTUNG oder INFO.")
    @PostMapping
    public Map<String, Object> anlegen(@RequestBody AnlegenRequest req) {
        LadenMitteilung m = dienst.anlegen(req.text(), req.art(), req.von(), req.bis(), req.shopId());
        return eintrag(m, Instant.now());
    }

    @Operation(summary = "Mitteilung loeschen", description = "Verschwindet sofort aus allen Dashboards.")
    @DeleteMapping("/{id}")
    public Map<String, Object> loeschen(@PathVariable String id) {
        dienst.loeschen(id);
        return Map.of("geloescht", id);
    }

    private static Map<String, Object> eintrag(LadenMitteilung m, Instant jetzt) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("id", m.getId());
        e.put("art", m.getArt());
        e.put("text", m.getText());
        e.put("sichtbarVon", m.getSichtbarVon().toString());
        e.put("sichtbarBis", m.getSichtbarBis().toString());
        e.put("shopId", m.getShopId());
        e.put("shopName", m.getShopName());
        e.put("erstelltAm", m.getErstelltAm().toString());
        e.put("aktiv", m.sichtbar(jetzt));
        return e;
    }
}
