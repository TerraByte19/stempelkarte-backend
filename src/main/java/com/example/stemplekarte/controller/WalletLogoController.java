package com.example.stemplekarte.controller;

import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.wallet.GoogleErsatzLogo;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.concurrent.TimeUnit;

/**
 * Ersatz-Logo fuer Google Wallet (GoogleErsatzLogo), ohne Login - Google
 * holt das Bild selbst ab. Frei ueber "/wallet/**" in SecurityConfig.
 *
 * In der Adresse steht nur die Karten-ID (CARD-..., steht im QR-Code am
 * Tresen), nie eine Kundenkarte oder ein Zahl-/Seitencode. Text und Farbe
 * kommen aus der Datenbank; ein ?v= in der Adresse wird nicht gelesen.
 */
@RestController
public class WalletLogoController {

    private final CardRepository cards;

    public WalletLogoController(CardRepository cards) {
        this.cards = cards;
    }

    @GetMapping(GoogleErsatzLogo.PFAD + "{cardId:[A-Za-z0-9-]{1,64}}.png")
    public ResponseEntity<byte[]> logo(@PathVariable String cardId) {
        return cards.findById(cardId)
                .map(card -> ResponseEntity.ok()
                        // Einen Tag: aendern sich Name oder Farbe, aendert sich ?v=.
                        .cacheControl(CacheControl.maxAge(1, TimeUnit.DAYS).cachePublic())
                        .contentType(MediaType.IMAGE_PNG)
                        .body(GoogleErsatzLogo.png(card)))
                .orElseGet(() -> ResponseEntity.notFound().cacheControl(CacheControl.noStore()).build());
    }
}
