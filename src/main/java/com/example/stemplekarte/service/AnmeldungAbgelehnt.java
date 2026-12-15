package com.example.stemplekarte.service;

/**
 * Passwort stimmt, der Zugang ist trotzdem zu. Nur wer das Passwort kennt,
 * bekommt das gesagt - allen anderen wuerde es verraten, dass es das Konto
 * gibt. Deshalb nie vor der Passwortpruefung werfen.
 *
 * Bleibt eine IllegalArgumentException: aeltere Apps kennen Status 400 und den
 * Text. Der code ist neu, daran erkennt das Frontend den Grund.
 */
public class AnmeldungAbgelehnt extends IllegalArgumentException {

    public static final String KONTO_DEAKTIVIERT = "KONTO_DEAKTIVIERT";
    public static final String LOGIN_GESPERRT = "LOGIN_GESPERRT";
    public static final String FILIALE_AUS = "FILIALE_AUS";

    private final String code;

    public AnmeldungAbgelehnt(String code, String text) {
        super(text);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
