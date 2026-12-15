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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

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

    // avvVersion, Inhaber, Anschrift und Sprache sind neu und optional: eine
    // aeltere App schickt nur version (dann zaehlt nur die AGB, AgbService).
    // unternehmer: Haken "als Unternehmer", Pflicht, sobald avvVersion kommt.
    public record ZustimmungRequest(String version, String avvVersion, String inhaber,
                                    String strasse, String plz, String ort, String language,
                                    Boolean unternehmer) {}

    public record AngabenRequest(String inhaber, String strasse, String plz, String ort) {}

    @Operation(summary = "AGB-Stand des eigenen Ladens")
    @GetMapping("/api/shop/agb")
    public AgbService.Stand stand(Authentication auth) {
        return agb.stand(shop(auth));
    }

    @Operation(summary = "Der Inhaber stimmt den aktuellen Fassungen von AGB und AVV zu",
            description = "version/avvVersion = die Fassungen, die der Dialog gezeigt hat. 409, wenn "
                    + "die Pflicht aus ist, eine Fassung nicht mehr aktuell ist oder der "
                    + "Support-Zugang des Betreibers zustimmen will. Fehlen Inhaber oder Anschrift, "
                    + "muessen sie mitkommen (400). Mit avvVersion muss unternehmer=true kommen "
                    + "(Haken \"als Unternehmer\", sonst 400). Ohne avvVersion (aeltere App) zaehlt nur die AGB.")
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
        AgbService.Zustimmung z = req == null ? new AgbService.Zustimmung(null)
                : new AgbService.Zustimmung(req.version(), req.avvVersion(), req.inhaber(),
                        req.strasse(), req.plz(), req.ort(), req.language(), req.unternehmer());
        return agb.akzeptieren(shop.getId(), z, shop.getEmail());
    }

    @Operation(summary = "Inhaber und Anschrift des Ladens aendern (Profil)",
            description = "Beides Pflicht. Die Anschrift ist die im AVV, der Standort fuer das "
                    + "Scannen bleibt, wie er ist. Im Support-Zugang 409: die Angaben im Vertrag "
                    + "macht der Laden selbst.")
    @PutMapping("/api/shop/me/vertragsangaben")
    public Map<String, Object> angaben(@RequestBody AngabenRequest req, Authentication auth,
                                       HttpServletRequest request) {
        if (istSupport(request)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Im Support-Zugang lassen sich die Angaben für den Vertrag nicht ändern. Das macht der Laden selbst.");
        }
        if (req == null) throw new IllegalArgumentException("Bitte trag Inhaber und Anschrift ein.");
        Shop s = agb.angabenSpeichern(shop(auth).getId(), req.inhaber(), req.strasse(), req.plz(), req.ort());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("inhaber", s.getInhaber());
        m.put("adresse", s.getAdresse());
        return m;
    }

    @Operation(summary = "Ob AGB und AVV in Kraft sind, mit Fassungen (Seite /agb und Footer)")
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
