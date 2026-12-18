package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.security.StaffTokenFilter;
import com.example.stemplekarte.service.FilialenService;
import com.example.stemplekarte.service.GeoPruefung;
import com.example.stemplekarte.service.GutscheinService;
import com.example.stemplekarte.service.GuthabenService;
import com.example.stemplekarte.service.GuthabenService.GuthabenAntwort;
import com.example.stemplekarte.service.GuthabenService.Kasse;
import com.example.stemplekarte.service.QrPayload;
import com.example.stemplekarte.service.GuthabenStandort;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * Guthabenkarte am Scanner. Alle Routen brauchen den X-Staff-Token-Header,
 * mit denselben Pruefungen wie PointsController (Tablet nie, Filiale an, im
 * Laden). Ob die Karte in der Filiale gilt, prueft der Dienst: nur er liest
 * den Zahlcode.
 *
 * Schalter und Testphase prueft der Dienst und nicht diese Klasse: dort
 * kommen sie nach dem Vorgangs-Schluessel, und Abbuchen fragt sie gar nicht.
 *
 * Nachsehen (stand, info, Status eines Gutscheins) fragt nicht nach dem Ort,
 * wie /api/scan/state: der Scanner ruft es ohne Koordinaten auf. Jede Buchung
 * nur im Laden (GuthabenStandort). Die feste Tagesgrenze je Geraet und Laden
 * gibt es seit 17.12.2026 nicht mehr; seit 18.12. kann der Laden selbst eine
 * fuer alle Geraete zusammen festlegen (GuthabenTagesgrenze).
 */
@Tag(name = "Guthaben", description = "Guthabenkarte und Gutscheine an der Kasse - braucht X-Staff-Token")
@RestController
@RequestMapping("/api/guthaben")
public class GuthabenController {

    private static final Logger log = LoggerFactory.getLogger(GuthabenController.class);

    private final GuthabenService guthaben;
    private final GutscheinService gutscheine;
    private final GeoPruefung geoPruefung;

    @Autowired(required = false)
    private FilialenService filialen;

    public GuthabenController(GuthabenService guthaben, GutscheinService gutscheine, GeoPruefung geoPruefung) {
        this.guthaben = guthaben;
        this.gutscheine = gutscheine;
        this.geoPruefung = geoPruefung;
    }

    // toString ohne den Zahlcode: er ist Geld und gehoert in kein Log.
    public record KartenRequest(@NotBlank String qrPayload, Double lat, Double lon) {
        @Override public String toString() { return "KartenRequest[" + QrPayload.maskiert(qrPayload) + "]"; }
    }
    public record BuchenRequest(@NotBlank String qrPayload, @JsonDeserialize(using = GanzeCents.class) Long amountCents,
                                String idempotencyKey,
                                Double lat, Double lon) {
        @Override public String toString() {
            return "BuchenRequest[" + QrPayload.maskiert(qrPayload) + ", amountCents=" + amountCents + "]";
        }
    }
    public record StornoRequest(@NotBlank String qrPayload, @NotBlank String bookingId, String idempotencyKey,
                                Double lat, Double lon) {
        @Override public String toString() {
            return "StornoRequest[" + QrPayload.maskiert(qrPayload) + ", bookingId=" + bookingId + "]";
        }
    }
    /** name: Pflicht, der Name, den der Kunde an der Kasse nennt. Steht spaeter auf der Karte. */
    public record GutscheinRequest(@JsonDeserialize(using = GanzeCents.class) Long amountCents, String name,
                                   String idempotencyKey, Double lat, Double lon) {}
    public record OrtRequest(Double lat, Double lon) {}
    public record VorgangRequest(String idempotencyKey) {}

    @Operation(summary = "Stand einer Guthabenkarte")
    @PostMapping("/stand")
    public GuthabenAntwort stand(@Valid @RequestBody KartenRequest req, Authentication auth) {
        StaffToken staff = staffAus(auth);
        return guthaben.stand(req.qrPayload(), kasse(staff, req.lat(), req.lon()));
    }

    @Operation(summary = "Die letzten 10 Buchungen einer Guthabenkarte",
            description = "Neueste zuerst. Aushilfe: nur die letzte Buchung, gleiche Form.")
    @PostMapping("/verlauf")
    public GuthabenService.KartenVerlauf verlauf(@Valid @RequestBody KartenRequest req, Authentication auth) {
        return guthaben.verlauf(req.qrPayload(), kasse(staffAus(auth), req.lat(), req.lon()));
    }

