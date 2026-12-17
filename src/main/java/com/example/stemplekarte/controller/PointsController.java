package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.StaffTokenFilter;
import com.example.stemplekarte.service.PointsService;
import com.example.stemplekarte.wallet.WalletNotifier;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * Punktebuchungen. Alle Routen brauchen den X-Staff-Token-Header, wie
 * /api/scan.
 *
 * POST auch beim Abfragen des Zustands: der QR-Inhalt hat nichts in einer
 * URL und damit in Server-Logs zu suchen.
 */
@Tag(name = "Punkte", description = "Punkte buchen und einloesen - braucht X-Staff-Token")
@RestController
@RequestMapping("/api/points")
public class PointsController {

    private final PointsService service;
    private final WalletNotifier notifier;
    private final com.example.stemplekarte.service.GeoPruefung geoPruefung;

    // Filialen: welchem Standort eine Buchung zugeordnet wird. Optional,
    // damit Tests den Controller ohne diesen Dienst bauen koennen - dann
    // gilt nur die Zuordnung des Zugangs.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.FilialenService filialen;

    public PointsController(PointsService service, WalletNotifier notifier,
                            com.example.stemplekarte.service.GeoPruefung geoPruefung) {
        this.service = service;
        this.notifier = notifier;
        this.geoPruefung = geoPruefung;
    }

    // ── Anfragen ──────────────────────────────────────────────────────────

    public record EarnRequest(@NotBlank String qrPayload, long amountCents,
                              Double lat, Double lon) {
        @Override public String toString() { return "EarnRequest[" + com.example.stemplekarte.service.QrPayload.maskiert(qrPayload) + "]"; }
    }
    public record RedeemRequest(@NotBlank String qrPayload, @NotBlank String rewardId,
                                Double lat, Double lon) {
        @Override public String toString() { return "RedeemRequest[" + com.example.stemplekarte.service.QrPayload.maskiert(qrPayload) + "]"; }
    }
    public record CorrectRequest(@NotBlank String qrPayload, Long amountCents, Long pointsX100,
                                 Double lat, Double lon) {
        @Override public String toString() { return "CorrectRequest[" + com.example.stemplekarte.service.QrPayload.maskiert(qrPayload) + "]"; }
    }
    public record UndoRequest(@NotBlank String qrPayload, @NotBlank String bookingId,
                              Double lat, Double lon) {
        @Override public String toString() { return "UndoRequest[" + com.example.stemplekarte.service.QrPayload.maskiert(qrPayload) + "]"; }
    }

    // ── Antwort ───────────────────────────────────────────────────────────
    //
    // Die Ansichtstypen liegen im PointsService und werden dort INNERHALB
    // der Transaktion gefuellt. Der Controller reicht sie nur weiter und
    // fasst selbst keine Entity mehr an - mit open-in-view: false wuerde
    // jeder Zugriff hier auf eine geschlossene Session treffen.

    public record PointsResponse(String customerCardId, String customerName,
                                 String cardId, String cardName,
                                 long pointsX100, String pointsText,
                                 String zielName, long fehlendX100, String fehlendText,
                                 boolean neuesZielErreicht,
                                 List<PointsService.RewardView> katalog,
                                 PointsService.BookingView letzteBuchung) {}

    // ── Routen ────────────────────────────────────────────────────────────

    @Operation(summary = "Einkauf buchen")
    @PostMapping("/earn")
    public PointsResponse earn(@Valid @RequestBody EarnRequest req, Authentication auth) {
        Staff staff = staffAus(auth);
        pruefeKarte(staff, req.qrPayload());
        com.example.stemplekarte.service.TarifPruefung.pruefeTestphase(staff.shop());
        pruefeStandort(staff, req.lat(), req.lon());
        var ergebnis = service.earn(req.qrPayload(), staff.shop(), req.amountCents(), staff.label(),
                ortFuer(staff, req.lat(), req.lon()));
        melden(ergebnis);
        return antwort(ergebnis);
    }

    @Operation(summary = "Praemie einloesen")
    @PostMapping("/redeem")
    public PointsResponse redeem(@Valid @RequestBody RedeemRequest req, Authentication auth) {
        Staff staff = staffAus(auth);
        pruefeKarte(staff, req.qrPayload());
        // Einloesen: Mitarbeiter, oder Aushilfe mit Schalter "Darf Prämien einlösen".
        if (!staff.token().darfEinloesen()) nurMitarbeiter(staff);
        pruefeStandort(staff, req.lat(), req.lon());
        var ergebnis = service.redeem(req.qrPayload(), staff.shop(), req.rewardId(), staff.label(),
                ortFuer(staff, req.lat(), req.lon()));
        melden(ergebnis);
        return antwort(ergebnis);
    }

