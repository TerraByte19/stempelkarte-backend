package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;

import java.text.Normalizer;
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
 * Schema (https://, mailto:), "www.", das @ und jeder Punkt, auf den kein
 * Leerzeichen folgt (evil.example wird zu "evil example"). Normale Namen
 * ("Café No. 5", "Isırık Döner", arabische Namen) bleiben unveraendert: dort
 * folgt auf einen Punkt ein Leerzeichen oder das Ende. Auch Telefonnummern
 * fallen weg, Handys machen sie antippbar. Dazu eine
 * Laengengrenze, damit kein ganzer Satz in den Betreff passt.
 *
 * Gilt NUR fuer selbst angemeldete Laeden ({@link #fuer(Shop)}). Die vom Admin
 * angelegten hat jemand von uns eingetragen, und dort hatte die Regel sichtbar
 * Namen veraendert ("No.1 Döner" wurde "No 1 Döner", lange Namen abgeschnitten).
 */
public final class LadenNameMail {

    static final int MAX = 40;
    private static final String ERSATZ = "Stampit";

    // Zeichen, die als Punkt durchgehen. NFKC macht aus den meisten schon '.'
    // (U+FF0E, U+2024, U+FE52), U+3002 und U+FF61 bleiben aber stehen - und
    // manche Clients verlinken internationale Domains damit.
    private static final String PUNKT = "[.\\u3002\\uFF0E\\uFF61\\uFE52\\u2024]";

    // Zeilenumbrueche und Steuerzeichen werden zum Leerzeichen.
    private static final Pattern STEUER = Pattern.compile("[\\p{Cc}\\u2028\\u2029]");
    // Unsichtbare Formatzeichen fallen ganz weg: mit einem Null-Breite-Leerzeichen
    // neben dem Punkt liesse sich die Punkt-Regel umgehen, RLO dreht die Schrift
    // um. ZWNJ/ZWJ (U+200C/D) bleiben - Emojis wie Koch-Emoji und persische
    // Schrift brauchen sie -, ausser direkt am Punkt (PUNKT_RAND).
    private static final Pattern FORMAT = Pattern.compile("[\\p{Cf}&&[^\\u200C\\u200D]]");
    // Kombinierende Zeichen und ZWNJ/ZWJ direkt vor oder nach einem Punkt:
    // "eviĺ.example" soll nicht als Name mit Akzent durchgehen.
    private static final Pattern PUNKT_RAND = Pattern.compile(
            "[\\p{Mn}\\p{Me}\\u200C\\u200D]+(?=" + PUNKT + ")|(?<=" + PUNKT + ")[\\p{Mn}\\p{Me}\\u200C\\u200D]+");
    private static final Pattern PUNKTAEHNLICH = Pattern.compile(PUNKT);
    private static final Pattern SCHEMA = Pattern.compile(
            // "Tel: 030 123" ist ein Name, "tel:030123" ein Link - nur ohne Leerzeichen dahinter.
            "(?i)[a-z][a-z0-9+.-]{0,15}:/+|\\b(?:mailto|tel|sms|javascript|data|file):(?=\\S)");
    private static final Pattern WWW = Pattern.compile("(?i)\\bwww\\d{0,3}\\.");
    // Ein Punkt bleibt nur vor Leerzeichen oder am Ende ("St. Pauli", "Café No. 5").
    // Jeder andere kann Teil einer Domain sein: "evil.example", "xn--bcher-kva.de",
    // aber auch "No.1" - bei selbst angemeldeten Laeden lieber ein Leerzeichen zu viel.
    private static final Pattern PUNKT_OHNE_LEER = Pattern.compile("\\.(?!\\s|$)");
    private static final Pattern AT = Pattern.compile("[@\\uFF20\\uFE6B]");
    // Telefonnummer: ab 7 Ziffern mit hoechstens 3 Trennzeichen dazwischen.
    // Handys machen daraus einen Anruf-Link ("Konto gesperrt, ruf 030 1234567 an").
    // Ein Komma trennt ("Hauptstr. 12, 10115 Berlin"). Kurze Zahlen bleiben: "24/7", "seit 1998", "Taxi 19410".
    private static final Pattern TELEFON = Pattern.compile("[+(]*\\p{Nd}(?:[^\\p{L}\\p{Nd},]{0,3}\\p{Nd}){6,}");
    private static final Pattern LEER = Pattern.compile("\\s+");

    private LadenNameMail() {}

    /**
     * Name fuer Mails dieses Ladens: selbst angemeldet = entschaerft
     * ({@link #sicher}), vom Admin angelegt = wie eingetragen (nur ohne
     * Zeilenumbrueche, die in Betreff und Absender nichts verloren haben).
     */
    public static String fuer(Shop shop) {
        if (shop == null) return ERSATZ;
        return fuer(shop.getName(), shop.getSelbstAngemeldetAm() != null);
    }

    /** Wie {@link #fuer(Shop)}, wenn nur Name und Herkunft bekannt sind (Zahlungs-Mail). */
    public static String fuer(String name, boolean selbstAngemeldet) {
        if (selbstAngemeldet) return sicher(name);
        return name == null ? null : STEUER.matcher(name).replaceAll(" ");
    }

    /** Entschaerfter Name; leer oder nichts uebrig = "Stampit". */
    public static String sicher(String name) {
        if (name == null) return ERSATZ;
        // Zuerst normalisieren: Vollbreite-Buchstaben, Vollbreite-Punkt und
        // Co. werden zu den gewohnten Zeichen, die die Regeln unten kennen.
        String n = Normalizer.normalize(name, Normalizer.Form.NFKC);
        n = STEUER.matcher(n).replaceAll(" ");
        n = FORMAT.matcher(n).replaceAll("");
        n = PUNKT_RAND.matcher(n).replaceAll("");
        n = PUNKTAEHNLICH.matcher(n).replaceAll(".");
        n = SCHEMA.matcher(n).replaceAll(" ");
        n = WWW.matcher(n).replaceAll(" ");
        n = PUNKT_OHNE_LEER.matcher(n).replaceAll(" ");
        n = AT.matcher(n).replaceAll(" ");
        n = LEER.matcher(n).replaceAll(" ");
        n = TELEFON.matcher(n).replaceAll(" ");
        n = LEER.matcher(n).replaceAll(" ").strip();
        if (n.isEmpty()) return ERSATZ;
        if (n.codePointCount(0, n.length()) > MAX) {
            // Nach Zeichen kuerzen, nicht nach char - sonst zerbricht ein Emoji.
            n = n.substring(0, n.offsetByCodePoints(0, MAX - 1)).strip() + "…";
        }
        return n;
    }
}