    @Operation(summary = "Wurde dieser Vorgang gebucht?",
            description = "Fuer einen Vorgang, dessen Antwort verloren ging. Bucht nichts. gebucht=false: unbekannt. "
                    + "Aushilfe: Vorgang eines anderen Geraets -> gebucht=null, code=FREMDES_GERAET (keine Auskunft).")
    @PostMapping("/vorgang")
    public GuthabenService.Vorgang vorgang(@RequestBody VorgangRequest req, Authentication auth) {
        StaffToken staff = staffAus(auth);
        return guthaben.vorgang(req.idempotencyKey(), staff.getShop(), staff.istAushilfe() ? staff.getZaehlNummer() : null);
    }

    @Operation(summary = "Guthaben aufladen",
            description = "idempotencyKey (UUID je Vorgang) ist Pflicht. Derselbe Schluessel noch einmal: kein "
                    + "zweites Aufladen, sondern der aktuelle Stand. Mit anderen Werten: 409. Nur im Laden: lat/lon "
                    + "des Geraets, sonst 403 mit code KEIN_STANDORT, ZU_WEIT_WEG (entfernungMeter) oder "
                    + "KEIN_LADENSTANDORT. Das gilt fuer jede Buchung hier, nicht fuers Nachsehen. Hat der Laden "
                    + "eine Tagesgrenze festgelegt und reicht sie nicht mehr: 409 mit code TAGESGRENZE_LADEN, "
                    + "restCents (was heute noch geht) und grenzeCents.")
    @PostMapping("/aufladen")
    public GuthabenAntwort aufladen(@Valid @RequestBody BuchenRequest req, Authentication auth) {
        StaffToken staff = zumBuchen(auth, req.lat(), req.lon());
        return guthaben.aufladen(req.qrPayload(), cents(req.amountCents()), req.idempotencyKey(),
                kasse(staff, req.lat(), req.lon()));
    }

    @Operation(summary = "Vom Guthaben abbuchen",
            description = "Geht auch bei ausgeschaltetem Guthaben und nach der Testphase: das Geld gehoert dem Kunden.")
    @PostMapping("/abbuchen")
    public GuthabenAntwort abbuchen(@Valid @RequestBody BuchenRequest req, Authentication auth) {
        StaffToken staff = zumBuchen(auth, req.lat(), req.lon());
        return guthaben.abbuchen(req.qrPayload(), cents(req.amountCents()), req.idempotencyKey(),
                kasse(staff, req.lat(), req.lon()));
    }

    @Operation(summary = "Letzte Buchung zuruecknehmen", description = "Hoechstens 24 Stunden alt. Nicht fuer Aushilfen.")
    @PostMapping("/storno")
    public GuthabenAntwort storno(@Valid @RequestBody StornoRequest req, Authentication auth) {
        StaffToken staff = zumBuchen(auth, req.lat(), req.lon());
        return guthaben.storno(req.qrPayload(), req.bookingId(), req.idempotencyKey(),
                kasse(staff, req.lat(), req.lon()));
    }

    @Operation(summary = "Adresse der Kartenseite", description = "Wenn der Kunde seine Karte verloren hat. Der Inhaber sieht jeden Aufruf im Verlauf. "
            + "Nicht fuer Aushilfen.")
    @PostMapping("/kartenlink")
    public Map<String, String> kartenlink(@Valid @RequestBody KartenRequest req, Authentication auth) {
        StaffToken staff = zumBuchen(auth, req.lat(), req.lon());
        return Map.of("url", guthaben.kartenlink(req.qrPayload(), kasse(staff, req.lat(), req.lon())));
    }

    @Operation(summary = "Gibt es hier Guthaben, und in welchen Betraegen?",
            description = "aktiv = hier laesst sich gerade ein Gutschein verkaufen. Bei false bleiben cardId und "
                    + "cardName gefuellt, abbuchen und nachsehen gehen weiter. rechte = was dieser Zugang darf.")
    @GetMapping("/info")
    public GuthabenService.Info info(Authentication auth) {
        return guthaben.info(kasse(staffAus(auth), null, null));
    }

