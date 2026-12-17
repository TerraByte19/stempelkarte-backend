package com.example.stemplekarte.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.NoSuchElementException;
import java.util.regex.Pattern;

/**
 * Schluessel in den Gutschein-Links: 32 Byte Zufall, base64url. Wer einen
 * hat, hat das Geld - deshalb steht in der Datenbank nur der Hash, und ein
 * Token taucht in keinem Log und keiner Fehlermeldung auf.
 *
 * SHA-256 ohne Salz reicht: 256 Bit Zufall lassen sich nicht durchprobieren
 * (anders als ein Passwort), und der Hash muss sich nachschlagen lassen.
 */
final class GutscheinToken {

    private static final SecureRandom ZUFALL = new SecureRandom();
    private static final Pattern FORM = Pattern.compile("[A-Za-z0-9_-]{43}");

    private GutscheinToken() {}

    static String neu() {
        byte[] b = new byte[32];
        ZUFALL.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    /** Null bei allem, was kein Token sein kann. */
    static String form(String token) {
        return token != null && FORM.matcher(token).matches() ? token : null;
    }

    /** 404 bei allem, was kein Token sein kann. Der Wert selbst steht nie in der Meldung. */
    static String hash(String token) {
        if (token == null || !FORM.matcher(token).matches()) throw unbekannt();
        return sha256(token);
    }

    /**
     * Hash zum Wiederhol-Schluessel eines Browsers. Der Vorgang steckt mit
     * drin: ein Schluessel von "Verschenken" taugt nicht fuer "Fuer mich".
     * Null, wenn keiner mitkam oder er keiner sein kann - dann eben ohne.
     */
    static String wiederholHash(String vorgang, String schluessel) {
        return schluessel == null || !FORM.matcher(schluessel).matches() ? null : sha256(vorgang + ":" + schluessel);
    }

    /** In konstanter Zeit. Fehlt einer der beiden, passt es nie. */
    static boolean gleich(String a, String b) {
        return a != null && b != null && MessageDigest.isEqual(a.getBytes(StandardCharsets.US_ASCII),
                b.getBytes(StandardCharsets.US_ASCII));
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static NoSuchElementException unbekannt() {
        return new NoSuchElementException("Diesen Link gibt es nicht.");
    }
}
