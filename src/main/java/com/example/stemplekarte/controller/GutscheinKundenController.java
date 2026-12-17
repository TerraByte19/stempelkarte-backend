package com.example.stemplekarte.controller;

import com.example.stemplekarte.security.ClientIp;
import com.example.stemplekarte.service.Drossel;
import com.example.stemplekarte.service.GutscheinService;
import com.example.stemplekarte.service.GutscheinService.Eingeloest;
import com.example.stemplekarte.service.GutscheinService.NeuerLink;
import com.example.stemplekarte.service.GutscheinService.Verschenkt;
import com.example.stemplekarte.service.GutscheinService.Wiederholung;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Was der Kunde mit einem Gutschein-Link tut. Offen: der Schluessel im Pfad
 * ist der Ausweis. Nur POST - die Seiten dazu (GET) aendern nie etwas.
 *
 * Gedrosselt je Adresse wie die Anmeldung ohne E-Mail: im Laden kommen viele
 * Kunden ueber dasselbe WLAN. Erraten laesst sich ein Schluessel auch ohne
 * Drossel nicht (256 Bit), sie schuetzt die Datenbank.
 *
 * Der Schluessel steht im Pfad, deshalb wird der Pfad hier nie geloggt.
 */
@Tag(name = "Gutschein (Kunde)", description = "Gutschein behalten, verschenken, sperren, einlösen")
@RestController
public class GutscheinKundenController {

    private final GutscheinService gutscheine;
    private final Drossel drossel = new Drossel(60, Duration.ofMinutes(10));

    public GutscheinKundenController(GutscheinService gutscheine) {
        this.gutscheine = gutscheine;
    }

    /**
     * wiederholung ist freiwillig (aeltere offene Seiten schicken sie nicht).
     * Sie steht im Rumpf, nie in der Adresse: Adressen landen in Protokollen.
     */
    public record EinloesenRequest(String language, Wiederholung wiederholung) {}
    /** anlass: einer aus GeschenkAnlass oder leer (Automatisch), sonst 400. */
    public record VerschenkenRequest(String vonName, String nachricht, String anlass, String language,
                                     Wiederholung wiederholung) {}

    @Operation(summary = "Gutschein selbst behalten")
    @PostMapping("/g/{kassenToken}/fuer-mich")
    public ResponseEntity<Eingeloest> fuerMich(@PathVariable String kassenToken,
                                               @RequestBody(required = false) EinloesenRequest req,
                                               HttpServletRequest http) {
        return antwort(http, () -> gutscheine.fuerMich(kassenToken, sprache(req), wiederholung(req)));
    }

    @Operation(summary = "Gutschein verschenken")
    @PostMapping("/g/{kassenToken}/verschenken")
    public ResponseEntity<Verschenkt> verschenken(@PathVariable String kassenToken,
                                                  @RequestBody(required = false) VerschenkenRequest req,
                                                  HttpServletRequest http) {
        return antwort(http, () -> gutscheine.verschenken(kassenToken,
                req != null ? req.vonName() : null, req != null ? req.nachricht() : null,
                req != null ? req.anlass() : null, oderKeine(req != null ? req.wiederholung() : null)));
    }

    @Operation(summary = "Geschenk-Link sperren, das Geld bleibt")
    @PostMapping("/g/verwalten/{token}/sperren")
    public ResponseEntity<Map<String, String>> sperren(@PathVariable String token, HttpServletRequest http) {
        return antwort(http, () -> Map.of("status", gutscheine.sperren(token).status().name()));
    }

    @Operation(summary = "Neuer Geschenk-Link, der alte ist tot")
    @PostMapping("/g/verwalten/{token}/neuer-link")
    public ResponseEntity<NeuerLink> neuerLink(@PathVariable String token, HttpServletRequest http) {
        return antwort(http, () -> gutscheine.neuerLink(token));
    }

    @Operation(summary = "Geschenk doch selbst behalten")
    @PostMapping("/g/verwalten/{token}/fuer-mich")
    public ResponseEntity<Eingeloest> verwaltungFuerMich(@PathVariable String token,
                                                         @RequestBody(required = false) EinloesenRequest req,
                                                         HttpServletRequest http) {
        return antwort(http, () -> gutscheine.verwaltungFuerMich(token, sprache(req), wiederholung(req)));
    }

    @Operation(summary = "Geschenk einlösen")
    @PostMapping("/geschenk/{token}/einloesen")
    public ResponseEntity<Eingeloest> einloesen(@PathVariable String token,
                                                @RequestBody(required = false) EinloesenRequest req,
                                                HttpServletRequest http) {
        return antwort(http, () -> gutscheine.einloesen(token, sprache(req), wiederholung(req)));
    }

    private static String sprache(EinloesenRequest req) { return req != null ? req.language() : null; }

    private static Wiederholung wiederholung(EinloesenRequest req) {
        return oderKeine(req != null ? req.wiederholung() : null);
    }

    private static Wiederholung oderKeine(Wiederholung w) { return w != null ? w : Wiederholung.KEINE; }

    private <T> ResponseEntity<T> antwort(HttpServletRequest http, Supplier<T> arbeit) {
        try {
            drossel.pruefe(ClientIp.schluessel(http), Instant.now());
        } catch (IllegalArgumentException e) {
            // 429 statt 400: die Seite unterscheidet "zu viele Versuche" von einer falschen Eingabe.
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, e.getMessage());
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(arbeit.get());
    }
}
