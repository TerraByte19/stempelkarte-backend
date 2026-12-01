package com.example.stemplekarte.controller;

import com.example.stemplekarte.service.ZahlungService;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Hier meldet Stripe jede Abbuchung. Ohne Login, dafuer mit Signatur.
 *
 * <p>Der Inhalt kommt als Bytes an: die Signatur gilt fuer genau diese Bytes,
 * eine Umwandlung in Text koennte Umlaute veraendern.
 */
@Hidden
@RestController
public class StripeWebhookController {

    private final ZahlungService zahlung;

    public StripeWebhookController(ZahlungService zahlung) {
        this.zahlung = zahlung;
    }

    @PostMapping("/api/stripe/webhook")
    public Map<String, Boolean> webhook(@RequestBody byte[] inhalt,
                                        @RequestHeader(value = "Stripe-Signature", required = false) String signatur) {
        zahlung.ereignis(inhalt, signatur);
        return Map.of("ok", true);
    }
}
