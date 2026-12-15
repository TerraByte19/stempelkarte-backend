package com.example.stemplekarte.service;

import com.example.stemplekarte.i18n.Texts;

/**
 * Cent-Betraege als Text. Nur Ganzzahlen: ein double kaeme bei 0,1 + 0,2
 * ins Schwimmen, und hier geht es um das Geld der Kunden.
 */
public final class Geld {

    private Geld() {}

    /** "13,50 €" - fuer das Personal, die Laden-Oberflaeche ist deutsch. */
    public static String text(long cents) {
        return text(Texts.STANDARD, cents);
    }

    /** In der Sprache des Kunden: Englisch "€13.50", sonst "13,50 €". Ziffern bleiben lateinisch. */
    public static String text(String lang, long cents) {
        String vorzeichen = cents < 0 ? "-" : "";
        long c = Math.abs(cents);
        long euro = c / 100;
        String rest = (c % 100 < 10 ? "0" : "") + c % 100;
        return "en".equals(Texts.norm(lang))
                ? vorzeichen + "€" + euro + "." + rest
                : vorzeichen + euro + "," + rest + " €";
    }
}
