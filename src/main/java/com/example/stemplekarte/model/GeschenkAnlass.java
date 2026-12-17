package com.example.stemplekarte.model;

import java.time.LocalDate;
import java.time.Month;
import java.util.Locale;

/**
 * Anlass zum Geschenk, den der Schenkende beim Verschenken waehlen kann. Nur
 * diese feste Liste, nie freier Text: der Wert sucht nur aus, welche kleine
 * Feier nach dem Auspacken laeuft. Kein Anlass (null) = Automatisch, dann
 * entscheidet das Datum beim Oeffnen.
 *
 * Keine personenbezogene Angabe: sagt nichts ueber Schenkenden oder
 * Beschenkten, nur welche Animation kommt.
 */
public enum GeschenkAnlass {
    GEBURTSTAG, LIEBE, WEIHNACHTEN, SILVESTER, OSTERN, HALLOWEEN, DANKE;

    /** Die Feier ohne Anlass und ohne passenden Tag. */
    public static final String KONFETTI = "konfetti";

    /**
     * Was die Seite schickt. Leer oder "AUTO" = Automatisch (null). Alles
     * ausser der Liste wird abgelehnt (400), der Text kommt nie in eine
     * Meldung: er stammt aus einer offenen Anfrage.
     */
    public static GeschenkAnlass aus(String wert) {
        if (wert == null || wert.isBlank() || "AUTO".equals(wert)) return null;
        for (GeschenkAnlass a : values()) if (a.name().equals(wert)) return a;
        throw new IllegalArgumentException("Unbekannter Anlass.");
    }

    /** Name der Feier fuer die Seite (feier.js / feier.css), immer einer aus der festen Liste. */
    public String feier() { return name().toLowerCase(Locale.ROOT); }

    /**
     * Gewaehlt geht vor. Sonst nach dem Tag, an dem das Geschenk geoeffnet
     * wird (Berlin): 31.12. und 1.1. Feuerwerk, 1. bis 26.12. Schnee,
     * Palmsonntag bis Ostermontag Ostern, 31.10. Halloween, sonst Konfetti.
     */
    public static String feier(GeschenkAnlass gewaehlt, LocalDate heute) {
        if (gewaehlt != null) return gewaehlt.feier();
        if (heute == null) return KONFETTI;
        int tag = heute.getDayOfMonth();
        Month monat = heute.getMonth();
        if ((monat == Month.DECEMBER && tag == 31) || (monat == Month.JANUARY && tag == 1)) return SILVESTER.feier();
        if (monat == Month.DECEMBER && tag <= 26) return WEIHNACHTEN.feier();
        if (monat == Month.OCTOBER && tag == 31) return HALLOWEEN.feier();
        LocalDate ostern = ostersonntag(heute.getYear());
        if (!heute.isBefore(ostern.minusDays(7)) && !heute.isAfter(ostern.plusDays(1))) return OSTERN.feier();
        return KONFETTI;
    }

    /** Ostersonntag nach dem gregorianischen Kalender (Algorithmus von Meeus/Jones/Butcher). */
    static LocalDate ostersonntag(int jahr) {
        int a = jahr % 19, b = jahr / 100, c = jahr % 100, d = b / 4, e = b % 4;
        int f = (b + 8) / 25, g = (b - f + 1) / 3, h = (19 * a + b - d - g + 15) % 30;
        int i = c / 4, k = c % 4, l = (32 + 2 * e + 2 * i - h - k) % 7;
        int m = (a + 11 * h + 22 * l) / 451;
        int monat = (h + l - 7 * m + 114) / 31, tag = (h + l - 7 * m + 114) % 31 + 1;
        return LocalDate.of(jahr, monat, tag);
    }
}
