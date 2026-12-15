package com.example.stemplekarte.service;

/**
 * Pruefung von Inhaber und Anschrift des Ladens. An einer Stelle, weil drei
 * Wege sie setzen: Einrichtungs-Assistent, AGB-Dialog und Profil. Vorher
 * prueften nur der Assistent die Anschrift, und ein zweiter Weg haette eine
 * Adresse gespeichert, die das Frontend nicht mehr in Felder zerlegen kann.
 *
 * <p>Fehler sind IllegalArgumentException mit deutschem Text (400 ueber den
 * GlobalExceptionHandler). Das Frontend prueft dasselbe vorher selbst und
 * zeigt eigene Texte in der Sprache des Ladens.
 */
public final class LadenAngaben {

    public static final int INHABER_MIN = 2;
    public static final int INHABER_MAX = 100;

    private LadenAngaben() {}

    /** Vor- und Nachname des Inhabers, Steuerzeichen raus, Leerraum zusammengefasst. */
    public static String inhaber(String wert) {
        String w = sauber(wert);
        // Mindestens ein Buchstabe: "--" oder "12" bestimmt keinen Menschen.
        if (w.length() < INHABER_MIN || w.length() > INHABER_MAX || w.codePoints().noneMatch(Character::isLetter)) {
            throw new IllegalArgumentException("Bitte trag den Namen des Inhabers ein (Vor- und Nachname).");
        }
        return w;
    }

    /** "Strasse Nr, PLZ Ort" - so zerlegt das Frontend sie wieder (adressTeile). */
    public static String adresse(String strasse, String plz, String ort) {
        String s = feld(strasse, 3, 100, "Straße und Hausnummer");
        String p = feld(plz, 4, 10, "Postleitzahl");
        if (!p.matches("[0-9A-Za-z -]{4,10}")) {
            throw new IllegalArgumentException("Bitte prüfe die Postleitzahl.");
        }
        String o = feld(ort, 2, 60, "Ort");
        return s + ", " + p + " " + o;
    }

    /** Wurde ueberhaupt etwas zur Anschrift geschickt? */
    public static boolean adresseGeschickt(String strasse, String plz, String ort) {
        return !sauber(strasse).isEmpty() || !sauber(plz).isEmpty() || !sauber(ort).isEmpty();
    }

    static String feld(String wert, int min, int max, String name) {
        String w = sauber(wert);
        if (w.length() < min || w.length() > max) {
            throw new IllegalArgumentException("Bitte prüfe das Feld „" + name + "“.");
        }
        return w;
    }

    static String sauber(String wert) {
        return wert == null ? "" : wert.replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").strip();
    }
}
