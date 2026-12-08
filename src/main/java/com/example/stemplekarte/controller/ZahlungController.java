package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.Preis;
import com.example.stemplekarte.service.ZahlungService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Zahlung per SEPA-Lastschrift: der Laden wird auf die Seiten von Stripe
 * geschickt. Den Stand liefert GET /api/shop/tarif.
 */
@Tag(name = "Zahlung", description = "SEPA-Lastschrift über Stripe")
@RestController
@RequestMapping("/api/shop/zahlung")
public class ZahlungController {

    private final ZahlungService zahlung;

    public ZahlungController(ZahlungService zahlung) {
        this.zahlung = zahlung;
    }

    public record CheckoutRequest(String zahlweise) {}

    @Operation(summary = "Bezahlseite öffnen",
            description = "zahlweise: MONAT, JAHR oder ZWEI_JAHRE. Antwort: die Adresse der Bezahlseite bei Stripe. "
                    + "Den Preis bestimmt der Server.")
    @PostMapping("/checkout")
    public Map<String, String> checkout(@RequestBody CheckoutRequest req, Authentication auth,
                                        @RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
                                        @RequestHeader(value = HttpHeaders.REFERER, required = false) String referer) {
        Preis.Zahlweise z = req == null ? null : Preis.Zahlweise.von(req.zahlweise());
        if (z == null) throw new IllegalArgumentException("zahlweise muss MONAT, JAHR oder ZWEI_JAHRE sein");
        return Map.of("url", zahlung.checkout(shop(auth), z, zahlung.rueckkehrBasis(origin, referer)));
    }

    @Operation(summary = "Kundenportal öffnen",
            description = "IBAN ändern, Rechnungen ansehen, kündigen. Antwort: die Adresse bei Stripe.")
    @PostMapping("/portal")
    public Map<String, String> portal(Authentication auth,
                                      @RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
                                      @RequestHeader(value = HttpHeaders.REFERER, required = false) String referer) {
        return Map.of("url", zahlung.portal(shop(auth), zahlung.rueckkehrBasis(origin, referer)));
    }

    @Operation(summary = "Rechnungen des Ladens",
            description = "Die letzten Rechnungen von Stripe (höchstens 24, neueste zuerst, ohne Entwürfe). "
                    + "Leer, wenn der Laden keine Zahlung eingerichtet hat. datum ist das Berliner Datum (JJJJ-MM-TT), "
                    + "status wie bei Stripe (paid, open, uncollectible, void).")
    @GetMapping("/rechnungen")
    public List<ZahlungService.Rechnung> rechnungen(Authentication auth) {
        return zahlung.rechnungen(shop(auth));
    }

    private static Shop shop(Authentication auth) {
        return ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
    }
}
