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
 * <p>Kennt nur das HTML aus EmailService (Tabellen, p, h1, br, a, img) - kein
 * allgemeiner HTML-Umwandler.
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

    /** Die Entitaeten, die EmailService.esc/attr erzeugen, und Zahlen. &amp; zuletzt. */
    private static String entitaeten(String s) {
        String t = s.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'");
        Matcher m = ZAHL_ENTITAET.matcher(t);
        StringBuilder b = new StringBuilder();
        while (m.find()) {
            int cp = Integer.parseInt(m.group(1));
            String z = Character.isValidCodePoint(cp) ? new String(Character.toChars(cp)) : m.group();
            m.appendReplacement(b, Matcher.quoteReplacement(z));
        }
        m.appendTail(b);
        return b.toString().replace("&amp;", "&");
    }
}