    @Operation(summary = "Punkte von Hand korrigieren")
    @PostMapping("/correct")
    public PointsResponse correct(@Valid @RequestBody CorrectRequest req, Authentication auth) {
        Staff staff = staffAus(auth);
        pruefeKarte(staff, req.qrPayload());
        com.example.stemplekarte.service.TarifPruefung.pruefeTestphase(staff.shop());
        nurMitarbeiter(staff);
        pruefeStandort(staff, req.lat(), req.lon());
        var ergebnis = service.correct(req.qrPayload(), staff.shop(),
                req.amountCents(), req.pointsX100(), staff.label());
        melden(ergebnis);
        return antwort(ergebnis);
    }

    @Operation(summary = "Buchung zuruecknehmen")
    @PostMapping("/undo")
    public PointsResponse undo(@Valid @RequestBody UndoRequest req, Authentication auth) {
        Staff staff = staffAus(auth);
        pruefeKarte(staff, req.qrPayload());
        nurMitarbeiter(staff);
        pruefeStandort(staff, req.lat(), req.lon());
        var ergebnis = service.undo(req.qrPayload(), staff.shop(), req.bookingId(), staff.label());
        melden(ergebnis);
        return antwort(ergebnis);
    }

    // ── Helfer ────────────────────────────────────────────────────────────

    /** Laden und Geraetename. Das Token selbst bleibt hier - sein Wert ist
     *  die Zugangsberechtigung und hat in keiner Antwort etwas verloren. */
    private record Staff(Shop shop, String label, boolean aushilfe, com.example.stemplekarte.model.StaffToken token) {}

    // Kette: gilt die Karte in der Filiale dieses Geraets? Optional wie filialen.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.KartenGeltung kartenGeltung;

    private void pruefeKarte(Staff staff, String qrPayload) {
        if (kartenGeltung != null) kartenGeltung.pruefe(staff.shop(), staff.token().getOrtId(), qrPayload);
    }

    /** Filiale fuers Protokoll: Zuordnung des Zugangs, sonst Geraeteort, sonst Hauptstandort. */
    private String ortFuer(Staff staff, Double lat, Double lon) {
        return filialen != null
                ? filialen.ortFuer(staff.token(), staff.shop(), lat, lon)
                : staff.token().getOrtId();
    }

    /** Einloesen, Korrigieren, Zuruecknehmen: nicht fuer eine Aushilfe. */
    private void nurMitarbeiter(Staff staff) {
        if (staff.aushilfe()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    com.example.stemplekarte.model.StaffToken.NUR_MITARBEITER_TEXT);
        }
    }

    /**
     * Dieselbe Sperre wie beim Stempeln: ohne Ladenort oder ausserhalb des
     * Ladens keine Buchung. Auch Korrektur und Ruecknahme - sonst bliebe ein
     * Weg offen, auf dem sich Punkte ohne jede Ortspruefung verschieben lassen.
     */
    private void pruefeStandort(Staff staff, Double lat, Double lon) {
        if (!com.example.stemplekarte.service.StandortPflicht.darfScannen(
                staff.shop(), java.time.Instant.now())) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN,
                    com.example.stemplekarte.service.StandortPflicht.sperrText());
        }
        String geoSperre = geoPruefung.sperre(staff.shop(), staff.label(), lat, lon);
        if (geoSperre != null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN, geoSperre);
        }
    }

    private Staff staffAus(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof StaffTokenFilter.StaffPrincipal p)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Kein gueltiger Staff-Token");
        }
        if (p.staff().istKiosk()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    com.example.stemplekarte.model.StaffToken.NUR_PERSONAL_TEXT);
        }
        // Kette: an einer ausgeschalteten Filiale wird nicht gebucht.
        if (filialen != null && filialen.filialeAus(p.staff(), p.staff().getShop())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    com.example.stemplekarte.service.FilialenService.FILIALE_AUS);
        }
        if (filialen != null && filialen.standortFehlt(p.staff(), p.staff().getShop())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    com.example.stemplekarte.service.FilialenService.STANDORT_FEHLT);
        }
        return new Staff(p.staff().getShop(), p.staff().getLabel(), p.staff().istAushilfe(), p.staff());
    }

    private void melden(PointsService.PointsResult e) {
        notifier.nachPunkteAenderung(e.customerCardId(), e.pointsX100(),
                e.ziel() != null ? e.ziel().name() : null, e.fehlendX100());
        if (e.neuesZielErreicht()) {
            notifier.googleKarteVoll(e.customerCardId(), "Praemie verfuegbar");
        }
    }

    /**
     * Reines Umhaengen. Kein Datenbankzugriff, kein Entity-Zugriff: alles
     * ist im Dienst innerhalb der Transaktion fertig abgebildet worden.
     */
    private PointsResponse antwort(PointsService.PointsResult e) {
        return new PointsResponse(
                e.customerCardId(), e.customerName(),
                e.cardId(), e.cardName(),
                e.pointsX100(), e.pointsText(),
                e.ziel() != null ? e.ziel().name() : null,
                e.fehlendX100(), e.fehlendText(),
                e.neuesZielErreicht(),
                e.katalog(), e.booking());
    }
}
