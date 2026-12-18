package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.security.NichtImSupport;
import com.example.stemplekarte.security.SupportSperre;
import com.example.stemplekarte.service.GuthabenErsatz;
import com.example.stemplekarte.service.GuthabenVerlauf;
import com.example.stemplekarte.service.GutscheinService;
import com.example.stemplekarte.service.GuthabenService;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Guthaben im Dashboard. /api/shop/** ist nur fuer den Inhaber offen
 * (SecurityConfig). Nichts davon haengt am Schalter: wer Guthaben abgibt,
 * muss seine offenen Betraege weiter sehen und verlorene Gutscheine ersetzen
 * koennen.
 *
 * Der Support-Token des Betreibers traegt ebenfalls ROLE_SHOP, darf hier aber
 * nur lesen, und das ohne Kundenkarten-ID: wer einen Gutschein-Code oder einen
 * Kartenlink hat, hat das Geld des Kunden.
 */
@Tag(name = "Guthaben (Laden)", description = "Offenes Guthaben, Buchungen, Gutscheine")
@SecurityRequirement(name = "bearerAuth")
@RestController
@RequestMapping("/api/shop/guthaben")
public class GuthabenLadenController {

    private final GuthabenService guthaben;
    private final GutscheinService gutscheine;
    private final GuthabenErsatz ersatz;
    private final GuthabenVerlauf verlauf;

    public GuthabenLadenController(GuthabenService guthaben, GutscheinService gutscheine, GuthabenErsatz ersatz,
                                   GuthabenVerlauf verlauf) {
        this.guthaben = guthaben;
        this.gutscheine = gutscheine;
        this.ersatz = ersatz;
        this.verlauf = verlauf;
    }

    public record ErsetzenRequest(String idempotencyKey) {}

    /**
     * cents null = keine Grenze. Das Feld muss da sein (gesetzt = true): ein
     * leerer Rumpf von einem kaputten oder alten Client soll die Grenze nicht
     * still loeschen.
     */
    public static final class LadengrenzeRequest {
        private Long cents;
        private boolean gesetzt;

        @JsonDeserialize(using = GanzeCents.class)
        public void setCents(Long cents) {
            this.cents = cents;
            this.gesetzt = true;
        }

        public Long cents() { return cents; }
        public boolean gesetzt() { return gesetzt; }
    }

    static final String NUR_ANSEHEN = "Im Support-Zugang lässt sich Guthaben nur ansehen.";

    private static Shop shop(Authentication auth) {
        return ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
    }

    @Operation(summary = "Offenes Guthaben und dieser Monat",
            description = "offenCents = Karten plus nicht abgeholte Gutscheine, auch abgelaufene.")
    @GetMapping("/uebersicht")
    public GuthabenService.Uebersicht uebersicht(Authentication auth) {
        return guthaben.uebersicht(shop(auth));
    }

    /**
     * Die feste Tagesgrenze je Geraet und Laden gibt es seit 17.12.2026 nicht
     * mehr (Entscheidung des Inhabers): Guthaben entsteht nur noch im Laden
     * (GuthabenStandort); seit 18.12. legt der Laden selbst eine Grenze fest,
     * aber unter /ladengrenze und ohne Grenze je Geraet. Die
     * Route bleibt, damit ein altes Dashboard eine klare Antwort bekommt statt
     * 404 ("Server wird aktualisiert"). 410 und nicht 200: ein stilles "OK"
     * liesse glauben, eine Grenze sei gespeichert. Neuere Dashboards zeigen den
     * Abschnitt nicht, aeltere blenden ihn aus, sobald die Uebersicht keine
     * Grenzen mehr liefert. Nichts wird gelesen oder gespeichert.
     */
    @Operation(summary = "Entfallen: Tagesgrenze fuer Guthaben",
            description = "Immer 410 mit code TAGESGRENZE_ENTFALLEN. Guthaben laesst sich nur noch im Laden aufladen "
                    + "oder verkaufen.")
    @NichtImSupport(NUR_ANSEHEN)
    @PutMapping("/tagesgrenze")
    public ResponseEntity<Map<String, String>> tagesgrenze() {
        return ResponseEntity.status(HttpStatus.GONE).body(Map.of(
                "error", "Die Tagesgrenze je Gerät gibt es nicht mehr. Bitte die Seite neu laden: die "
                        + "Tagesgrenze für den ganzen Laden steht jetzt unter Guthaben.",
                "code", "TAGESGRENZE_ENTFALLEN"));
    }