    @Operation(summary = "Gutschein verkaufen",
            description = "url traegt den Code fuer den Kaeufer, er steht nur in dieser Antwort. Derselbe "
                    + "idempotencyKey noch einmal: ein neuer Code fuer denselben Gutschein, der alte ist dann tot. "
                    + "Das gilt wie bei neuer-code nur am selben Geraet und bis 30 Minuten nach dem Verkauf, "
                    + "sonst 409 NUR_INHABER. name ist Pflicht (1-40 Zeichen), sonst 400 mit code NAME_FEHLT, "
                    + "NAME_ZU_LANG oder NAME_UNGUELTIG; derselbe idempotencyKey mit anderem Namen: 409. Nur im Laden, "
                    + "403 wie bei aufladen; Tagesgrenze des Ladens: 409 TAGESGRENZE_LADEN wie bei aufladen.")
    @PostMapping("/gutscheine")
    public GutscheinService.Ausgestellt ausstellen(@RequestBody GutscheinRequest req, Authentication auth) {
        StaffToken staff = staffAus(auth);
        pruefeStandort(staff, req.lat(), req.lon());
        return gutscheine.ausstellen(cents(req.amountCents()), req.name(), req.idempotencyKey(),
                kasse(staff, req.lat(), req.lon()));
    }

    @Operation(summary = "Stand eines Gutscheins", description = "Ab einem Status ungleich OFFEN ist der QR-Code verbraucht.")
    @GetMapping("/gutscheine/{id}")
    public GutscheinService.StatusAntwort gutschein(@PathVariable String id, Authentication auth) {
        return gutscheine.status(id, staffAus(auth).getShop());
    }

    @Operation(summary = "Neuer Code fuer einen Gutschein",
            description = "Alle alten Links sind danach tot. Nur solange OFFEN, nie verschenkt, nur am Geraet, das ihn "
                    + "verkauft hat, und bis 30 Minuten nach dem Verkauf, sonst 409 NUR_INHABER. Nicht fuer Aushilfen.")
    @PostMapping("/gutscheine/{id}/neuer-code")
    public GutscheinService.Ausgestellt neuerCode(@PathVariable String id, @RequestBody(required = false) OrtRequest req,
                                                  Authentication auth) {
        StaffToken staff = staffAus(auth);
        Double lat = req != null ? req.lat() : null;
        Double lon = req != null ? req.lon() : null;
        pruefeStandort(staff, lat, lon);
        return gutscheine.neuerCode(id, kasse(staff, lat, lon));
    }

    @Operation(summary = "Versehentlich verkauften Gutschein stornieren",
            description = "Nur solange OFFEN und bis 24 Stunden nach dem Verkauf. Nicht fuer Aushilfen. Noch einmal "
                    + "aufgerufen: dasselbe Ergebnis. Schon abgeholt: 409, code = Status.")
    @PostMapping("/gutscheine/{id}/storno")
    public GutscheinService.Storniert gutscheinStorno(@PathVariable String id, @RequestBody(required = false) OrtRequest req,
                                                      Authentication auth) {
        StaffToken staff = staffAus(auth);
        Double lat = req != null ? req.lat() : null;
        Double lon = req != null ? req.lon() : null;
        pruefeStandort(staff, lat, lon);
        return gutscheine.stornieren(id, kasse(staff, lat, lon));
    }

    // ── Helfer, wie im PointsController ─────────────────────────────────

    /** Fehlt der Betrag, meldet der Dienst seinen gewohnten Text (400). */
    private static long cents(Long betrag) { return betrag == null ? 0 : betrag; }

    private StaffToken zumBuchen(Authentication auth, Double lat, Double lon) {
        StaffToken staff = staffAus(auth);
        pruefeStandort(staff, lat, lon);
        return staff;
    }

    private Kasse kasse(StaffToken staff, Double lat, Double lon) {
        String ort = filialen != null ? filialen.ortFuer(staff, staff.getShop(), lat, lon) : staff.getOrtId();
        return new Kasse(staff.getShop(), staff.getLabel(), ort, staff.getOrtId(), staff.istAushilfe(),
                staff.getZaehlNummer());
    }

    /** Nur im Laden, ohne Frist und fuer jeden Laden (GuthabenStandort). 403 mit code. */
    private void pruefeStandort(StaffToken staff, Double lat, Double lon) {
        try {
            GuthabenStandort.pruefe(staff.getShop(), geoPruefung, lat, lon);
        } catch (GuthabenStandort e) {
            log.warn("[GUTHABEN] GESPERRT laden={} grund={}", staff.getShop().getId(), e.getGrund());
            throw e;
        }
    }

    private StaffToken staffAus(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof StaffTokenFilter.StaffPrincipal p)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Kein gueltiger Staff-Token");
        }
        StaffToken staff = p.staff();
        if (staff.istKiosk()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, StaffToken.NUR_PERSONAL_TEXT);
        }
        if (filialen != null && filialen.filialeAus(staff, staff.getShop())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, FilialenService.FILIALE_AUS);
        }
        if (filialen != null && filialen.standortFehlt(staff, staff.getShop())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, FilialenService.STANDORT_FEHLT);
        }
        return staff;
    }
}
