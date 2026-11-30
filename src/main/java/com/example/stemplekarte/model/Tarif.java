package com.example.stemplekarte.model;

import java.util.Locale;

/**
 * Frueher Basic/Pro/Kette. Seit 2026-11 gibt es einen Tarif: jeder Laden hat
 * alle Funktionen, der Preis kommt aus service.Preis. Geblieben ist nur der
 * Schalter KETTE (Filial-Unterkonten, vom Admin gesetzt). BASIC und PRO
 * stehen noch in alten Zeilen der Spalte shops.tarif und verhalten sich gleich.
 */
public enum Tarif {
    BASIC, PRO, KETTE;

    /** Ohne Eintrag in der Datenbank. */
    public static final Tarif STANDARD = PRO;

    /** Fruehere Pro-Funktionen. Nur noch als Name fuer Stand und Meldungen. */
    public enum Funktion {
        KAMPAGNEN, AUTO_NACHRICHTEN, AUTOMATIONEN, TAGESANGEBOT, NEWSLETTER, API, FILIALEN
    }

    /** Ein Tarif: jede Funktion fuer jeden. Bleibt, weil viele Stellen fragen. */
    public boolean erlaubt(Funktion f) {
        return true;
    }

    /** Keine Kundengrenze mehr; die Kartenstufe steht in service.Preis. */
    public Integer kundenGrenze() {
        return null;
    }

    /** Aus dem Admin-Panel. Unbekannt -> IllegalArgumentException (400). */
    public static Tarif von(String roh) {
        if (roh == null || roh.isBlank()) throw new IllegalArgumentException("Bitte einen Tarif wählen");
        try {
            return valueOf(roh.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unbekannter Tarif: " + roh.trim());
        }
    }
}
