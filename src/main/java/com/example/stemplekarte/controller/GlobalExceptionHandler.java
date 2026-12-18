package com.example.stemplekarte.controller;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.util.DisconnectedClientHelper;

import java.util.Map;
import java.util.NoSuchElementException;

@ControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    // Diese drei tragen bewusste, fuer den Nutzer gedachte Fachmeldungen
    // ("Karte nicht gefunden" etc.) — die duerfen nach aussen.
    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> handleNotFound(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleBadRequest(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", e.getMessage()));
    }

    // Tablet (KioskService): 400, dazu ein code, wenn der Kunde unbekannt ist -
    // dann zeigt das Tablet den Text in seiner eigenen Sprache.
    @ExceptionHandler(com.example.stemplekarte.service.KioskService.Ablehnung.class)
    public ResponseEntity<Map<String, String>> handleKiosk(com.example.stemplekarte.service.KioskService.Ablehnung e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getCode() == null
                ? Map.of("error", e.getMessage())
                : Map.of("error", e.getMessage(), "code", e.getCode()));
    }

    // Bean-Validation (@Valid) -> 400 mit lesbarer Feldmeldung statt generischem 500
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, String>> handleValidation(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .map(fe -> fe.getField() + ": " + fe.getDefaultMessage())
                .findFirst()
                .orElse("Ungueltige Eingabe");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", msg));
    }

    // Kaputtes JSON oder falscher Typ (Text statt Zahl): 400 statt "interner Fehler".
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> handleUnlesbar(
            org.springframework.http.converter.HttpMessageNotReadableException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", "Ungültige Eingabe"));
    }

    // Pflicht-Parameter fehlt (z. B. POST /mail/unsubscribe ohne t) oder hat den
    // falschen Typ: Fehler des Aufrufers, 400 ohne Stacktrace. Vorher landete das
    // im generischen Handler unten als 500 mit ERROR im Log (Retest 12.12.).
    // JSON fest gesetzt, damit die Antwort nicht am Accept-Kopf scheitert.
    @ExceptionHandler({org.springframework.web.bind.MissingServletRequestParameterException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    public ResponseEntity<Map<String, String>> handleParameter(Exception e) {
        log.debug("Ungueltiger Parameter: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", "Ungültige Eingabe"));
    }

    // Testphase samt Schonfrist vorbei (gesperrt): 402 mit code, damit das
    // Frontend den Sperr-Hinweis zeigen kann. Bewusst NICHT 403: darauf loggt das Frontend
    // (src/api.js) den Laden aus.
    @ExceptionHandler(com.example.stemplekarte.service.TarifPruefung.Gesperrt.class)
    public ResponseEntity<Map<String, String>> handleTarif(com.example.stemplekarte.service.TarifPruefung.Gesperrt e) {
        return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED).body(Map.of(
                "error", e.getMessage(),
                "code", "TARIF",
                "funktion", e.getFunktion().name()));
    }

    // E-Mail-Versand fuer diesen Laden aus (Admin).
    @ExceptionHandler(com.example.stemplekarte.service.TarifPruefung.MailsAus.class)
    public ResponseEntity<Map<String, String>> handleMailsAus(com.example.stemplekarte.service.TarifPruefung.MailsAus e) {
        return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED).body(Map.of(
                "error", e.getMessage(),
                "code", "MAILS_AUS"));
    }

    // Gratis-Testphase vorbei: Scanner und Laden-Seiten zeigen die Meldung.
    @ExceptionHandler(com.example.stemplekarte.service.TarifPruefung.TestVorbei.class)
    public ResponseEntity<Map<String, String>> handleTestVorbei(com.example.stemplekarte.service.TarifPruefung.TestVorbei e) {
        return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED).body(Map.of(
                "error", e.getMessage(),
                "code", "TEST_VORBEI"));
    }

    // Konto loeschen fuer einen geschuetzten Laden (Demo, LOESCHUNG_GESCHUETZT,
    // Ordner "Intern"): 400 mit code, nicht 403 (darauf meldet das Frontend ab).
    @ExceptionHandler(KontoController.Geschuetzt.class)
    public ResponseEntity<Map<String, String>> handleKontoGeschuetzt(KontoController.Geschuetzt e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of(
                "error", e.getMessage(),
                "code", "KONTO_GESCHUETZT"));
    }

    // Laden loeschen, obwohl Kunden dort noch Guthaben haben: 409 mit Betrag,
    // der Dialog fragt damit nach.
    @ExceptionHandler(com.example.stemplekarte.service.GuthabenOffen.class)
    public ResponseEntity<Map<String, Object>> handleGuthabenOffen(com.example.stemplekarte.service.GuthabenOffen e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "error", e.getMessage(),
                "code", com.example.stemplekarte.service.GuthabenOffen.CODE,
                "offenCents", e.getOffenCents()));
    }

    // Am Scanner nicht erlaubt, im Dashboard schon. Nicht 403, siehe oben.
    @ExceptionHandler(com.example.stemplekarte.service.NurInhaber.class)
    public ResponseEntity<Map<String, String>> handleNurInhaber(com.example.stemplekarte.service.NurInhaber e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "error", e.getMessage(),
                "code", com.example.stemplekarte.service.NurInhaber.CODE));
    }

    // Tagesgrenze, die der Laden selbst festgelegt hat. 409 wie NurInhaber:
    // auf 403 meldet das Dashboard ab. code und restCents wie bei der alten
    // Grenze des Ladens, die Scanner von vor dem 17.12. kennen.
    @ExceptionHandler(com.example.stemplekarte.service.GuthabenTagesgrenze.Erreicht.class)
    public ResponseEntity<Map<String, Object>> handleTagesgrenze(com.example.stemplekarte.service.GuthabenTagesgrenze.Erreicht e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "error", e.getMessage(),
                "code", e.getCode(),
                "restCents", e.getRestCents(),
                "grenzeCents", e.getGrenzeCents()));
    }

    // Guthaben nur im Laden (GuthabenStandort). 403 wie die Standort-Sperre beim
    // Stempeln; der Scanner liest es mit fetch und meldet darauf nicht ab.
    @ExceptionHandler(com.example.stemplekarte.service.GuthabenStandort.class)
    public ResponseEntity<Map<String, Object>> handleGuthabenStandort(com.example.stemplekarte.service.GuthabenStandort e) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("error", e.getMessage());
        body.put("code", e.getGrund().name());
        if (e.getEntfernungMeter() != null) body.put("entfernungMeter", e.getEntfernungMeter());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(body);
    }

    // Gutschein-Link verbraucht, gesperrt oder abgelaufen: 410 mit code, den
    // Text in der Sprache des Kunden setzt die Seite.
    @ExceptionHandler(com.example.stemplekarte.service.GutscheinService.Vorbei.class)
    public ResponseEntity<Map<String, String>> handleGutscheinVorbei(com.example.stemplekarte.service.GutscheinService.Vorbei e) {
        return ResponseEntity.status(HttpStatus.GONE).header("Cache-Control", "no-store").body(Map.of(
                "error", e.getMessage(),
                "code", e.getGrund().name()));
    }

    // Name des Schenkenden geht nicht: die Seite sagt in der Sprache des Kunden, warum.
    @ExceptionHandler(com.example.stemplekarte.service.GutscheinService.NameUngueltig.class)
    public ResponseEntity<Map<String, String>> handleGeschenkName(com.example.stemplekarte.service.GutscheinService.NameUngueltig e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).header("Cache-Control", "no-store").body(Map.of(
                "error", e.getMessage(),
                "code", "NAME"));
    }

    // Name des Kunden beim Gutschein-Verkauf fehlt oder geht nicht: der Scanner sagt es in seiner Sprache.
    @ExceptionHandler(com.example.stemplekarte.service.GutscheinService.KundenNameUngueltig.class)
    public ResponseEntity<Map<String, String>> handleKundenName(
            com.example.stemplekarte.service.GutscheinService.KundenNameUngueltig e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of(
                "error", e.getMessage(),
                "code", e.getCode()));
    }

    // Gutschein stornieren, den der Kunde schon abgeholt hat: 409, code = sein Status.
    @ExceptionHandler(com.example.stemplekarte.service.GutscheinService.NichtStornierbar.class)
    public ResponseEntity<Map<String, String>> handleNichtStornierbar(com.example.stemplekarte.service.GutscheinService.NichtStornierbar e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "error", e.getMessage(),
                "code", e.getStatus().name()));
    }

    // Stripe nicht erreichbar oder Fehler von Stripe. Die Meldung von Stripe
    // bleibt im Log; nach aussen geht ein allgemeiner Satz. 502: Stripe
    // wiederholt eine Meldung, die so beantwortet wird.
    @ExceptionHandler(com.example.stemplekarte.service.StripeFehler.class)
    public ResponseEntity<Map<String, String>> handleStripe(com.example.stemplekarte.service.StripeFehler e) {
        log.warn("Stripe-Fehler: status={} code={} meldung={}", e.getStatus(), e.getCode(), e.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                "error", "Die Zahlungsseite ist gerade nicht erreichbar. Bitte versuch es gleich nochmal."));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> handleConflict(IllegalStateException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(com.example.stemplekarte.service.AnmeldungAbgelehnt.class)
    public ResponseEntity<Map<String, String>> handleAnmeldung(com.example.stemplekarte.service.AnmeldungAbgelehnt e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", e.getMessage(), "code", e.getCode()));
    }

    @ExceptionHandler(ZuVieleVersuche.class)
    public ResponseEntity<Map<String, Object>> handleZuVieleVersuche(ZuVieleVersuche e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", String.valueOf(e.getWartenSekunden()))
                .body(Map.of("error", e.getReason(), "wartenSekunden", e.getWartenSekunden()));
    }

    // Bewusst gesetzte Status-Codes durchreichen. Ohne diesen Handler faengt
    // der generische unten auch ResponseStatusException ab — ein sauberes
    // 401 "Kein gueltiger Staff-Token" kam dann als 500 "interner Fehler" an
    // und war von einem echten Absturz nicht zu unterscheiden.
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> handleStatus(ResponseStatusException e) {
        String msg = e.getReason() != null ? e.getReason() : e.getStatusCode().toString();
        return ResponseEntity.status(e.getStatusCode()).body(Map.of("error", msg));
    }

    // Adresse, die es hier nicht gibt: 404 statt "interner Fehler". Ohne diesen
    // Handler faengt der generische unten auch Springs NoResourceFoundException ab.
    // Bewusst OHNE "error": daran erkennt das Frontend (src/lib/nfcLink.js,
    // adminArchiv.js) "diese Funktion kennt der Server noch nicht" im Unterschied
    // zu "Karte nicht gefunden". JSON fest gesetzt, damit die Antwort nicht
    // am Accept-Kopf scheitert (Aufruf im Browser, Bilder).
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Map<String, String>> handleUnbekannteAdresse(NoResourceFoundException e) {
        log.debug("Unbekannte Adresse: {} {}", e.getHttpMethod(), e.getResourcePath());
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("code", "ADRESSE_UNBEKANNT"));
    }

    // Der Browser hat die Verbindung getrennt (Seite zu, Handy ohne Netz), bevor
    // die Antwort fertig war. Kein Fehler bei uns, und antworten kann man
    // niemandem mehr: nichts schreiben, nur leise vermerken.
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void handleVerbindungWeg(AsyncRequestNotUsableException e) {
        log.debug("Verbindung vom Browser getrennt: {}", e.getMessage());
    }

    // Alles Unerwartete: intern mit Stacktrace loggen, nach aussen NUR eine
    // generische Meldung — keine internen Details / e.getMessage() mehr leaken.
    //
    // Sonderfall laufende Antwort (SSE-Stream text/event-stream, schon etwas
    // gesendet, asynchrone Anfrage; Render-Log 11.12., Kunde schliesst die
    // Kartenseite):
    // - Abbruch durch den Browser (ClientAbortException, "Broken pipe",
    //   "Connection reset", auch verpackt): nur DEBUG, keine Antwort.
    // - Sonst bleibt es ERROR, aber ohne JSON: eine Map passt nicht in den
    //   Stream, Spring warf dann zusaetzlich HttpMessageNotWritableException
    //   ("No converter ... Map1 with preset Content-Type 'text/event-stream'").
    //   Ist noch nichts gesendet, wenigstens Status 500 - EventSource gibt bei
    //   nicht-200 auf statt endlos neu zu verbinden, das Polling laeuft weiter.
    // Die Abbruch-Pruefung NUR hier: der Helfer durchsucht die ganze
    // Ursachenkette. Bricht mitten in einer normalen Anfrage die DB-Verbindung
    // ab (SQLException mit Ursache EOFException / "Broken pipe", Postgres-
    // Neustart), waere das sonst ein leises 200 mit leerem Rumpf statt 500.
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, String>> handleGeneric(Exception e, HttpServletRequest request,
                                                             HttpServletResponse response) {
        boolean streamLaeuft = antwortLaeuftSchon(response);
        if ((streamLaeuft || istAsynchron(request))
                && DisconnectedClientHelper.isClientDisconnectedException(e)) {
            log.debug("Verbindung vom Browser getrennt: {}", e.toString());
            return null;
        }
        log.error("Unerwarteter Fehler", e);
        if (streamLaeuft) {
            if (!response.isCommitted()) {
                response.setStatus(HttpStatus.INTERNAL_SERVER_ERROR.value());
            }
            return null;
        }
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", "Ein interner Fehler ist aufgetreten."));
    }

    private static boolean antwortLaeuftSchon(HttpServletResponse response) {
        String typ = response.getContentType();
        return response.isCommitted()
                || (typ != null && typ.startsWith(MediaType.TEXT_EVENT_STREAM_VALUE));
    }

    private static boolean istAsynchron(HttpServletRequest request) {
        return request.getDispatcherType() == DispatcherType.ASYNC || request.isAsyncStarted();
    }
}
