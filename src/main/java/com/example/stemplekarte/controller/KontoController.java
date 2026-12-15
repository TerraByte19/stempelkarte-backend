package com.example.stemplekarte.controller;

import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.security.LoginAttemptService;
import com.example.stemplekarte.service.KontoLoeschung;
import com.example.stemplekarte.service.LadenLoeschService;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Map;

/**
 * Konto loeschen. /api/shop/** ist nur fuer ROLE_SHOP offen (SecurityConfig):
 * Mitarbeiter-Geraete und Filialen bekommen dort schon 403. Der
 * Support-Token des Betreibers traegt ebenfalls ROLE_SHOP und wird hier
 * abgewiesen.
 *
 * Ausser dem Satz braucht es das Passwort des Kontos: wer ein entsperrtes
 * Handy oder einen offenen Browser des Inhabers in der Hand hat, soll den
 * Laden nicht mit zwei Tipps abschalten koennen. Fehlversuche zaehlen wie
 * beim Login (LoginAttemptService), aber je Laden statt je IP: 10 falsche
 * Passwoerter, dann 10 Minuten 429.
 *
 * Demo-Laden, Laeden aus LOESCHUNG_GESCHUETZT und aus dem Admin-Ordner
 * "Intern" loescht nie eine Automatik (LadenLoeschService.festerSchutz):
 * schon der Antrag wird mit 400 und code KONTO_GESCHUETZT abgelehnt.
 */
@Tag(name = "Konto", description = "Konto des Ladens löschen")
@RestController
@RequestMapping("/api/shop/konto")
public class KontoController {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(KontoController.class);

    /** Falsches oder fehlendes Passwort: 400, nicht 401/403 (darauf meldet das Frontend ab). */
    public static final String PASSWORT_FALSCH = "Das Passwort stimmt nicht.";
    public static final String ZU_VIELE = "Zu viele falsche Passwörter. Bitte in einigen Minuten erneut versuchen.";
    public static final String GESCHUETZT = "Dieses Konto ist geschützt und lässt sich nicht selbst löschen. "
            + "Bitte wende dich an Stampit.";

    /** Geschuetzter Laden: 400 mit code KONTO_GESCHUETZT (GlobalExceptionHandler). */
    public static class Geschuetzt extends RuntimeException {
        public Geschuetzt() { super(GESCHUETZT); }
    }

    private final KontoLoeschung loeschung;
    private final JwtService jwt;
    private final PasswordEncoder passwoerter;
    private final LoginAttemptService versuche;
    private final LadenLoeschService sicherung;

    public KontoController(KontoLoeschung loeschung, JwtService jwt, PasswordEncoder passwoerter,
                           LoginAttemptService versuche, LadenLoeschService sicherung) {
        this.loeschung = loeschung;
        this.jwt = jwt;
        this.passwoerter = passwoerter;
        this.versuche = versuche;
        this.sicherung = sicherung;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.GuthabenService guthaben;

    /**
     * passwort: das Passwort des Kontos (Pflicht, seit es den Dialog mit Passwortfeld gibt).
     * guthabenCents: haben Kunden noch Guthaben, der Betrag, den der Inhaber
     * gesehen und bestaetigt hat. Fehlt er oder stimmt er nicht: 409
     * GUTHABEN_OFFEN mit offenCents.
     */
    public record LoeschenRequest(String bestaetigung, String passwort,
                                  @JsonDeserialize(using = GanzeCents.class) Long guthabenCents) {
        public LoeschenRequest(String bestaetigung, String passwort) { this(bestaetigung, passwort, null); }
    }

    @Operation(summary = "Konto löschen",
            description = "Nur der Inhaber. Body {\"bestaetigung\":\"LOESCHEN\",\"passwort\":\"...\"}. "
                    + "Falsches oder fehlendes Passwort: 400, nichts passiert; zu viele Fehlversuche: 429. "
                    + "Sperrt sofort, kündigt das Abo, löscht nach 30 Tagen endgültig. Antwort: loeschungAm.")
    @PostMapping("/loeschen")
    public Map<String, String> loeschen(@RequestBody(required = false) LoeschenRequest req, Authentication auth,
                                        @RequestHeader(value = "Authorization", required = false) String kopf) {
        if (jwt.isSupportKopf(kopf)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Im Support-Zugang lässt sich kein Konto löschen.");
        }
        if (req == null || !"LOESCHEN".equals(req.bestaetigung())) {
            throw new IllegalArgumentException("Bitte bestätige die Löschung.");
        }
        var shop = ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
        // Vor dem Passwort: kein Fehlversuch, und der Inhaber erfaehrt gleich, woran es liegt.
        String schutz = sicherung.festerSchutz(shop);
        if (schutz != null) {
            log.info("Konto loeschen fuer Laden {} abgelehnt: {}", shop.getId(), schutz);
            throw new Geschuetzt();
        }
        // Auch vor dem Passwort, aus demselben Grund. Der Antrag sperrt den
        // Laden nur; endgueltig geloescht wird er nie, solange Guthaben offen
        // ist (LoeschAufraeumer), und abbuchen geht bis dahin weiter.
        if (guthaben != null) {
            com.example.stemplekarte.service.GuthabenOffen.pruefe(guthaben.offenCents(shop.getId()), req.guthabenCents());
        }
        String schluessel = "konto-loeschen:" + shop.getId();
        if (versuche.isBlocked(schluessel)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, ZU_VIELE);
        }
        String passwort = req.passwort();
        if (passwort == null || passwort.isEmpty() || shop.getPasswordHash() == null
                || !passwoerter.matches(passwort, shop.getPasswordHash())) {
            versuche.loginFailed(schluessel);
            throw new IllegalArgumentException(PASSWORT_FALSCH);
        }
        versuche.loginSucceeded(schluessel);
        return Map.of("loeschungAm", loeschung.beantragen(shop.getId(), Instant.now()).toString());
    }
}
