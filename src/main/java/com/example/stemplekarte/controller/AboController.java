package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopPayment;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.AdminApiKeyFilter;
import com.example.stemplekarte.service.AboService;
import com.example.stemplekarte.service.TarifPruefung;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Abo: "bezahlt bis" lesen und nach Zahlungseingang verlaengern.
 *
 * <p>Die einzigen beiden Admin-Endpunkte, die ausser dem Admin-Login auch der
 * API-Schluessel der Automatik oeffnet (Header X-Admin-Api-Key, siehe
 * AdminApiKeyFilter und SecurityConfig).
 */
@Tag(name = "Admin", description = "Admin-Endpoints")
@RestController
@RequestMapping("/api/admin")
public class AboController {

    private final AboService abo;
    private final ShopRepository shops;

    public AboController(AboService abo, ShopRepository shops) {
        this.abo = abo;
        this.shops = shops;
    }

    public record ExtendRequest(Integer months, String paymentReference, BigDecimal amount) {}

    @PostMapping("/shops/{shopId}/extend")
    public ResponseEntity<Map<String, Object>> extend(@PathVariable String shopId,
                                                      @RequestBody ExtendRequest req,
                                                      Authentication auth) {
        if (req == null) throw new IllegalArgumentException("Angaben fehlen");
        String quelle = AdminApiKeyFilter.istAutomatik(auth)
                ? ShopPayment.QUELLE_AUTOMATIK : ShopPayment.QUELLE_ADMIN;
        AboService.Ergebnis e = abo.verlaengern(shopId, req.months(), req.paymentReference(), req.amount(), quelle);

        Map<String, Object> out = zeile(e.shop(), AboService.heute(), Instant.now());
        out.put("paidUntilAlt", text(e.vorher()));
        out.put("paidUntilNeu", text(e.nachher()));
        out.put("bereitsGebucht", e.bereitsGebucht());
        out.put("testphaseBeendet", e.testphaseBeendet());
        return ResponseEntity.ok(out);
    }

    @GetMapping("/shops/subscriptions")
    public List<Map<String, Object>> subscriptions() {
        LocalDate heute = AboService.heute();
        Instant jetzt = Instant.now();
        return shops.findAllByOrderBySortOrderAscNameAsc().stream()
                .map(s -> zeile(s, heute, jetzt))
                .toList();
    }

    private static Map<String, Object> zeile(Shop s, LocalDate heute, Instant jetzt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.getId());
        m.put("name", s.getName());
        m.put("email", s.getEmail());
        m.put("tarif", s.getTarif().name());
        m.put("paidUntil", text(s.getPaidUntil()));
        m.put("status", AboService.status(s, heute));
        m.put("ueberfaelligTage", AboService.ueberfaelligTage(s, heute));
        // Zur Einordnung: von Hand gesperrt, Testphase, Ordner im Admin-Panel.
        m.put("gesperrt", !s.isActive());
        m.put("testBis", s.getTestBis() != null ? s.getTestBis().toString() : null);
        m.put("testVorbei", TarifPruefung.testVorbei(s, jetzt));
        m.put("ordner", s.getAdminOrdner());
        // Zahlt der Laden per Stripe, bucht Stripe selbst: nicht von Hand verlaengern.
        m.put("zahlungStatus", s.zahlungStatus());
        m.put("zahlweise", s.getZahlweise());
        return m;
    }

    private static String text(LocalDate d) {
        return d == null ? null : d.toString();
    }
}
