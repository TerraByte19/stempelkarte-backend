package com.example.stemplekarte.controller;

import com.example.stemplekarte.wallet.GoogleRueckmeldung;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Google Wallet meldet hier, dass ein Kunde eine Karte gespeichert oder
 * geloescht hat (wallet.GoogleRueckmeldung). Ohne Login - die Nachricht ist
 * von Google signiert, das prueft GoogleRueckmeldung. Ungueltig: 400, sonst
 * sofort 200 (auch bei doppelter oder unbekannter Karte, damit Google nicht
 * immer wieder zustellt).
 */
@RestController
public class GoogleRueckmeldungController {

    private final GoogleRueckmeldung rueckmeldung;

    public GoogleRueckmeldungController(GoogleRueckmeldung rueckmeldung) {
        this.rueckmeldung = rueckmeldung;
    }

    @PostMapping(GoogleRueckmeldung.PFAD)
    public ResponseEntity<Void> empfangen(@RequestBody(required = false) String body) {
        return switch (rueckmeldung.verarbeiten(body)) {
            case UNGUELTIG -> ResponseEntity.badRequest().build();
            case NICHT_BEREIT -> ResponseEntity.status(503).build();
            default -> ResponseEntity.ok().build();
        };
    }
}
