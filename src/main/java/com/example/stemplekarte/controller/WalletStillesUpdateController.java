package com.example.stemplekarte.controller;

import com.example.stemplekarte.wallet.StillesUpdateService;
import com.example.stemplekarte.wallet.WalletHostZaehler;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Stilles Wallet-Update (Vorbereitung Domain-Umzug), nur fuer ROLE_ADMIN -
 * das regelt SecurityConfig ueber /api/admin/**.
 *
 * Kein Frontend, Bedienung per curl:
 *  - POST /karte/{serial}           eine Karte sofort (zum Testen)
 *  - POST /alle                     Trockenlauf: nur Anzahl (Standard!)
 *  - POST /alle?trockenlauf=false   echter Lauf im Hintergrund
 *  - GET  /status                   Fortschritt/Ergebnis des laufenden bzw. letzten Laufs
 *  - POST /abbrechen                laufenden Lauf stoppen
 *  - GET  /api/admin/wallet/hosts   welche Adresse die iPhones aufrufen
 */
@Tag(name = "Admin", description = "Admin-Endpoints")
@RestController
@RequestMapping("/api/admin/wallet")
public class WalletStillesUpdateController {

    private final StillesUpdateService dienst;
    private final WalletHostZaehler hosts;

    public WalletStillesUpdateController(StillesUpdateService dienst, WalletHostZaehler hosts) {
        this.dienst = dienst;
        this.hosts = hosts;
    }

    @PostMapping("/stilles-update/karte/{serial}")
    public ResponseEntity<?> einzel(@PathVariable String serial) {
        try {
            StillesUpdateService.Einzel e = dienst.einzel(serial);
            if (!e.karteGefunden()) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Karte unbekannt", "serial", serial));
            }
            return ResponseEntity.ok(e);
        } catch (StillesUpdateService.ApnsAus ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", ex.getMessage()));
        }
    }

    /** Ohne trockenlauf=false wird NUR gezaehlt - ein versehentlicher Aufruf schickt nichts. */
    @PostMapping("/stilles-update/alle")
    public ResponseEntity<?> alle(@RequestParam(defaultValue = "true") boolean trockenlauf,
                                  @RequestParam(defaultValue = "" + StillesUpdateService.BATCH_STANDARD) int batch,
                                  @RequestParam(defaultValue = "" + StillesUpdateService.PAUSE_STANDARD_MS) long pauseMs) {
        if (trockenlauf) return ResponseEntity.ok(dienst.trockenlauf(batch, pauseMs));
        try {
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(dienst.starte(batch, pauseMs).alsMap());
        } catch (StillesUpdateService.LaeuftSchon ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", ex.getMessage()));
        } catch (StillesUpdateService.ApnsAus ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/stilles-update/status")
    public Map<String, Object> status() {
        return dienst.status();
    }

    @PostMapping("/stilles-update/abbrechen")
    public Map<String, Object> abbrechen() {
        return Map.of("abgebrochen", dienst.abbrechen());
    }

    @GetMapping("/hosts")
    public Map<String, Object> hosts() {
        return hosts.stand();
    }
}