    /**
     * Tagesgrenze, die der Laden selbst festlegt (seit 18.12.2026). Eigene
     * Adresse neben der alten /tagesgrenze: die bleibt 410, damit ein
     * Dashboard von vor dem 17.12. mit seiner Grenze je Geraet nicht still
     * etwas anderes speichert. Nur der Inhaber: /api/shop/** ist ROLE_SHOP
     * (keine Geraete, keine Filial-Logins), der Support-Zugang bekommt 409.
     */
    @Operation(summary = "Tagesgrenze fuer neues Guthaben, vom Laden selbst",
            description = "cents: ganze Cent von 100 bis 10000000, oder null = keine Grenze. Das Feld ist Pflicht, "
                    + "sonst 400. Aufladungen und verkaufte Gutscheine aller Geraete und Filialen zusammen, je Tag "
                    + "(Europe/Berlin); Abbuchen und Einloesen zaehlen nicht, Zurueckgenommenes gibt frei. Gilt "
                    + "sofort. Darueber antworten Aufladen und Gutschein-Verkauf 409 mit code TAGESGRENZE_LADEN "
                    + "und restCents. Jede Aenderung steht im Verlauf (GRENZE_LADEN).")
    @NichtImSupport(NUR_ANSEHEN)
    @PutMapping("/ladengrenze")
    public GuthabenService.Uebersicht ladengrenze(@RequestBody LadengrenzeRequest req, Authentication auth) {
        if (req == null || !req.gesetzt()) {
            throw new IllegalArgumentException("Bitte eine Tagesgrenze angeben, oder leer für keine Grenze.");
        }
        return guthaben.tagesgrenzeSetzen(shop(auth), req.cents());
    }

    @Operation(summary = "Karte ersetzen: verloren, gestohlen oder als Bild im Umlauf",
            description = "Stand und Verlauf bleiben. Alter QR-Code, alte Seite und alte Wallet-Karte sind sofort tot. "
                    + "url ist der Zugang zum Geld und gehoert nur als QR-Code vor den Kunden. Derselbe "
                    + "idempotencyKey noch einmal: dieselbe neue Karte. Schon ersetzt: 409.")
    @NichtImSupport(NUR_ANSEHEN)
    @PostMapping("/karten/{customerCardId}/ersetzen")
    public ResponseEntity<GuthabenErsatz.Ersetzt> ersetzen(@PathVariable String customerCardId,
                                                           @RequestBody ErsetzenRequest req, Authentication auth) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ersatz.ersetzen(shop(auth), customerCardId, req.idempotencyKey()));
    }

    @Operation(summary = "Buchungen, neueste zuerst, 50 je Seite")
    @GetMapping("/buchungen")
    public GuthabenService.BuchungsSeite buchungen(@RequestParam(defaultValue = "0") int seite, Authentication auth) {
        GuthabenService.BuchungsSeite s = guthaben.buchungen(shop(auth), seite);
        return SupportSperre.istSupport(auth) ? s.fuerSupport() : s;
    }

    @Operation(summary = "Verlauf neben den Buchungen, neueste zuerst, 50 je Seite",
            description = "Neue Codes, am Geraet gezeigte Kartenlinks, ersetzte Karten, abgemeldete Geraete; aus der Zeit "
                    + "bis 17.12.2026 auch geaenderte Tagesgrenzen (GRENZE_GERAET, GRENZE_LADEN).")
    @GetMapping("/verlauf")
    public GuthabenVerlauf.Seite verlauf(@RequestParam(defaultValue = "0") int seite, Authentication auth) {
        GuthabenVerlauf.Seite s = verlauf.seite(shop(auth), seite);
        return SupportSperre.istSupport(auth) ? s.fuerSupport() : s;
    }

    @Operation(summary = "Gutscheine, neueste zuerst, 50 je Seite",
            description = "Ohne Name und Nachricht: die sind privat.")
    @GetMapping("/gutscheine")
    public GutscheinService.GutscheinSeite gutscheine(@RequestParam(defaultValue = "0") int seite, Authentication auth) {
        GutscheinService.GutscheinSeite s = gutscheine.liste(shop(auth), seite);
        return SupportSperre.istSupport(auth) ? s.fuerSupport() : s;
    }

    @Operation(summary = "Neuer Code fuer einen nicht abgeholten Gutschein", description = "Alle alten Links sind danach tot.")
    @NichtImSupport(NUR_ANSEHEN)
    @PostMapping("/gutscheine/{id}/neuer-code")
    public GutscheinService.Ausgestellt neuerCode(@PathVariable String id, Authentication auth) {
        return gutscheine.neuerCodeLaden(id, shop(auth));
    }

    @Operation(summary = "Gutschein stornieren",
            description = "Nur solange OFFEN, ohne Zeitgrenze. Noch einmal aufgerufen: dasselbe Ergebnis. "
                    + "Schon abgeholt: 409, code = Status.")
    @NichtImSupport(NUR_ANSEHEN)
    @PostMapping("/gutscheine/{id}/storno")
    public GutscheinService.Storniert storno(@PathVariable String id, Authentication auth) {
        return gutscheine.stornierenLaden(id, shop(auth));
    }

    @Operation(summary = "Kartenseite zu einem eingeloesten Gutschein",
            description = "Fuer Kunden, deren Karte nach dem Einloesen nicht mehr auffindbar ist.")
    @NichtImSupport(NUR_ANSEHEN)
    @PostMapping("/gutscheine/{id}/kartenlink")
    public Map<String, String> kartenlink(@PathVariable String id, Authentication auth) {
        return Map.of("url", gutscheine.kartenlink(id, shop(auth)));
    }
}
