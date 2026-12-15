package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.FilialZugang;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.security.NichtImSupport;
import com.example.stemplekarte.service.FilialZugangService;
import com.example.stemplekarte.service.FilialenService;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

/**
 * Das Hauptkonto einer Kette verwaltet die Logins seiner Filialen. Zugang
 * wie ShopController ueber das JWT des Inhabers. Passwort und Hash stehen in
 * keiner Antwort.
 *
 * Im Support-Zugang keine Passwoerter: wer eins setzt, meldet sich als Filiale
 * an und bekommt dort ein Geraete-Token, also Zugriff auf Kundengeld. Sperren
 * und Loeschen bleiben offen, sie oeffnen nichts.
 */
@RestController
@RequestMapping("/api/shop/filial-zugaenge")
public class FilialZugangController {

    static final String KEINE_LOGINS = "Im Support-Zugang lassen sich keine Filial-Logins anlegen oder ändern. Das macht der Laden selbst.";

    private final FilialZugangService service;

    // Fuer "neue Filiale mit Login". Als Feld, damit der Konstruktor bleibt.
    @org.springframework.beans.factory.annotation.Autowired
    private com.example.stemplekarte.service.OrteService orteService;

    public FilialZugangController(FilialZugangService service) {
        this.service = service;
    }

    private Shop currentShop(Authentication auth) {
        return ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
    }

    public record NeuRequest(String benutzername, String passwort, String ortId) {}
    public record PasswortRequest(String passwort) {}
    public record FilialeRequest(String filiale, String benutzername, String passwort) {}
    public record SperreRequest(boolean gesperrt) {}

    public record Eintrag(String id, String benutzername, String ortId, String ortLabel,
                          boolean gesperrt, Instant erstellt, Instant zuletztEingeloggt) {}

    private Eintrag eintrag(FilialZugang z) {
        return new Eintrag(z.getId(), z.getBenutzername(),
                z.getOrtId() != null ? z.getOrtId() : FilialenService.HAUPT,
                service.ortLabel(z), z.isGesperrt(), z.getCreatedAt(), z.getLastLoginAt());
    }

    @Operation(summary = "Logins der Filialen (nur Tarif Kette)")
    @GetMapping
    public List<Eintrag> liste(Authentication auth) {
        return service.liste(currentShop(auth)).stream().map(this::eintrag).toList();
    }

    @Operation(summary = "Neue Filiale mit Login anfragen",
            description = "Name der Filiale, Benutzername, Passwort. Die Filiale wartet auf die Bestaetigung "
                    + "durch Stampit; ihren Standort setzt sie danach selbst im Unterkonto.")
    @NichtImSupport(KEINE_LOGINS)
    @PostMapping("/filiale")
    public Eintrag filialeMitLogin(Authentication auth, @RequestBody FilialeRequest req) {
        return eintrag(service.filialeMitLogin(currentShop(auth), orteService,
                req.filiale(), req.benutzername(), req.passwort()));
    }

    @Operation(summary = "Login für eine Filiale anlegen",
            description = "ortId = ID aus /api/shop/me/orte oder HAUPT. Passwort mindestens 8 Zeichen.")
    @NichtImSupport(KEINE_LOGINS)
    @PostMapping
    public Eintrag anlegen(Authentication auth, @RequestBody NeuRequest req) {
        return eintrag(service.anlegen(currentShop(auth), req.benutzername(), req.passwort(), req.ortId()));
    }

    @Operation(summary = "Neues Passwort setzen - alle bisherigen Anmeldungen dieses Logins enden sofort")
    @NichtImSupport(KEINE_LOGINS)
    @PutMapping("/{id}/passwort")
    public Eintrag passwort(Authentication auth, @PathVariable String id, @RequestBody PasswortRequest req) {
        return eintrag(service.passwortSetzen(currentShop(auth), id, req.passwort()));
    }

    @Operation(summary = "Login sperren oder wieder freigeben")
    @PutMapping("/{id}/sperre")
    public Eintrag sperre(Authentication auth, @PathVariable String id, @RequestBody SperreRequest req) {
        return eintrag(service.sperren(currentShop(auth), id, req.gesperrt()));
    }

    @Operation(summary = "Login löschen")
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> loeschen(Authentication auth, @PathVariable String id) {
        service.loeschen(currentShop(auth), id);
        return ResponseEntity.noContent().build();
    }
}
