package com.example.stemplekarte.controller;

import com.example.stemplekarte.controller.GuthabenSeiten.Sprache;
import com.example.stemplekarte.controller.GuthabenSeiten.StandAntwort;
import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.CardEventHub;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.Drossel;
import com.example.stemplekarte.service.GuthabenService;
import com.example.stemplekarte.service.GuthabenService.KartenAnsicht;
import com.example.stemplekarte.service.GutscheinService.LadenAnsicht;
import com.example.stemplekarte.security.ClientIp;
import com.example.stemplekarte.config.KundenLink;
import com.example.stemplekarte.wallet.ApplePassService;
import com.example.stemplekarte.wallet.GoogleWalletService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.NoSuchElementException;

/**
 * Alles, was ein Kunde von seiner Guthabenkarte abruft: Seite, Stand,
 * Live-Verbindung, Apple- und Google-Karte.
 *
 * Der Ausweis ist allein der Seitencode im Pfad. Ueber Kunden- und Karten-ID
 * (/karte/..., /api/customer/...) gibt es eine Guthabenkarte nicht: diese
 * Kennungen stehen in Webhooks, Listen, Logs und im Wallet, und von der Seite
 * kommt man an den QR-Code, mit dem man bezahlt.
 *
 * Nach "Karte ersetzen" antwortet hier alles mit 404. Der Pfad wird nie
 * geloggt.
 */
@Tag(name = "Guthabenkarte (Kunde)")
@RestController
@RequestMapping(KundenLink.GUTHABEN_PFAD + "{seitenCode}")
public class GuthabenKartenController {

    private static final Logger log = LoggerFactory.getLogger(GuthabenKartenController.class);
    private static final Duration FENSTER = Duration.ofMinutes(10);

    private final GuthabenService guthaben;
    private final CustomerService kunden;
    private final ApplePassService apple;
    private final GoogleWalletService google;
    private final CardEventHub live;

    private final Drossel seiten = new Drossel(300, FENSTER);
    // Jede offene Seite fragt alle zehn Sekunden nach, und im Mobilnetz teilen
    // sich viele Kunden eine Adresse.
    private final Drossel nachfragen = new Drossel(3000, FENSTER);

    public GuthabenKartenController(GuthabenService guthaben, CustomerService kunden, ApplePassService apple,
                                    GoogleWalletService google, CardEventHub live) {
        this.guthaben = guthaben;
        this.kunden = kunden;
        this.apple = apple;
        this.google = google;
        this.live = live;
    }

    @Operation(summary = "Seite einer Guthabenkarte")
    @GetMapping
    public ResponseEntity<String> seite(@PathVariable String seitenCode,
                                        @RequestParam(value = "lang", required = false) String lang,
                                        HttpServletRequest http) {
        Sprache sp = Sprache.von(lang);
        if (zuViele(seiten, http)) return GuthabenSeiten.hinweis(429, sp, null, "busy", false, true);
        try {
            CustomerCard cc = guthaben.karteZuSeite(seitenCode);
            // Sprachleiste: die Wahl bleibt beim Kunden, auch fuers Wallet.
            if (Texts.gewaehlt(lang) != null) kunden.spracheSetzen(cc.getCustomer(), lang);
            Shop shop = cc.getCard().getShop();
            String sprache = Texts.sprache(cc.getCustomer(), shop);
            String pfad = KundenLink.GUTHABEN_PFAD + seitenCode;
            return GuthabenSeiten.karte(sprache, LadenAnsicht.von(cc.getCard()), ansicht(cc), pfad + "/apple",
                    google.istBereit() ? pfad + "/google" : "", LandingController.bewertungsLink(sprache, shop));
        } catch (NoSuchElementException e) {
            return GuthabenSeiten.hinweis(404, sp, null, "unknown", false, false);
        } catch (RuntimeException e) {
            log.error("[GUTHABEN] Kartenseite nicht geladen", e);
            return GuthabenSeiten.hinweis(500, sp, null, "server", false, true);
        }
    }

    /**
     * Stand und letzte Buchungen fuer die offene Seite, Texte fertig in der
     * Sprache des Kunden. Das Ereignis "balance" aus /live sagt nur, dass sich
     * etwas geaendert hat.
     */
    @Operation(summary = "Live-Stand einer Guthabenkarte")
    @GetMapping("/stand")
    public StandAntwort stand(@PathVariable String seitenCode, HttpServletRequest http, HttpServletResponse antwort) {
        geheim(antwort);
        pruefe(nachfragen, http);
        CustomerCard cc = guthaben.karteZuSeite(seitenCode);
        return GuthabenSeiten.stand(Texts.sprache(cc.getCustomer(), cc.getCard().getShop()), ansicht(cc));
    }

