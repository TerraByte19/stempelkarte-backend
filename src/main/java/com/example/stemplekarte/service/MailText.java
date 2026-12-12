package com.example.stemplekarte.service;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Klartext-Fassung einer Mail aus ihrem HTML (EmailService.send).
 *
 * <p>Reine HTML-Mails sortiert Outlook gern in den Junk-Ordner. Jede Mail
 * bekommt deshalb einen Klartext-Teil mit demselben Inhalt. Er entsteht aus
 * dem fertigen HTML, damit nie zwei Fassungen auseinanderlaufen: Ueberschrift,
 * Absaetze, Knoepfe und Fuss bleiben, Links stehen ausgeschrieben da
 * (Knopf: "Text:" und darunter die Adresse, im Satz: "Text (Adresse)").
 *
 * <p>Kennt nur das HTML aus EmailService (Tabellen, p, h1, br, a, img, li) -
 * kein allgemeiner HTML-Umwandler. Entitaeten: dezimal, hexadezimal und die
 * ueblichen Namen; ein Laden kann sie in Newsletter-Texte kopieren.
 */
final class MailText {

    private MailText() {}

    private static final Pattern KOPF = Pattern.compile("(?is)<head\\b.*?</head>");
    // Unsichtbare Vorschauzeile (EmailService.vorschau): steht schon im Text darunter.
    private static final Pattern VORSCHAU = Pattern.compile("(?is)<div style=\"display:none[^\"]*\">.*?</div>");
    private static final Pattern LINK = Pattern.compile("(?is)<a\\s([^>]*)>(.*?)</a>");
    private static final Pattern HREF = Pattern.compile("(?is)href=\"([^\"]*)\"");
    private static final Pattern UMBRUCH = Pattern.compile("(?i)<br\\s*/?>");
    private static final Pattern BLOCK_ENDE = Pattern.compile("(?i)</(?:p|h1|h2|h3|div|tr|table)>");
    private static final Pattern TAG = Pattern.compile("<[^>]*>");
    private static final Pattern ZAHL_ENTITAET = Pattern.compile("&#(\\d{1,7});");
    private static final Pattern HEX_ENTITAET = Pattern.compile("(?i)&#x([0-9a-f]{1,6});");
    private static final Pattern LISTE_ANFANG = Pattern.compile("(?i)<li\\b[^>]*>");
    private static final Pattern PUNKT_ENDE = Pattern.compile("(?i)</li>");
    private static final Pattern LISTE_ENDE = Pattern.compile("(?i)</(?:ul|ol)>");
    /** Benannte Entitaeten, die in Mails vorkommen. &amp; fehlt bewusst: kommt zuletzt. */
    private static final java.util.Map<String, String> NAMEN = java.util.Map.ofEntries(
            java.util.Map.entry("&nbsp;", " "), java.util.Map.entry("&lt;", "<"),
            java.util.Map.entry("&gt;", ">"), java.util.Map.entry("&quot;", "\""),
            java.util.Map.entry("&apos;", "'"), java.util.Map.entry("&euro;", "€"),
            java.util.Map.entry("&ndash;", "–"), java.util.Map.entry("&mdash;", "—"),
            java.util.Map.entry("&hellip;", "…"), java.util.Map.entry("&bull;", "•"),
            java.util.Map.entry("&middot;", "·"), java.util.Map.entry("&copy;", "©"),
            java.util.Map.entry("&reg;", "®"), java.util.Map.entry("&trade;", "™"),
            java.util.Map.entry("&laquo;", "«"), java.util.Map.entry("&raquo;", "»"),
            java.util.Map.entry("&bdquo;", "„"), java.util.Map.entry("&ldquo;", "“"),
            java.util.Map.entry("&rdquo;", "”"), java.util.Map.entry("&lsquo;", "‘"),
            java.util.Map.entry("&rsquo;", "’"), java.util.Map.entry("&sbquo;", "‚"),
            java.util.Map.entry("&auml;", "ä"), java.util.Map.entry("&ouml;", "ö"),
            java.util.Map.entry("&uuml;", "ü"), java.util.Map.entry("&Auml;", "Ä"),
            java.util.Map.entry("&Ouml;", "Ö"), java.util.Map.entry("&Uuml;", "Ü"),
            java.util.Map.entry("&szlig;", "ß"), java.util.Map.entry("&times;", "×"),
            java.util.Map.entry("&deg;", "°"));
    private static final Pattern NAME_ENTITAET = Pattern.compile("&[A-Za-z]+;");
    private static final Pattern MEHR_LEER = Pattern.compile("[ \\t\\u00A0]+");
    private static final Pattern VIELE_ZEILEN = Pattern.compile("\\n{3,}");

