package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.GoogleRueckmeldungNonce;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.GoogleRueckmeldungNonceRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Rueckmeldung von Google Wallet: der Kunde hat eine Karte gespeichert (save)
 * oder geloescht (del). Google schickt das an die Adresse aus callbackOptions
 * der Klasse (GoogleWalletService#rueckmeldungFuer), signiert
 * (GoogleRueckmeldungSignatur). Ergebnis ist der Merker
 * CustomerCard.googleGespeichert - damit weiss WalletKnopf auf Android, ob die
 * Karte wirklich in der Wallet liegt, statt nur, ob der Knopf gedrueckt wurde.
 *
 * <p>Nachrichtenformat (developers.google.com/wallet/retail/loyalty-cards/use-cases/
 * use-callbacks-for-saves-and-deletions): signedMessage ist JSON mit classId,
 * objectId (beide "issuerId.xxx"), expTimeMillis (danach ungueltig),
 * eventType "save"/"del" und nonce (gegen doppelte Zustellung).
 *
 * <p>Abgelehnt (UNGUELTIG, nichts geaendert): falsche Signatur, anderer
 * Empfaenger, abgelaufen, fremde Klasse/Objekt, unbekannter eventType.
 * Angenommen, aber ohne Wirkung: doppelte nonce, Karte unbekannt (geloescht,
 * Testkarte aus dem Editor), Klasse passt nicht zur Karte, oder schon eine
 * neuere Meldung da. Ins Log kommen nie Kunden- oder Kartennummern.
 */
@Service
public class GoogleRueckmeldung {

    private static final Logger log = LoggerFactory.getLogger(GoogleRueckmeldung.class);

    /** Pfad des Endpunkts (GoogleRueckmeldungController, SecurityConfig, robots.txt). */
    public static final String PFAD = "/api/google-wallet/rueckmeldung";

    /** Groesser ist keine Nachricht von Google (die sind unter 2 KB). */
    static final int MAX_LAENGE = 16 * 1024;

    public enum Ergebnis { UEBERNOMMEN, DOPPELT, VERALTET, UNBEKANNT, UNGUELTIG, NICHT_BEREIT }

    private final AppProperties props;
    private final CustomerCardRepository kundenkarten;
    private final GoogleRueckmeldungNonceRepository nonces;
    private final GoogleRueckmeldungSchluessel schluessel;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper = new ObjectMapper();
    private LongSupplier uhr = System::currentTimeMillis;

    public GoogleRueckmeldung(AppProperties props, CustomerCardRepository kundenkarten,
                              GoogleRueckmeldungNonceRepository nonces, GoogleRueckmeldungSchluessel schluessel,
                              PlatformTransactionManager transaktionen) {
        this.props = props;
        this.kundenkarten = kundenkarten;
        this.nonces = nonces;
        this.schluessel = schluessel;
        this.tx = new TransactionTemplate(transaktionen);
    }

    /** Nur fuer Tests. */
    void uhr(LongSupplier uhr) { this.uhr = uhr; }

    private record Nachricht(String classId, String objectId, boolean gespeichert, long ablauf, String nonce) {}

    /** Verarbeitet den rohen POST-Inhalt von Google. */
    public Ergebnis verarbeiten(String body) {
        Nachricht n;
        try {
            n = lesen(body);
        } catch (GoogleRueckmeldungSignatur.Ungueltig u) {
            // Googles Schluessel nicht geholt (Kaltstart, Google nicht erreichbar):
            // 503, damit Google die Meldung spaeter noch einmal schickt.
            if (schluessel.aktuelle().isEmpty()) {
                log.warn("[GOOGLE-RUECKMELDUNG] keine Schluessel von Google - spaeter noch einmal");
                return Ergebnis.NICHT_BEREIT;
            }
            log.warn("[GOOGLE-RUECKMELDUNG] abgelehnt: {}", u.getMessage());
            return Ergebnis.UNGUELTIG;
        }
        Ergebnis e = tx.execute(s -> uebernehmen(n));
        log.info("[GOOGLE-RUECKMELDUNG] {} {}", n.gespeichert() ? "save" : "del", e);
        return e;
    }

    private Nachricht lesen(String body) throws GoogleRueckmeldungSignatur.Ungueltig {
        if (body == null || body.isBlank()) throw new GoogleRueckmeldungSignatur.Ungueltig("leer");
        if (body.length() > MAX_LAENGE) throw new GoogleRueckmeldungSignatur.Ungueltig("zu-gross");
        String issuerId = props.google() != null ? props.google().issuerId() : null;
        String inhalt = geprueft(body, issuerId);

        JsonNode m;
        try {
            m = mapper.readTree(inhalt);
        } catch (Exception e) {
            throw new GoogleRueckmeldungSignatur.Ungueltig("nachricht-kein-json");
        }
        String classId = text(m, "classId");
        String objectId = text(m, "objectId");
        String typ = text(m, "eventType");
        String nonce = text(m, "nonce");
        Long ablauf = zahl(m.path("expTimeMillis"));
        if (classId == null || objectId == null || typ == null || nonce == null || nonce.isEmpty() || ablauf == null) {
            throw new GoogleRueckmeldungSignatur.Ungueltig("nachricht-felder");
        }
        if (ablauf <= uhr.getAsLong()) throw new GoogleRueckmeldungSignatur.Ungueltig("abgelaufen");
        String eigen = issuerId + ".";
        if (!classId.startsWith(eigen) || !objectId.startsWith(eigen)) {
            throw new GoogleRueckmeldungSignatur.Ungueltig("fremde-klasse");
        }
        boolean gespeichert = switch (typ) {
            case "save" -> true;
            case "del" -> false;
            default -> throw new GoogleRueckmeldungSignatur.Ungueltig("eventtype");
        };
        return new Nachricht(classId, objectId, gespeichert, ablauf, nonce);
    }

    /** Signatur pruefen; passt kein Wurzelschluessel, einmal frisch holen und noch einmal. */
    private String geprueft(String body, String issuerId) throws GoogleRueckmeldungSignatur.Ungueltig {
        try {
            return GoogleRueckmeldungSignatur.pruefen(body, issuerId, schluessel.aktuelle(), uhr.getAsLong(), mapper);
        } catch (GoogleRueckmeldungSignatur.Ungueltig u) {
            if (!u.wurzel() || !schluessel.neuLaden()) throw u;
            return GoogleRueckmeldungSignatur.pruefen(body, issuerId, schluessel.aktuelle(), uhr.getAsLong(), mapper);
        }
    }

    private Ergebnis uebernehmen(Nachricht n) {
        String hash = sha256(n.nonce());
        if (nonces.existsById(hash)) return Ergebnis.DOPPELT;
        // Gleichzeitig dieselbe nonce: der zweite scheitert hier am
        // Primaerschluessel, bekommt 500, und Googles naechster Versuch ist DOPPELT.
        nonces.saveAndFlush(new GoogleRueckmeldungNonce(hash, Instant.ofEpochMilli(n.ablauf())));

        String issuerId = props.google().issuerId();
        String kartenId = n.objectId().substring(issuerId.length() + 1).replace('_', '-');
        Optional<CustomerCard> karte = kundenkarten.findById(kartenId);
        if (karte.isEmpty() || !GoogleWalletService.objektId(issuerId, karte.get().getId()).equals(n.objectId())) {
            return Ergebnis.UNBEKANNT;
        }
        if (!GoogleWalletService.klassenId(issuerId, karte.get().getCard()).equals(n.classId())) {
            log.warn("[GOOGLE-RUECKMELDUNG] Klasse passt nicht zur Karte, nichts geaendert");
            return Ergebnis.UNBEKANNT;
        }
        int z = kundenkarten.googleRueckmeldung(karte.get().getId(), n.gespeichert(),
                Instant.ofEpochMilli(n.ablauf()), Instant.ofEpochMilli(uhr.getAsLong()));
        return z > 0 ? Ergebnis.UEBERNOMMEN : Ergebnis.VERALTET;
    }

    /** Taeglich: nonces, deren Nachricht abgelaufen ist (mit einem Tag Puffer). */
    @Scheduled(cron = "0 25 4 * * *", zone = "Europe/Berlin")
    public void aufraeumen() {
        int weg = nonces.loescheAbgelaufene(Instant.ofEpochMilli(uhr.getAsLong()).minus(Duration.ofDays(1)));
        if (weg > 0) log.info("[GOOGLE-RUECKMELDUNG] {} alte nonces geloescht", weg);
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String text(JsonNode n, String feld) {
        JsonNode v = n.path(feld);
        return v.isTextual() ? v.asText() : null;
    }

    // Google beschreibt expTimeMillis als Zahl; als Text geschickt geht es auch.
    private static Long zahl(JsonNode v) {
        if (v.isIntegralNumber()) return v.asLong();
        if (v.isTextual()) {
            try {
                return Long.parseLong(v.asText());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }
}
