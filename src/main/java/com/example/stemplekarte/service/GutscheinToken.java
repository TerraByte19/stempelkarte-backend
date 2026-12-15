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

    /** 404 bei allem, was kein Token sein kann. Der Wert selbst steht nie in der Meldung. */
    static String hash(String token) {
        if (token == null || !FORM.matcher(token).matches()) throw unbekannt();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static NoSuchElementException unbekannt() {
        return new NoSuchElementException("Diesen Link gibt es nicht.");
    }
}
