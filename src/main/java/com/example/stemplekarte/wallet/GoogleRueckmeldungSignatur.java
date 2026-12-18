package com.example.stemplekarte.wallet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Prueft die Signatur einer Rueckmeldung von Google Wallet (Speichern/Loeschen).
 *
 * <p>Google empfiehlt dafuer Tink (PaymentMethodTokenRecipient mit
 * protocolVersion "ECv2SigningOnly", senderId "GooglePayPasses", recipientId =
 * Issuer-ID). Tink liegt hier nicht vor; das ist derselbe Ablauf mit
 * java.security, Schritt fuer Schritt nach Googles Beschreibung
 * (developers.google.com/pay/api/web/guides/resources/payment-data-cryptography,
 * "Signature verification"):
 * <ol>
 *   <li>protocolVersion muss "ECv2SigningOnly" sein.</li>
 *   <li>Zwischenschluessel: eine der Signaturen in intermediateSigningKey.signatures
 *       muss mit einem nicht abgelaufenen Wurzelschluessel von Google
 *       (https://pay.google.com/gp/m/issuer/keys, gleiche protocolVersion)
 *       ueber senderId, protocolVersion und signedKey stimmen.</li>
 *   <li>Der Zwischenschluessel (signedKey.keyExpiration) darf nicht abgelaufen sein.</li>
 *   <li>signature muss mit dem Zwischenschluessel ueber senderId, recipientId
 *       (unsere Issuer-ID), protocolVersion und signedMessage stimmen. Eine
 *       Nachricht an einen anderen Empfaenger faellt hier durch.</li>
 * </ol>
 * Jeder Teil geht als 4-Byte-Laenge (little-endian) plus UTF-8-Bytes in die
 * Signatur ein; ECDSA ueber P-256 mit SHA-256, Signaturen DER-kodiert.
 */
public final class GoogleRueckmeldungSignatur {

    public static final String SENDER_ID = "GooglePayPasses";
    public static final String PROTOKOLL = "ECv2SigningOnly";

    private GoogleRueckmeldungSignatur() {}

    /** Ungueltige Rueckmeldung. Der Grund ist ein kurzes Wort fuers Log, nie Inhalt der Nachricht. */
    public static final class Ungueltig extends Exception {
        private final boolean wurzel;

        Ungueltig(String grund) { this(grund, false); }

        Ungueltig(String grund, boolean wurzel) {
            super(grund, null, false, false);
            this.wurzel = wurzel;
        }

        /** Kein Wurzelschluessel passte - vielleicht hat Google seine Schluessel gewechselt. */
        public boolean wurzel() { return wurzel; }
    }

    /** Ein Wurzelschluessel von Google. */
    public record Schluessel(PublicKey key, long ablaufMillis) {}

    /**
     * Wurzelschluessel aus Googles Liste {"keys":[{"keyValue","protocolVersion","keyExpiration"}]}.
     * Nur ECv2SigningOnly mit Ablaufdatum (wie Tink); unlesbare Eintraege fallen weg.
     */
    public static List<Schluessel> wurzelnAusJson(String json, ObjectMapper mapper) throws Exception {
        List<Schluessel> out = new ArrayList<>();
        JsonNode keys = mapper.readTree(json).path("keys");
        if (!keys.isArray()) return out;
        for (JsonNode k : keys) {
            if (!PROTOKOLL.equals(k.path("protocolVersion").asText(null))) continue;
            try {
                long ablauf = Long.parseLong(k.path("keyExpiration").asText(""));
                out.add(new Schluessel(oeffentlicherSchluessel(k.path("keyValue").asText("")), ablauf));
            } catch (Exception e) {
                // unlesbarer Eintrag: ueberspringen
            }
        }
        return out;
    }

    /**
     * Prueft die Nachricht und gibt signedMessage zurueck (noch ungelesen).
     *
     * @param body        der rohe POST-Inhalt von Google
     * @param empfaenger  unsere Issuer-ID
     * @param wurzeln     Googles Wurzelschluessel
     * @param jetztMillis aktuelle Zeit
     */
    public static String pruefen(String body, String empfaenger, List<Schluessel> wurzeln, long jetztMillis,
                                 ObjectMapper mapper) throws Ungueltig {
        JsonNode t;
        try {
            t = mapper.readTree(body);
        } catch (Exception e) {
            throw new Ungueltig("kein-json");
        }
        if (t == null || !t.isObject()) throw new Ungueltig("kein-json");
        if (!PROTOKOLL.equals(text(t, "protocolVersion"))) throw new Ungueltig("protokoll");
        String signatur = text(t, "signature");
        String signedMessage = text(t, "signedMessage");
        JsonNode zwischen = t.path("intermediateSigningKey");
        String signedKey = text(zwischen, "signedKey");
        JsonNode zwischenSignaturen = zwischen.path("signatures");
        if (signatur == null || signedMessage == null || signedKey == null || !zwischenSignaturen.isArray()) {
            throw new Ungueltig("felder");
        }

        // 2. Zwischenschluessel von einem Wurzelschluessel unterschrieben?
        byte[] zwischenDaten = verketten(SENDER_ID, PROTOKOLL, signedKey);
        boolean zwischenOk = false;
        for (JsonNode s : zwischenSignaturen) {
            if (!s.isTextual()) continue;
            for (Schluessel w : wurzeln) {
                if (w.ablaufMillis() <= jetztMillis) continue;
                if (stimmt(w.key(), zwischenDaten, s.asText())) {
                    zwischenOk = true;
                    break;
                }
            }
            if (zwischenOk) break;
        }
        if (!zwischenOk) throw new Ungueltig("zwischenschluessel", true);

        // 3. Zwischenschluessel noch gueltig?
        PublicKey zwischenKey;
        try {
            JsonNode k = mapper.readTree(signedKey);
            long ablauf = Long.parseLong(k.path("keyExpiration").asText(""));
            if (ablauf <= jetztMillis) throw new Ungueltig("zwischenschluessel-abgelaufen");
            zwischenKey = oeffentlicherSchluessel(k.path("keyValue").asText(""));
        } catch (Ungueltig u) {
            throw u;
        } catch (Exception e) {
            throw new Ungueltig("zwischenschluessel-unlesbar");
        }

        // 4. Nachricht an uns, vom Zwischenschluessel unterschrieben?
        if (empfaenger == null || empfaenger.isBlank()) throw new Ungueltig("kein-empfaenger");
        if (!stimmt(zwischenKey, verketten(SENDER_ID, empfaenger, PROTOKOLL, signedMessage), signatur)) {
            throw new Ungueltig("signatur");
        }
        return signedMessage;
    }

    /** Laenge (4 Byte, little-endian) und UTF-8-Bytes je Teil, hintereinander. */
    static byte[] verketten(String... teile) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String teil : teile) {
            byte[] b = teil.getBytes(StandardCharsets.UTF_8);
            out.writeBytes(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(b.length).array());
            out.writeBytes(b);
        }
        return out.toByteArray();
    }

    private static boolean stimmt(PublicKey key, byte[] daten, String signaturBase64) {
        try {
            Signature v = Signature.getInstance("SHA256withECDSA");
            v.initVerify(key);
            v.update(daten);
            return v.verify(Base64.getDecoder().decode(signaturBase64));
        } catch (Exception e) {
            return false;
        }
    }

    static PublicKey oeffentlicherSchluessel(String base64) throws Exception {
        return KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
    }

    private static String text(JsonNode n, String feld) {
        JsonNode v = n.path(feld);
        return v.isTextual() ? v.asText() : null;
    }
}
