package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.security.NichtImSupport;
import com.example.stemplekarte.security.SupportSperre;
import com.example.stemplekarte.service.WebhookService;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Webhook des Ladens (Inhaber-Login). Nur mit Freischaltung durch den Admin.
 *
 * Im Support-Zugang nur der Stand, und der ohne Pfad der Adresse: bei Zapier
 * und aehnlichen Diensten IST die Adresse das Geheimnis.
 */
@RestController
@RequestMapping("/api/shop/webhook")
public class WebhookController {

    static final String NUR_ANSEHEN = "Im Support-Zugang lässt sich der Webhook nur ansehen. Das macht der Laden selbst.";

    private final WebhookService dienst;

    public WebhookController(WebhookService dienst) {
        this.dienst = dienst;
    }

    private Shop currentShop(Authentication auth) {
        return ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
    }

    @Operation(summary = "Webhook-Stand", description = "URL, offene und fehlgeschlagene Zustellungen, die letzten 20. Nie das Geheimnis.")
    @GetMapping
    public WebhookService.Stand stand(Authentication auth) {
        WebhookService.Stand s = dienst.stand(currentShop(auth));
        return SupportSperre.istSupport(auth) ? s.fuerSupport() : s;
    }

    public record EinrichtenRequest(String url, Boolean neuesGeheimnis) {}

    @Operation(summary = "Webhook einrichten",
            description = "https-Adresse. Das Geheimnis fuer die Signatur steht nur in dieser Antwort "
                    + "(beim ersten Einrichten oder mit neuesGeheimnis=true).")
    @NichtImSupport(NUR_ANSEHEN)
    @PutMapping
    public WebhookService.Stand einrichten(@RequestBody EinrichtenRequest req, Authentication auth) {
        return dienst.einrichten(currentShop(auth).getId(), req.url(), Boolean.TRUE.equals(req.neuesGeheimnis()));
    }

    @Operation(summary = "Webhook entfernen")
    @NichtImSupport(NUR_ANSEHEN)
    @DeleteMapping
    public WebhookService.Stand entfernen(Authentication auth) {
        return dienst.entfernen(currentShop(auth).getId());
    }

    @Operation(summary = "Test-Ereignis schicken", description = "Landet in der Ausgangstabelle und geht binnen 20 Sekunden raus.")
    @NichtImSupport(NUR_ANSEHEN)
    @PostMapping("/test")
    public WebhookService.Stand teste(Authentication auth) {
        return dienst.teste(currentShop(auth).getId());
    }
}
