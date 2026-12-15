package com.example.stemplekarte.controller;

import com.example.stemplekarte.service.CustomerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * DSGVO-Endpunkte. Liegt bewusst unter /api/admin, damit die bestehende
 * Security-Regel (/api/admin/** -> ROLE_ADMIN) automatisch greift und nur
 * der Plattform-Admin Loeschungen ausfuehren kann.
 */
@Tag(name = "GDPR", description = "DSGVO: Loeschung personenbezogener Daten")
@RestController
@RequestMapping("/api/admin")
public class GdprController {

    private final CustomerService customerService;

    public GdprController(CustomerService customerService) {
        this.customerService = customerService;
    }

    @Operation(summary = "Kunden + alle Karten loeschen (Recht auf Loeschung)",
            description = "Kunde und Kundenkarten sofort. Fuer Karten mit registriertem iPhone bleiben "
                    + "ein Grabstein ohne Personendaten und die Apple-Geraete-Registrierung hoechstens "
                    + "stempelkarte.wallet.grabstein-tage-dsgvo Tage (Standard 30), damit der Pass "
                    + "ungueltig wird; alle anderen Registrierungen sofort. Hat der Kunde noch Guthaben: "
                    + "409 mit code GUTHABEN_OFFEN und offenCents. Geloescht wird erst, wenn guthabenCents "
                    + "genau dieser Betrag ist.")
    @DeleteMapping("/customers/{customerId}")
    public ResponseEntity<Map<String, String>> deleteCustomer(@PathVariable String customerId,
                                                              @RequestParam(required = false) Long guthabenCents) {
        customerService.deleteCustomerData(customerId, guthabenCents);
        return ResponseEntity.ok(Map.of("message", "Kundendaten geloescht"));
    }
}