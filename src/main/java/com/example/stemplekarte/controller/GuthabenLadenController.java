package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.GutscheinService;
import com.example.stemplekarte.service.GuthabenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * Guthaben im Dashboard. /api/shop/** ist nur fuer den Inhaber offen
 * (SecurityConfig). Nichts davon haengt am Schalter: wer Guthaben abgibt,
 * muss seine offenen Betraege weiter sehen und verlorene Gutscheine ersetzen
 * koennen.
 *
 * Der Support-Token des Betreibers traegt ebenfalls ROLE_SHOP, darf hier aber
 * nur lesen, und das ohne Kundenkarten-ID: wer einen Gutschein-Code, einen
 * Kartenlink oder den Inhalt des QR-Codes hat, hat das Geld des Kunden.
 */
@Tag(name = "Guthaben (Laden)", description = "Offenes Guthaben, Buchungen, Gutscheine")
@SecurityRequirement(name = "bearerAuth")
@RestController
@RequestMapping("/api/shop/guthaben")
public class GuthabenLadenController {

    private final GuthabenService guthaben;
    private final GutscheinService gutscheine;
    private final JwtService jwt;

    public GuthabenLadenController(GuthabenService guthaben, GutscheinService gutscheine, JwtService jwt) {
        this.guthaben = guthaben;
        this.gutscheine = gutscheine;
        this.jwt = jwt;
    }

    private void nichtSupport(String kopf) {
        if (jwt.isSupportKopf(kopf)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Im Support-Zugang lässt sich Guthaben nur ansehen.");
        }
    }

    private static Shop shop(Authentication auth) {
        return ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
    }

    @Operation(summary = "Offenes Guthaben und dieser Monat",
            description = "offenCents = Karten plus nicht abgeholte Gutscheine, auch abgelaufene.")
    @GetMapping("/uebersicht")
    public GuthabenService.Uebersicht uebersicht(Authentication auth) {
        return guthaben.uebersicht(shop(auth));
    }

    @Operation(summary = "Buchungen, neueste zuerst, 50 je Seite")
    @GetMapping("/buchungen")
    public GuthabenService.BuchungsSeite buchungen(@RequestParam(defaultValue = "0") int seite, Authentication auth) {
        GuthabenService.BuchungsSeite s = guthaben.buchungen(shop(auth), seite);
        return TeamController.support(auth) ? s.fuerSupport() : s;
    }

    @Operation(summary = "Gutscheine, neueste zuerst, 50 je Seite",
            description = "Ohne Name und Nachricht: die sind privat.")
    @GetMapping("/gutscheine")
    public GutscheinService.GutscheinSeite gutscheine(@RequestParam(defaultValue = "0") int seite, Authentication auth) {
        GutscheinService.GutscheinSeite s = gutscheine.liste(shop(auth), seite);
        return TeamController.support(auth) ? s.fuerSupport() : s;
    }

    @Operation(summary = "Neuer Code fuer einen nicht abgeholten Gutschein", description = "Alle alten Links sind danach tot.")
    @PostMapping("/gutscheine/{id}/neuer-code")
    public GutscheinService.Ausgestellt neuerCode(@PathVariable String id, Authentication auth,
                                                  @RequestHeader(value = "Authorization", required = false) String kopf) {
        nichtSupport(kopf);
        return gutscheine.neuerCodeLaden(id, shop(auth));
    }

    @Operation(summary = "Gutschein stornieren",
            description = "Nur solange OFFEN, ohne Zeitgrenze. Noch einmal aufgerufen: dasselbe Ergebnis. "
                    + "Schon abgeholt: 409, code = Status.")
    @PostMapping("/gutscheine/{id}/storno")
    public GutscheinService.Storniert storno(@PathVariable String id, Authentication auth,
                                             @RequestHeader(value = "Authorization", required = false) String kopf) {
        nichtSupport(kopf);
        return gutscheine.stornierenLaden(id, shop(auth));
    }

    @Operation(summary = "Kartenseite zu einem eingeloesten Gutschein",
            description = "Fuer Kunden, deren Karte nach dem Einloesen nicht mehr auffindbar ist.")
    @PostMapping("/gutscheine/{id}/kartenlink")
    public Map<String, String> kartenlink(@PathVariable String id, Authentication auth,
                                          @RequestHeader(value = "Authorization", required = false) String kopf) {
        nichtSupport(kopf);
        return Map.of("url", gutscheine.kartenlink(id, shop(auth)));
    }
}
