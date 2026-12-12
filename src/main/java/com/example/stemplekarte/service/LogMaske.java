package com.example.stemplekarte.service;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * E-Mail-Adressen fuer das Log kuerzen: "anna@gmail.com" -> "a***@gmail.com".
 *
 * Die Datenschutzerklaerung sagt: im Log stehen keine Kundennamen, E-Mail-
 * Adressen nur gekuerzt. Vorher schrieb EmailService jede Empfaengeradresse
 * voll ins Log, bei Fehlern dazu die Meldung des Mailservers - und die
 * nennt die Adresse oft noch einmal. Deshalb gibt es auch text().
 */
public final class LogMaske {

    private LogMaske() {}

    private static final Pattern ADRESSE =
            Pattern.compile("[A-Za-z0-9._%+'-]+@([A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+)");

    /** Eine Adresse: erstes Zeichen, "***", Domain. Ohne "@" nur "***", null bleibt "-". */
    public static String mail(String adresse) {
        if (adresse == null || adresse.isBlank()) return "-";
        String a = adresse.strip();
        int at = a.lastIndexOf('@');
        if (at <= 0) return "***";
        return a.charAt(0) + "***" + a.substring(at);
    }

    /** Freier Text (Fehlermeldung): jede Adresse darin gekuerzt. */
    public static String text(String s) {
        if (s == null) return null;
        Matcher m = ADRESSE.matcher(s);
        StringBuilder b = new StringBuilder();
        while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(mail(m.group())));
        m.appendTail(b);
        return b.toString();
    }
}
