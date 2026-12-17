package com.example.stemplekarte.service;

import com.example.stemplekarte.model.GuthabenKonto;
import com.example.stemplekarte.model.Gutschein;

import java.lang.Character.UnicodeScript;
import java.text.Normalizer;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Name und Nachricht zum Geschenk: Fremdtext, den eine andere Person auf einer
 * Seite mit dem Logo des Ladens liest. Er darf sich nicht als Laden oder
 * Stampit ausgeben und die Seite nicht verunstalten, deshalb:
 * - Unsichtbares, Steuerzeichen und Richtungs-Umschalter raus. Auch Postgres
 *   nimmt kein NUL an.
 * - Hoechstens eine Leerzeile am Stueck und wenige Zeichen uebereinander.
 * - Ein Name ist ein Name: mit Buchstabe oder Ziffer und ohne "Stampit".
 *
 * Nicht einfach alles Unsichtbare loeschen: ZWJ haelt Emojis zusammen
 * (Familie, Regenbogenfahne), ZWNJ trennt persische Woerter richtig, und in
 * indischen Schriften bestimmen beide, welcher Buchstabe da steht. Sie bleiben
 * genau dort, wo sie etwas bewirken.
 *
 * Escapen muss trotzdem die Seite. Alles in einem Durchgang, ohne regulaere
 * Ausdruecke: die Anfrage ist offen, und ihr Text kann beliebig lang sein.
 */
final class GeschenkText {

    private static final int ZWNJ = 0x200C, ZWJ = 0x200D, TEXTFORM = 0xFE0E, EMOJIFORM = 0xFE0F;

    /** Arabisch mit Schadda, Vokal und kleinem Alif braucht drei, Koranschrift auch vier. */
    private static final int ZEICHEN_UEBEREINANDER = 4;

    /** Schriften, in denen ZWJ und ZWNJ die Form der Buchstaben bestimmen. */
    private static final Set<UnicodeScript> MIT_VERBINDERN = EnumSet.of(UnicodeScript.ARABIC, UnicodeScript.SYRIAC,
            UnicodeScript.NKO, UnicodeScript.MONGOLIAN, UnicodeScript.ADLAM, UnicodeScript.DEVANAGARI,
            UnicodeScript.BENGALI, UnicodeScript.GURMUKHI, UnicodeScript.GUJARATI, UnicodeScript.ORIYA,
            UnicodeScript.TAMIL, UnicodeScript.TELUGU, UnicodeScript.KANNADA, UnicodeScript.MALAYALAM,
            UnicodeScript.SINHALA, UnicodeScript.KHMER, UnicodeScript.MYANMAR);

