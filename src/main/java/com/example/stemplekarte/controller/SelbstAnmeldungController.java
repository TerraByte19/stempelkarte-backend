package com.example.stemplekarte.controller;

import com.example.stemplekarte.security.ClientIp;
import com.example.stemplekarte.service.SelbstAnmeldungService;
import com.example.stemplekarte.service.SelbstAnmeldungService.AnmeldeFehler;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

/**
 * Selbst-Anmeldung eines Ladens auf der Website (SelbstAnmeldungService).
 * Ohne Login: /api/public/** ist in der SecurityConfig freigegeben.
 *
 * <p>IP fuer die Drosseln ueber ClientIp: CF-Connecting-IP, sonst die LETZTE
 * Adresse aus X-Forwarded-For. Die erste setzt der Aufrufer selbst - damit
 * lief vorher jede IP-Drossel ins Leere.
 *
 * <p>Schalter SELBST_ANMELDUNG_AKTIV aus: GET sagt aktiv=false, alles
 * andere 404. Die Website fragt GET und zeigt den Weg zur Anmeldung nur bei
 * aktiv=true - ein aelteres Backend ohne diesen Endpunkt zeigt also auch nichts.
 */
@Tag(name = "Selbst-Anmeldung", description = "Laden meldet sich selbst an, mit Bestaetigungs-Mail")
@RestController
@RequestMapping("/api/public/anmeldung")
public class SelbstAnmeldungController {

    private static final Logger log = LoggerFactory.getLogger(SelbstAnmeldungController.class);

    private final SelbstAnmeldungService service;

    public SelbstAnmeldungController(SelbstAnmeldungService service) {
        this.service = service;
    }

    // website = Honigtopf, wie im Kontaktformular: nur Bots fuellen es aus.
    // Kein Passwort: das legt erst fest, wer den Link aus dem Postfach oeffnet
    // (siehe SelbstAnmeldungService). Ein mitgeschicktes Feld wird ignoriert.
    // zustimmung = Haken "AGB und AVV", Pflicht (400 ZUSTIMMUNG). Gespeichert wird er hier nicht.
    public record AnmeldenRequest(String name, String email, String language, String website,
                                  Boolean zustimmung) {}

    public record ErneutRequest(String email) {}

    public record LinkRequest(String token) {}

    // zustimmung = derselbe Haken noch einmal hinter dem Link. Pflicht (400
    // ZUSTIMMUNG), und nur dieser wird gespeichert: erst hier ist die E-Mail bewiesen.
    // unternehmer = eigener Haken "als Unternehmer", Pflicht (400 UNTERNEHMER).
    // Neu und trotzdem Pflicht: die Anmeldung gibt es nur auf der Website, nie
    // in der App, und sie ist aus, bis AGB und AVV feststehen.
    // language = Sprache der Oberflaeche beim Klick, fuer den Nachweis.
    public record BestaetigenRequest(String token, String password, Boolean zustimmung,
                                     Boolean unternehmer, String language) {}

    @Operation(summary = "Ist die Selbst-Anmeldung eingeschaltet? Mit den Fassungen von AGB und AVV",
            description = "aktiv nur mit Schalter UND gesetzten Fassungen. Das Frontend zeigt die Haken "
                    + "nur, wenn agbVersion/avvVersion zu seinen Texten passen.")
    @GetMapping
    public Map<String, Object> stand() {
        boolean aktiv = service.istAktiv();
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("aktiv", aktiv);
        m.put("agbVersion", aktiv ? service.agbVersion() : null);
        m.put("avvVersion", aktiv ? service.avvVersion() : null);
        return m;
    }

    @Operation(summary = "Anmelden: schickt eine Mail mit Bestaetigungs-Link",
            description = "Antwortet immer gleich, auch wenn es die E-Mail schon gibt. "
                    + "zustimmung=true (AGB, AVV, Datenschutz) ist Pflicht, sonst 400 ZUSTIMMUNG.")
    @PostMapping
    public Map<String, Object> anmelden(@RequestBody AnmeldenRequest req, HttpServletRequest http) {
        if (req.website() != null && !req.website().isBlank()) {
            // Honigtopf: der Bot soll nicht merken, dass er erkannt wurde.
            // Ist der Schalter aus, aber trotzdem 404 wie fuer alle.
            if (!service.istAktiv()) throw new AnmeldeFehler(404, "AUS", "Die Anmeldung ist gerade nicht möglich.");
            log.info("[ANMELDUNG] verworfen (Honigtopf)");
            return Map.of("ok", true);
        }
        service.anmelden(req.name(), req.email(), req.language(), Boolean.TRUE.equals(req.zustimmung()),
                ClientIp.schluessel(http), Instant.now());
        return Map.of("ok", true);
    }

    @Operation(summary = "Bestaetigungs-Link nochmal schicken")
    @PostMapping("/erneut")
    public Map<String, Object> erneut(@RequestBody ErneutRequest req, HttpServletRequest http) {
        service.erneut(req.email(), ClientIp.schluessel(http), Instant.now());
        return Map.of("ok", true);
    }

    @Operation(summary = "Link pruefen, bevor das Passwort festgelegt wird",
            description = "POST statt GET: der Link soll nicht in Zugriffs-Logs stehen.")
    @PostMapping("/link")
    public Map<String, Object> link(@RequestBody LinkRequest req, HttpServletRequest http) {
        SelbstAnmeldungService.LinkStand l = service.link(req.token(), ClientIp.schluessel(http), Instant.now());
        return Map.of("email", l.email(), "name", l.name());
    }

    @Operation(summary = "Link bestaetigen und Passwort festlegen: legt den Laden an und meldet ihn an",
            description = "Antwort wie beim Login (token, shopId, name, rolle). zustimmung=true "
                    + "(AGB und AVV) und unternehmer=true sind Pflicht; gespeichert werden beide "
                    + "Fassungen mit Zeitpunkt, E-Mail, Sprache und Haken-Text (ZustimmungNachweis).")
    @PostMapping("/bestaetigen")
    public Map<String, Object> bestaetigen(@RequestBody BestaetigenRequest req, HttpServletRequest http) {
        SelbstAnmeldungService.Bestaetigt b = service.bestaetigen(req.token(), req.password(),
                Boolean.TRUE.equals(req.zustimmung()), Boolean.TRUE.equals(req.unternehmer()), req.language(),
                ClientIp.schluessel(http), Instant.now());
        return Map.of("token", b.token(), "shopId", b.shopId(), "name", b.name(),
                "rolle", "SHOP", "gratisMonat", b.gratisMonat());
    }

    @ExceptionHandler(AnmeldeFehler.class)
    public ResponseEntity<Map<String, Object>> fehler(AnmeldeFehler e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage(), "fehler", e.code()));
    }
}
