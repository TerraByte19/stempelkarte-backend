package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.AgbService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * AGB-Zustimmung. Das Akzeptieren liegt unter /api/shop/** und ist damit nur
 * fuer ROLE_SHOP (Inhaber) offen, nicht fuer Filial-Logins, Scanner oder die
 * API. Den Stand liefert zusaetzlich GET /api/shop/me unter "agb".
 */
@Tag(name = "AGB", description = "Zustimmung des Ladens zu den AGB")
@RestController
public class AgbController {

    private final AgbService agb;
    private final JwtService jwt;

    public AgbController(AgbService agb, JwtService jwt) {
        this.agb = agb;
        this.jwt = jwt;
    }

    public record ZustimmungRequest(String version) {}

    @Operation(summary = "AGB-Stand des eigenen Ladens")
    @GetMapping("/api/shop/agb")
    public AgbService.Stand stand(Authentication auth) {
        return agb.stand(shop(auth));
    }

    @Operation(summary = "Der Inhaber stimmt der aktuellen AGB-Fassung zu",
            description = "version = die Fassung, die der Dialog gezeigt hat. 409, wenn die "
                    + "Pflicht aus ist, die Fassung nicht mehr aktuell ist oder der "
                    + "Support-Zugang des Betreibers zustimmen will.")
    @PostMapping("/api/shop/agb")
    public AgbService.Stand akzeptieren(@RequestBody ZustimmungRequest req,
                                        Authentication auth, HttpServletRequest request) {
        // Der Betreiber darf nicht im Namen des Ladens zustimmen. Bewusst 409
        // und nicht 403: auf 403 meldet das Frontend ab.
        if (istSupport(request)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Im Support-Zugang kann den AGB nicht zugestimmt werden. Das macht der Laden selbst.");
        }
        Shop shop = shop(auth);
        return agb.akzeptieren(shop.getId(), req == null ? null : req.version(), shop.getEmail());
    }

    @Operation(summary = "Ob die AGB in Kraft sind (Seite /agb und Footer)")
    @GetMapping("/api/public/agb")
    public AgbService.Oeffentlich oeffentlich() {
        return agb.oeffentlich();
    }

    private static Shop shop(Authentication auth) {
        return ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
    }

    private boolean istSupport(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        return header != null && header.startsWith("Bearer ")
                && jwt.isSupport(header.substring(7).trim());
    }
}