    /** Sieht aus wie ein Buchstabe aus "stampit". l und i zaehlen als dasselbe. */
    private static final Map<Integer, Character> SIEHT_AUS_WIE = Map.ofEntries(
            aus('s', "ѕꜱ5$"), aus('t', "тτᴛ7+"), aus('a', "аαɑᴀ4@"), aus('m', "мμᴍ"), aus('p', "рρᴘ"), aus('i', "іιıɪӏl1!|"))
            .entrySet().stream().flatMap(e -> e.getValue().codePoints().mapToObj(c -> Map.entry(c, e.getKey())))
            .collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));

    private GeschenkText() {}

    private static Map.Entry<Character, String> aus(char buchstabe, String aehnlich) { return Map.entry(buchstabe, aehnlich); }

    /** Null, wenn nichts Sichtbares uebrig bleibt: der Name ist freiwillig. */
    static String name(String roh) {
        String t = sauber(roh, GuthabenKonto.VON_MAX, "Der Name", false);
        if (t == null) return null;
        if (t.codePoints().noneMatch(Character::isLetterOrDigit)) {
            throw new GutscheinService.NameUngueltig("Der Name braucht mindestens einen Buchstaben oder eine Ziffer.");
        }
        if (nenntStampit(t)) throw new GutscheinService.NameUngueltig("Der Name darf nicht \"Stampit\" enthalten.");
        return t;
    }

    /**
     * Name des Kunden beim Verkauf: Pflicht, und dieselben Regeln wie beim
     * Namen zum Geschenk - er steht spaeter auf der Wallet-Karte, neben dem
     * Logo des Ladens. Jeder Fehler mit eigenem code, der Scanner sagt ihn
     * in seiner Sprache.
     */
    static String kundenName(String roh) {
        String t;
        try {
            t = sauber(roh, Integer.MAX_VALUE, "Der Name", false);
        } catch (IllegalArgumentException kaputt) {
            throw new GutscheinService.KundenNameUngueltig(GutscheinService.KundenNameUngueltig.UNGUELTIG,
                    kaputt.getMessage());
        }
        if (t == null) {
            throw new GutscheinService.KundenNameUngueltig(GutscheinService.KundenNameUngueltig.FEHLT,
                    "Bitte den Namen des Kunden eintragen.");
        }
        if (t.length() > Gutschein.KUNDEN_NAME_MAX) {
            throw new GutscheinService.KundenNameUngueltig(GutscheinService.KundenNameUngueltig.ZU_LANG,
                    "Der Name darf höchstens " + Gutschein.KUNDEN_NAME_MAX + " Zeichen haben.");
        }
        if (t.codePoints().noneMatch(Character::isLetterOrDigit)) {
            throw new GutscheinService.KundenNameUngueltig(GutscheinService.KundenNameUngueltig.UNGUELTIG,
                    "Der Name braucht mindestens einen Buchstaben oder eine Ziffer.");
        }
        if (nenntStampit(t)) {
            throw new GutscheinService.KundenNameUngueltig(GutscheinService.KundenNameUngueltig.UNGUELTIG,
                    "Der Name darf nicht \"Stampit\" enthalten.");
        }
        return t;
    }

    static String nachricht(String roh) {
        return sauber(roh, GuthabenKonto.NACHRICHT_MAX, "Die Nachricht", true);
    }

    private static String sauber(String s, int max, String feld, boolean zeilen) {
        if (s == null) return null;
        StringBuilder out = new StringBuilder(Math.min(s.length(), 1024));
        int buchstabe = 0;     // letztes Zeichen, das fuer sich steht
        int letztes = 0;       // letztes Zeichen ueberhaupt, ohne Emoji-/Textform
        int uebereinander = 0;
        for (int i = 0, cp; i < s.length(); i += Character.charCount(cp)) {
            cp = s.codePointAt(i);
            if (cp >= 0xD800 && cp <= 0xDFFF) throw new IllegalArgumentException(feld + " enthält ein kaputtes Zeichen.");
            if (cp == '\r' && i + 1 < s.length() && s.charAt(i + 1) == '\n') continue;

            if (umbruch(cp) || leer(cp)) {
                if (zeilen && umbruch(cp)) neueZeile(out);
                // Im Namen genau ein Leerzeichen, in der Nachricht so viele wie getippt.
                else if (out.length() > 0 && (zeilen || out.charAt(out.length() - 1) != ' ')) out.append(' ');
                buchstabe = letztes = ' ';
                uebereinander = 0;
                continue;
            }
            if (cp == ZWJ || cp == ZWNJ) {
                int danach = i + 1 < s.length() ? s.codePointAt(i + 1) : 0;
                if (verbindet(cp, buchstabe, letztes, danach)) {
                    out.appendCodePoint(cp);
                    letztes = cp;
                }
                continue;
            }
            if (cp == EMOJIFORM || cp == TEXTFORM) {
                int ende = out.length() == 0 ? 0 : out.charAt(out.length() - 1);
                if (Character.isEmoji(letztes) && ende != EMOJIFORM && ende != TEXTFORM) out.appendCodePoint(cp);
                continue;
            }
            if (unsichtbar(cp)) continue;
            int art = Character.getType(cp);
            if (art == Character.NON_SPACING_MARK || art == Character.ENCLOSING_MARK) {
                if (++uebereinander > ZEICHEN_UEBEREINANDER) continue;
            } else {
                uebereinander = 0;
                buchstabe = cp;
            }
            out.appendCodePoint(cp);
            letztes = cp;
        }
        String t = out.toString().strip();
        if (t.length() > max) throw new IllegalArgumentException(feld + " darf höchstens " + max + " Zeichen haben");
        return t.isEmpty() ? null : t;
    }

    /** Leerzeichen am Zeilenende weg, und hoechstens eine Leerzeile am Stueck. */
    private static void neueZeile(StringBuilder out) {
        int n = out.length();
        while (n > 0 && out.charAt(n - 1) == ' ') n--;
        out.setLength(n);
        if (n == 0 || n > 1 && out.charAt(n - 1) == '\n' && out.charAt(n - 2) == '\n') return;
        out.append('\n');
    }

    private static boolean umbruch(int cp) {
        return cp >= '\n' && cp <= '\r' || cp == 0x85 || cp == 0x2028 || cp == 0x2029;
    }

    /** Auch Zeichen, die nur leer aussehen: Hangul-Fueller und das leere Braille-Muster. */
    private static boolean leer(int cp) {
        return cp == '\t' || Character.getType(cp) == Character.SPACE_SEPARATOR
                || cp == 0x115F || cp == 0x1160 || cp == 0x3164 || cp == 0xFFA0 || cp == 0x2800;
    }

    private static boolean verbindet(int cp, int buchstabe, int letztes, int danach) {
        if (letztes == ZWJ || letztes == ZWNJ) return false;
        if (cp == ZWJ && Character.isExtendedPictographic(danach)
                && (Character.isExtendedPictographic(letztes) || Character.isEmojiModifier(letztes))) return true;
        return mitVerbindern(buchstabe) || mitVerbindern(danach);
    }

    private static boolean mitVerbindern(int cp) {
        return Character.isLetter(cp) && MIT_VERBINDERN.contains(UnicodeScript.of(cp));
    }

    private static boolean unsichtbar(int cp) {
        // Arabische Zeichen, die Unicode zu den Formatzeichen zaehlt, die man aber sieht (Versende, Jahreszahl).
        if (cp >= 0x600 && cp <= 0x605 || cp == 0x6DD || cp == 0x890 || cp == 0x891 || cp == 0x8E2) return false;
        int art = Character.getType(cp);
        return art == Character.CONTROL || art == Character.FORMAT
                // Eigene Zeichen eines Geraets, auf Apple zum Beispiel das Firmenlogo.
                || art == Character.PRIVATE_USE
                // Tag-Zeichen und alles, was Unicode dort als unsichtbar vorsieht.
                || cp >= 0xE0000 && cp <= 0xE0FFF || cp == 0x2065 || cp >= 0xFFF0 && cp <= 0xFFFC
                || (cp & 0xFFFE) == 0xFFFE || cp >= 0xFDD0 && cp <= 0xFDEF
                // Unsichtbare Zeichen, die als Kombinationszeichen zaehlen.
                || cp == 0x34F || cp == 0x17B4 || cp == 0x17B5 || cp >= 0x180B && cp <= 0x180F
                || cp >= 0xFE00 && cp <= 0xFE0D;
    }

    /**
     * "Stampit", auch als "S.t.a.m p i t", in Schmuckschrift oder mit
     * gleich aussehenden kyrillischen und griechischen Buchstaben. Einmal mit
     * Satzzeichen als Buchstaben ("$tamp!t"), einmal als Trenner ("S!t!a!...").
     */
    static boolean nenntStampit(String name) {
        String n = Normalizer.normalize(name, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT);
        return nurBuchstaben(n, true).contains("stampit") || nurBuchstaben(n, false).contains("stampit");
    }

    private static String nurBuchstaben(String n, boolean satzzeichen) {
        StringBuilder sb = new StringBuilder();
        n.codePoints().forEach(cp -> {
            int c = schmuckbuchstabe(cp);
            boolean buchstabe = Character.isLetterOrDigit(c);
            if (!buchstabe && !satzzeichen) return;
            Character gleich = SIEHT_AUS_WIE.get(c);
            if (gleich != null) c = gleich;
            else if (!buchstabe) return;
            // "Staampitt" liest sich genauso.
            if (sb.length() == 0 || sb.codePointBefore(sb.length()) != c) sb.appendCodePoint(c);
        });
        return sb.toString();
    }

    /** Weisse Buchstaben im Kreis oder Kasten und Flaggen-Buchstaben: NFKD loest sie nicht auf. */
    private static int schmuckbuchstabe(int cp) {
        for (int a : new int[]{0x1F150, 0x1F170, 0x1F1E6}) if (cp >= a && cp < a + 26) return 'a' + cp - a;
        return cp;
    }
}
