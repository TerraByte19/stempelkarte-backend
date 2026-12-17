package com.example.stemplekarte.service;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Zahlcode der Guthabenkarte, der Inhalt ihres QR-Codes ("SG:" + Code).
 *
 * Neu (ab 17.12.2026): 16 Byte SecureRandom (128 Bit), Base32 nach RFC 4648
 * in Grossbuchstaben ohne Auffuellung, 26 Zeichen aus A-Z und 2-7. Mit "SG:"
 * liegt alles im Alphanumerik-Zeichensatz des QR-Codes: der Code wird
 * kleiner (Version 2 statt 4 bei Stufe M) und liest sich im Wallet so leicht
 * wie die Stempelkarte. 128 Bit lassen sich nicht durchprobieren, und falsche
 * Codes drosselt der Server ohnehin je Geraet.
 *
 * Alt: 32 Byte base64url, 43 Zeichen. Liegt auf allen bisher ausgegebenen
 * Karten und gilt weiter; ausgetauscht wird er nur beim Ersetzen der Karte.
 *
 * Gross- und Kleinschreibung: manche Scanner liefern Kleinbuchstaben. Der
 * neue Code kennt nur Grossbuchstaben, deshalb wird er beim Lesen gross
 * gemacht. Der alte bleibt Zeichen fuer Zeichen, bei base64url ist "a" nicht "A".
 */
final class ZahlCode {

    static final int LAENGE = 26;
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final SecureRandom ZUFALL = new SecureRandom();
    private static final Pattern NEU = Pattern.compile("[A-Za-z2-7]{" + LAENGE + "}");
    private static final Pattern ALT = Pattern.compile("[A-Za-z0-9_-]{43}");

    private ZahlCode() {}

    static String neu() {
        byte[] b = new byte[16];
        ZUFALL.nextBytes(b);
        return base32(b);
    }

    /** Der Code so, wie er gespeichert ist. Null bei allem, was keiner sein kann. */
    static String form(String code) {
        if (code == null) return null;
        if (NEU.matcher(code).matches()) return code.toUpperCase(Locale.ROOT);
        return ALT.matcher(code).matches() ? code : null;
    }

    /** RFC 4648, ohne "=" am Ende. */
    static String base32(byte[] daten) {
        StringBuilder out = new StringBuilder((daten.length * 8 + 4) / 5);
        int puffer = 0, bits = 0;
        for (byte x : daten) {
            puffer = (puffer << 8) | (x & 0xFF);
            bits += 8;
            while (bits >= 5) {
                bits -= 5;
                out.append(ALPHABET.charAt((puffer >> bits) & 31));
            }
            puffer &= (1 << bits) - 1;
        }
        if (bits > 0) out.append(ALPHABET.charAt((puffer << (5 - bits)) & 31));
        return out.toString();
    }
}
