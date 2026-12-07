package com.example.stemplekarte.service;

import java.util.regex.Pattern;

/**
 * Laden-Name, wie er in Mails steht (Betreff, Absender-Name, Text, Markenband).
 *
 * Seit der Selbst-Anmeldung kann jeder einen Laden anlegen und den Namen frei
 * waehlen. Die Bestaetigungs-Mail einer Karte geht an jede Adresse, die am
 * Laden eingetippt wird - mit einem Laden "Konto gesperrt: evil.example/x"
 * haette man ueber unsere Absenderadresse Phishing-Text an Fremde schicken
 * koennen (Review 07.12.). HTML war schon entschaerft, Links nicht: Gmail und
 * Outlook machen aus "evil.example/x" von selbst einen klickbaren Link.
 *
 * Deshalb hier alles weg, was ein Mail-Client als Link oder Adresse erkennt:
 * Schema (https://, mailto:), "www.", der Punkt zwischen zwei Wortzeichen
 * (evil.example wird zu "evil example") und das @. Normale Namen ("Café No. 5",
 * "Isırık Döner", arabische Namen) bleiben unveraendert: dort folgt auf einen
 * Punkt ein Leerzeichen. Dazu eine Laengengrenze, damit kein ganzer Satz in
 * den Betreff passt.
 */
public final class LadenNameMail {

    static final int MAX = 40;
    private static final String ERSATZ = "Stampit";

    // Auch die Zeichen, die als Punkt durchgehen (z.B. U+3002): manche
    // Clients verlinken internationale Domains damit.
    private static final String PUNKT = "[.\\u3002\\uFF0E\\uFF61\\u2024]";

    // Zeilenumbrueche und Steuerzeichen werden zum Leerzeichen.
    private static final Pattern STEUER = Pattern.compile("[\\p{Cc}\\u2028\\u2029]");
    // Unsichtbare Zeichen fallen ganz weg: mit einem Null-Breite-Leerzeichen
    // vor dem Punkt liesse sich die Punkt-Regel umgehen, RLO dreht die Schrift
    // um. ZWJ/ZWNJ bleiben: die brauchen Emojis und manche Schriften.
    private static final Pattern UNSICHTBAR =
            Pattern.compile("[\\u200B\\u200E\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF]");
    private static final Pattern SCHEMA = Pattern.compile(
            // "Tel: 030 123" ist ein Name, "tel:030123" ein Link - nur ohne Leerzeichen dahinter.
            "(?i)[a-z][a-z0-9+.-]{0,15}:/+|\\b(?:mailto|tel|sms|javascript|data|file):(?=\\S)");
    private static final Pattern WWW = Pattern.compile("(?i)\\bwww\\d{0,3}" + PUNKT);
    private static final Pattern PUNKT_IM_WORT =
            Pattern.compile("(?<=[\\p{L}\\p{N}])" + PUNKT + "(?=[\\p{L}\\p{N}])");
    private static final Pattern AT = Pattern.compile("[@\\uFF20\\uFE6B]");
    private static final Pattern LEER = Pattern.compile("\\s+");

    private LadenNameMail() {}

    /** Entschaerfter Name; leer oder nichts uebrig = "Stampit". */
    public static String sicher(String name) {
        if (name == null) return ERSATZ;
        String n = STEUER.matcher(name).replaceAll(" ");
        n = UNSICHTBAR.matcher(n).replaceAll("");
        n = SCHEMA.matcher(n).replaceAll(" ");
        n = WWW.matcher(n).replaceAll(" ");
        n = PUNKT_IM_WORT.matcher(n).replaceAll(" ");
        n = AT.matcher(n).replaceAll(" ");
        n = LEER.matcher(n).replaceAll(" ").strip();
        if (n.isEmpty()) return ERSATZ;
        if (n.codePointCount(0, n.length()) > MAX) {
            // Nach Zeichen kuerzen, nicht nach char - sonst zerbricht ein Emoji.
            n = n.substring(0, n.offsetByCodePoints(0, MAX - 1)).strip() + "…";
        }
        return n;
    }
}