    static String ausHtml(String html) {
        if (html == null || html.isBlank()) return "";
        String s = KOPF.matcher(html).replaceAll("");
        s = VORSCHAU.matcher(s).replaceAll("");
        // Zeilenumbrueche im Quelltext zaehlen in HTML nicht, nur die Tags.
        s = s.replaceAll("[\\r\\n\\t]+", " ");
        s = links(s);
        s = UMBRUCH.matcher(s).replaceAll("\n");
        // Aufzaehlung: jeder Punkt eine Zeile "- ...".
        s = LISTE_ANFANG.matcher(s).replaceAll("\n- ");
        s = PUNKT_ENDE.matcher(s).replaceAll("");
        s = LISTE_ENDE.matcher(s).replaceAll("\n\n");
        s = BLOCK_ENDE.matcher(s).replaceAll("\n\n");
        s = TAG.matcher(s).replaceAll("");
        s = entitaeten(s);

        StringBuilder b = new StringBuilder();
        for (String zeile : s.split("\n", -1)) {
            b.append(MEHR_LEER.matcher(zeile).replaceAll(" ").strip()).append('\n');
        }
        return VIELE_ZEILEN.matcher(b.toString()).replaceAll("\n\n").strip() + "\n";
    }

    /** Links ausschreiben. Knopf (display:inline-block) auf eigene Zeilen. */
    private static String links(String s) {
        Matcher m = LINK.matcher(s);
        StringBuilder b = new StringBuilder();
        while (m.find()) {
            String attribute = m.group(1);
            Matcher href = HREF.matcher(attribute);
            String url = href.find() ? href.group(1).strip() : "";
            String text = TAG.matcher(m.group(2)).replaceAll("").strip();
            String ersatz;
            if (url.isEmpty()) {
                ersatz = text;
            } else if (text.isEmpty() || text.equals(url)) {
                ersatz = url;
            } else if (attribute.contains("display:inline-block")) {
                ersatz = "\n" + text + ":\n" + url + "\n";
            } else {
                ersatz = text + " (" + url + ")";
            }
            m.appendReplacement(b, Matcher.quoteReplacement(ersatz));
        }
        m.appendTail(b);
        return b.toString();
    }

    /**
     * Benannte (NAMEN), dezimale und hexadezimale Entitaeten. &amp; zuletzt,
     * sonst wuerde aus "&amp;lt;" (so getippt) ein "<". Unbekannte bleiben stehen.
     */
    private static String entitaeten(String s) {
        Matcher n = NAME_ENTITAET.matcher(s);
        StringBuilder t = new StringBuilder();
        while (n.find()) {
            n.appendReplacement(t, Matcher.quoteReplacement(NAMEN.getOrDefault(n.group(), n.group())));
        }
        n.appendTail(t);
        String ohneHex = zeichen(HEX_ENTITAET, t.toString(), 16);
        return zeichen(ZAHL_ENTITAET, ohneHex, 10).replace("&amp;", "&");
    }

    private static String zeichen(Pattern muster, String s, int basis) {
        Matcher m = muster.matcher(s);
        StringBuilder b = new StringBuilder();
        while (m.find()) {
            int cp = Integer.parseInt(m.group(1), basis);
            String z = Character.isValidCodePoint(cp) ? new String(Character.toChars(cp)) : m.group();
            m.appendReplacement(b, Matcher.quoteReplacement(z));
        }
        m.appendTail(b);
        return b.toString();
    }
}
