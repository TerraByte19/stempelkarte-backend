package com.example.stemplekarte.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.repository.CustomerCardRepository;

import java.util.NoSuchElementException;
import java.util.regex.Pattern;

/**
 * Der Inhalt des Kunden-QR-Codes: Kunde und Karte, sonst nichts.
 *
 * Lag zweimal wortgleich in CustomerService (processScan, resetCard). Der
 * Punkte-Dienst braucht dasselbe, deshalb hier an einer Stelle. Die
 * Fehlermeldungen erscheinen dem Personal im Scanner und sind feste Texte:
 * nie die Eingabe, nie Parserdetails. Bis 12/2026 haengte parse die
 * Jackson-Meldung an, und die zitiert die Eingabe - ein nackter Zahlcode ohne
 * "SG:" stand so Zeichen fuer Zeichen in der Antwort.
 *
 * Zwei Formen:
 * - kurz (neu): "SK:" + Kundenkarten-ID, z. B. SK:CC-1A2B3C4D. Kleiner
 *   QR-Code mit groben Punkten, liest sich auch bei Sonne und Sprung im Glas.
 *   Verraet ausserdem die Kunden-ID nicht mehr.
 * - lang (alt): {"cid":"...","cardId":"..."}. Liegt auf allen bisher
 *   ausgegebenen Karten und wird dauerhaft weiter gelesen.
 *
 * Die Guthabenkarte hat eine dritte Form, "SG:" + Zahlcode. Die Kundenkarten-ID
 * taugt dort nicht: sie steht in Webhooks, Listen, Logs und als Seriennummer im
 * Wallet, und wer den QR-Inhalt kennt, kann bezahlen. Nur der GuthabenService
 * liest diese Form (zahlCode); parse und kurzeId lehnen sie ab, damit kein
 * Stempelweg sie je als "unlesbar" samt Inhalt in eine Meldung schreibt.
 */
public record QrPayload(String customerId, String cardId) {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    public static final String KURZ = "SK:";
    public static final String GUTHABEN = "SG:";
    private static final Pattern KARTEN_ID = Pattern.compile("[A-Za-z0-9_-]{1,60}");
    private static final Pattern GUTHABEN_FORM = Pattern.compile("(?i)(?<![A-Za-z0-9])SG:");
    // Irgendwo im Text, nicht nur am Anfang: fuers Maskieren zaehlt jede Stelle.
    private static final Pattern GUTHABEN_STELLE = Pattern.compile("(?i)SG:\\s*\\S*");
    // Ein Zahlcode ohne "SG:" (abgetippt, Scanner-App schneidet den Vorsatz ab).
    // Alt (base64url): ab 43 Zeichen am Stueck, damit auch Code plus Tippfehler
    // verschwindet. Die laengste ID in einem QR-Code (CUST- + UUID) hat 41 und
    // bleibt lesbar.
    private static final Pattern NACKTER_CODE = Pattern.compile("(?<![A-Za-z0-9_-])[A-Za-z0-9_-]{43,}");
    // Neu (Base32, 26 Zeichen): ab 26 Buchstaben und Ziffern am Stueck, auch
    // klein geschrieben und mit Tippfehler. IDs bleiben lesbar: ihre Teile
    // zwischen den Bindestrichen sind hoechstens 20 Zeichen lang (CC- + 20).
    private static final Pattern NACKTER_NEUER_CODE = Pattern.compile("[A-Za-z0-9]{" + ZahlCode.LAENGE + ",}");
    public static final String UNGUELTIG = "Ungueltiger QR-Code";

    /** Inhalt des QR-Codes auf der Wallet-Karte (kurze Form). Nicht fuer Guthabenkarten. */
    public static String fuer(CustomerCard cc) {
        if (cc.getCard() != null && cc.getCard().isBalance()) {
            throw new IllegalStateException("Guthabenkarten zeigen ihren Zahlcode, nicht die Kartennummer");
        }
        return KURZ + cc.getId();
    }

    public static String fuerGuthaben(String zahlCode) { return GUTHABEN + zahlCode; }

    public static boolean istGuthaben(String qrPayload) {
        return qrPayload != null && GUTHABEN_FORM.matcher(qrPayload).find();
    }

    /**
     * Der Zahlcode einer Guthabenkarte, so wie er gespeichert ist (ZahlCode.form:
     * der neue in Grossbuchstaben, der alte unveraendert). Null = andere Form.
     * Der Wert steht nie in der Meldung.
     */
    static String zahlCode(String qrPayload) {
        if (!istGuthaben(qrPayload)) return null;
        String roh = qrPayload.trim();
        String code = ZahlCode.form(roh.regionMatches(true, 0, GUTHABEN, 0, GUTHABEN.length())
                ? roh.substring(GUTHABEN.length()).trim() : "");
        if (code == null) throw new IllegalArgumentException(UNGUELTIG);
        return code;
    }

    /** Fuer Logs und toString: der Zahlcode ist Geld, alles andere bleibt lesbar. Auch ohne "SG:". */
    public static String maskiert(String qrPayload) {
        if (qrPayload == null) return null;
        String ohneSg = GUTHABEN_STELLE.matcher(qrPayload).replaceAll("SG:***");
        String ohneAlten = NACKTER_CODE.matcher(ohneSg).replaceAll("***");
        return NACKTER_NEUER_CODE.matcher(ohneAlten).replaceAll("***");
    }

    private static void keineGuthabenkarte(String qrPayload) {
        if (istGuthaben(qrPayload)) throw new IllegalArgumentException(GuthabenRegeln.NICHT_STEMPELN);
    }

    /**
     * Die Kundenkarten-ID aus der kurzen Form, null bei der langen Form.
     * Ohne Datenbank: der Kiosk sperrt damit die Zeile, BEVOR er etwas laedt.
     */
    public static String kurzeId(String qrPayload) {
        keineGuthabenkarte(qrPayload);
        String roh = qrPayload == null ? "" : qrPayload.trim();
        if (!roh.regionMatches(true, 0, KURZ, 0, KURZ.length())) return null;
        String id = roh.substring(KURZ.length()).trim();
        if (!KARTEN_ID.matcher(id).matches()) {
            throw new IllegalArgumentException(UNGUELTIG);
        }
        return id;
    }

    /** Liest beide Formen; die kurze braucht die Datenbank. */
    public static QrPayload parse(String qrPayload, CustomerCardRepository repo) {
        String id = kurzeId(qrPayload);
        if (id == null) return parse(qrPayload == null ? "" : qrPayload.trim());
        CustomerCard cc = repo.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Karte nicht gefunden"));
        if (cc.getCustomer() == null || cc.getCard() == null) {
            throw new NoSuchElementException("Karte nicht gefunden");
        }
        return new QrPayload(cc.getCustomer().getId(), cc.getCard().getId());
    }


    public static QrPayload parse(String qrPayload) {
        keineGuthabenkarte(qrPayload);
        String customerId;
        String cardId;
        try {
            JsonNode node = MAPPER.readTree(qrPayload);
            customerId = node.path("cid").asText();
            cardId = node.path("cardId").asText();
        } catch (Exception e) {
            // Fester Text, ohne e: die Jackson-Meldung zitiert die Eingabe.
            throw new IllegalArgumentException(UNGUELTIG);
        }
        if (customerId.isBlank() || cardId.isBlank()) {
            throw new IllegalArgumentException("QR enthaelt keine Kunden- oder Karten-ID");
        }
        return new QrPayload(customerId, cardId);
    }
}
