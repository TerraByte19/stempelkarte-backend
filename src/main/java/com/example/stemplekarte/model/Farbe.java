package com.example.stemplekarte.model;

import java.util.regex.Pattern;

/**
 * Kartenfarben (#RRGGBB) beim Speichern und beim Lesen.
 *
 * Live-Fund 12.12.: in der Datenbank stand ' #8C0A0D' (Leerzeichen vorne,
 * so aus einem Eingabefeld kopiert). ApplePassService#hexToRgb sah kein '#'
 * am Anfang und gab den Wert roh weiter - Apple verlangt rgb(...) und nahm
 * fuer die Beschriftung still seine Standardfarbe. Deshalb: beim Speichern
 * trimmen und pruefen, beim Lesen trimmen und bei Unsinn auf den Standard
 * fallen. Alte Werte in der Datenbank heilt das Lesen, ohne Migration.
 */
public final class Farbe {

    private static final Pattern HEX6 = Pattern.compile("#[0-9A-Fa-f]{6}");
    private static final Pattern HEX3 = Pattern.compile("#[0-9A-Fa-f]{3}");

    private Farbe() {}

    /**
     * Fuer das Speichern: null oder leer = null (Feld bleibt unveraendert),
     * sonst getrimmt als #RRGGBB. #RGB wird ausgeschrieben. Alles andere ist
     * ein Fehler (400), statt still einen kaputten Wert abzulegen.
     */
    public static String pruefe(String wert) {
        if (wert == null || wert.isBlank()) return null;
        String f = wert.strip();
        if (HEX6.matcher(f).matches()) return f;
        if (HEX3.matcher(f).matches()) {
            return "#" + f.charAt(1) + f.charAt(1) + f.charAt(2) + f.charAt(2) + f.charAt(3) + f.charAt(3);
        }
        throw new IllegalArgumentException("Farbe muss im Format #RRGGBB sein");
    }

    /**
     * Fuer optionale Farben im Apple-Pass: null oder leer bleibt null (das Feld
     * fehlt im Pass, Apple nimmt seine eigene Farbe - so war es vor 19ad268),
     * gueltig getrimmt, nur Unsinn faellt auf den Standard. Wirft nie.
     */
    public static String optional(String wert, String standard) {
        if (wert == null || wert.isBlank()) return null;
        return oder(wert, standard);
    }

    /** Fuer das Lesen: gueltiger Wert getrimmt, sonst der Standard. Wirft nie. */
    public static String oder(String wert, String standard) {
        try {
            String f = pruefe(wert);
            return f != null ? f : standard;
        } catch (IllegalArgumentException e) {
            return standard;
        }
    }
}
