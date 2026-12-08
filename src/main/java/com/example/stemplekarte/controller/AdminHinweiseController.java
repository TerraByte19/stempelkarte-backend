package com.example.stemplekarte.controller;

import com.example.stemplekarte.service.BetreiberHinweisService;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Admin: Zahlungs-Hinweise an den Betreiber (BetreiberHinweisService).
 *
 * <p>Liegt unter /api/admin und ist damit ueber SecurityConfig nur mit
 * Admin-Token erreichbar (hasRole("ADMIN")).
 */
// KEIN @CrossOrigin hier — CORS läuft global über SecurityConfig
@Tag(name = "Admin", description = "Admin-Endpoints")
@RestController
@RequestMapping("/api/admin/hinweise")
public class AdminHinweiseController {

    private final BetreiberHinweisService dienst;

    public AdminHinweiseController(BetreiberHinweisService dienst) {
        this.dienst = dienst;
    }

    /** Die neuesten 100 (neueste zuerst) und die Anzahl aller ungelesenen. */
    @GetMapping
    public Map<String, Object> liste() {
        List<Map<String, Object>> liste = dienst.letzte().stream().map(h -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", h.getId());
            m.put("erstelltAm", h.getErstelltAm().toString());
            m.put("art", h.getArt());
            m.put("shopId", h.getShopId());
            m.put("shopName", h.getShopName());
            m.put("betreff", h.getBetreff());
            m.put("text", h.getText());
            m.put("gelesen", h.isGelesen());
            return m;
        }).toList();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ungelesen", dienst.ungelesen());
        m.put("hinweise", liste);
        return m;
    }

    @PostMapping("/{id}/gelesen")
    public Map<String, Object> gelesen(@PathVariable String id) {
        dienst.gelesen(id);
        return Map.of("ungelesen", dienst.ungelesen());
    }

    @PostMapping("/gelesen")
    public Map<String, Object> alleGelesen() {
        int markiert = dienst.alleGelesen();
        return Map.of("markiert", markiert, "ungelesen", dienst.ungelesen());
    }
}