    @Operation(summary = "Meldet jede Buchung an die offene Kartenseite (SSE)")
    @GetMapping("/live")
    public ResponseEntity<SseEmitter> live(@PathVariable String seitenCode, HttpServletRequest http,
                                           HttpServletResponse antwort) {
        geheim(antwort);
        // Ohne Rumpf: JSON passt nicht zu text/event-stream (wie CustomerController.stream).
        if (zuViele(nachfragen, http)) return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        try {
            return ResponseEntity.ok(live.subscribe(guthaben.karteZuSeite(seitenCode).getId()));
        } catch (NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @Operation(summary = "Apple-Wallet-Karte (.pkpass)")
    @GetMapping("/apple")
    public ResponseEntity<?> apple(@PathVariable String seitenCode, HttpServletRequest http, HttpServletResponse antwort) {
        if (zuViele(seiten, http)) return GuthabenSeiten.hinweis(429, Sprache.von(null), null, "busy", false, true);
        CustomerCard cc = null;
        try {
            cc = guthaben.karteZuSeite(seitenCode);
            byte[] pass = apple.generatePass(cc);
            geheim(antwort);
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("application/vnd.apple.pkpass"))
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"stampit-"
                            + cc.getCard().getShop().getName().replaceAll("[^a-zA-Z0-9]", "_") + ".pkpass\"")
                    .body(pass);
        } catch (Exception e) {
            return fehler("Apple", cc, e);
        }
    }

    /** Erst beim Druecken entsteht die Karte bei Google (GoogleWalletService.generateSaveUrl). */
    @Operation(summary = "Karte bei Google anlegen und zum Speichern weiterleiten")
    @GetMapping("/google")
    public ResponseEntity<?> google(@PathVariable String seitenCode, HttpServletRequest http, HttpServletResponse antwort) {
        // Spring schickt auch HEAD hierher (Link-Pruefer, Vorschau): da hat niemand gedrueckt.
        if ("HEAD".equals(http.getMethod())) {
            geheim(antwort);
            return ResponseEntity.ok().build();
        }
        if (zuViele(seiten, http)) return GuthabenSeiten.hinweis(429, Sprache.von(null), null, "busy", false, true);
        CustomerCard cc = null;
        try {
            cc = guthaben.karteZuSeite(seitenCode);
            URI ziel = URI.create(google.generateSaveUrl(cc));
            geheim(antwort);
            return ResponseEntity.status(HttpStatus.FOUND).location(ziel).build();
        } catch (Exception e) {
            return fehler("Google", cc, e);
        }
    }

    private KartenAnsicht ansicht(CustomerCard cc) {
        return guthaben.ansicht(cc.getId(), GutscheinSeitenController.BUCHUNGEN)
                .orElseThrow(() -> new NoSuchElementException("Karte nicht gefunden"));
    }

    /** Der Kunde hat einen Knopf gedrueckt, also bekommt er eine Seite und kein JSON. */
    private static ResponseEntity<String> fehler(String wallet, CustomerCard cc, Exception e) {
        String lang = cc == null ? null : Texts.sprache(cc.getCustomer(), cc.getCard().getShop());
        if (e instanceof NoSuchElementException) {
            return GuthabenSeiten.hinweis(404, Sprache.von(lang), null, "unknown", false, false);
        }
        log.error("[GUTHABEN] {}-Karte nicht erstellt, kundenkarte={}", wallet, cc == null ? null : cc.getId(), e);
        return GuthabenSeiten.hinweis(500, Sprache.von(lang), null, "server", false, true);
    }

    /** Was GuthabenSeiten auf jede Seite setzt, fuer die Antworten ohne Seite. Gilt auch, wenn danach ein Fehler kommt. */
    private static void geheim(HttpServletResponse antwort) {
        antwort.setHeader("Cache-Control", "no-store");
        antwort.setHeader("Referrer-Policy", "no-referrer");
        antwort.setHeader("X-Robots-Tag", "noindex");
    }

    private static boolean zuViele(Drossel drossel, HttpServletRequest http) {
        try {
            drossel.pruefe(ClientIp.von(http), Instant.now());
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static void pruefe(Drossel drossel, HttpServletRequest http) {
        if (zuViele(drossel, http)) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, Drossel.TEXT);
    }
}
