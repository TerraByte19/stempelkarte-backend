package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.service.ScanNachrichten;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Nachrichten nach dem Selbst-Scan einer Stempelkarte (Karten-Editor):
 * eigene Ueberschrift und eigener Text fuer "noch 2", "noch 1", "Karte voll"
 * und "Praemie eingeloest", dazu der Konfetti-Schalter. Zugang ueber das JWT
 * wie StufenController.
 */
@RestController
@RequestMapping("/api/shop/cards/{cardId}/scan-nachrichten")
public class ScanNachrichtenController {

    private final CardService cardService;

    public ScanNachrichtenController(CardService cardService) {
        this.cardService = cardService;
    }

    private Shop currentShop(Authentication auth) {
        return ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
    }

    public record EinstellenRequest(Boolean feier,
                                    String noch2Titel, String noch2Text,
                                    String noch1Titel, String noch1Text,
                                    String vollTitel, String vollText,
                                    String eingeloestTitel, String eingeloestText) {}

    @Operation(summary = "Nachrichten nach dem Selbst-Scan",
            description = "moeglich = Stempelkarte. feier = Konfetti/Sterne an. Je Moment Ueberschrift und Text, "
                    + "null = Standardtext. {praemie} im Text wird zur Praemie der Karte.")
    @GetMapping
    public Map<String, Object> stand(@PathVariable String cardId, Authentication auth) {
        return stand(cardService.getByIdAndShop(cardId, currentShop(auth)));
    }

    @Operation(summary = "Nachrichten nach dem Selbst-Scan einstellen",
            description = "Nur Stempelkarten. Leer = Standardtext. Ueberschrift hoechstens 60, Text hoechstens 160 Zeichen. "
                    + "feier fehlt = an.")
    @PutMapping
    public Map<String, Object> einstellen(@PathVariable String cardId, @RequestBody EinstellenRequest req,
                                          Authentication auth) {
        Card card = cardService.getByIdAndShop(cardId, currentShop(auth));
        if (!card.isStamp()) {
            throw new IllegalArgumentException("Nachrichten nach dem Scan gibt es nur für Stempelkarten");
        }
        String[] texte = ScanNachrichten.pruefe(new String[] {
                req.noch2Titel(), req.noch2Text(), req.noch1Titel(), req.noch1Text(),
                req.vollTitel(), req.vollText(), req.eingeloestTitel(), req.eingeloestText()});
        card.updateScanNachrichten(texte, req.feier() == null || req.feier());
        cardService.save(card);
        return stand(card);
    }

    private static Map<String, Object> stand(Card card) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("moeglich", card.isStamp());
        m.put("feier", card.isScanFeier());
        m.putAll(ScanNachrichten.alsMap(card));
        return m;
    }
}
