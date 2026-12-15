package com.example.stemplekarte.controller;

/**
 * Farben der Guthaben-Seiten, alle aus der einen Kartenfarbe des Ladens
 * abgeleitet, fuer helle und dunkle Handys. Gerechnet wird hier und nicht mit
 * color-mix() im CSS: das kennen aeltere eingebaute Browser (WhatsApp,
 * Instagram) nicht, und hier laesst sich der Kontrast gleich pruefen.
 *
 * Die Farbe kommt vom Laden und geht nur ueber safeCssColor in die Seite.
 */
final class GuthabenFarben {

    private static final String WEISS = "#FFFFFF";
    private static final String NACHT = "#101014";

    /** Kleinster Kontrast fuer Text (WCAG AA) und fuer Flaechen von Knoepfen. */
    static final double TEXT = 4.5;
    static final double FLAECHE = 3;

    private GuthabenFarben() {}

    record Satz(String grund, String text, String leise, String flaeche, String linie, String eingabe,
                String knopf, String knopfSchrift) {}

    static String papier(String farbe) {
        String hex = LandingController.safeCssColor(farbe).substring(1);
        if (hex.length() < 6) {
            hex = "" + hex.charAt(0) + hex.charAt(0) + hex.charAt(1) + hex.charAt(1) + hex.charAt(2) + hex.charAt(2);
        }
        return "#" + hex.substring(0, 6);
    }

    static Satz hell(String farbe) { return satz(papier(farbe), WEISS, "#15151C", .07, .13, .16); }

    static Satz dunkel(String farbe) { return satz(papier(farbe), NACHT, WEISS, .12, .24, .06); }

    private static Satz satz(String papier, String grundTon, String textTon, double imGrund, double inFlaeche,
                             double imText) {
        String grund = mische(grundTon, papier, imGrund);
        String flaeche = mische(grundTon, papier, inFlaeche);
        String text = mische(textTon, papier, imText);
        // Leiser Text so leise wie moeglich, aber auf beiden Flaechen lesbar.
        String leise = text;
        for (double a = .05; a <= .5; a += .05) {
            String t = mische(text, grund, a);
            if (kontrast(t, grund) < TEXT || kontrast(t, flaeche) < TEXT) break;
            leise = t;
        }
        // Ist die Ladenfarbe fast so hell (oder dunkel) wie die Seite, saehe man den Knopf nicht.
        String knopf = kontrast(papier, flaeche) >= FLAECHE ? papier : text;
        return new Satz(grund, text, leise, flaeche, mische(grund, text, .24), mische(grund, grundTon, .6),
                knopf, "rgb(" + LandingController.inkFuer(knopf) + ")");
    }

    /** Der style-Block: feste Namen, gepruefte Werte. nameColor nur als strenge Hex-Farbe. */
    static String css(String farbe, String nameColor) {
        return ":root{--papier:" + papier(farbe) + ";--ink:" + LandingController.inkFuer(farbe) + ";"
                + werte(hell(farbe)) + "}\n"
                + "@media (prefers-color-scheme:dark){:root{" + werte(dunkel(farbe)) + "}}"
                + (nameColor != null && nameColor.matches("#[0-9A-Fa-f]{6}")
                ? "\n.karte .shop-name{color:" + nameColor + "}" : "");
    }

    private static String werte(Satz s) {
        return "--grund:" + s.grund() + ";--text:" + s.text() + ";--leise:" + s.leise() + ";--flaeche:" + s.flaeche()
                + ";--linie:" + s.linie() + ";--eingabe:" + s.eingabe() + ";--knopf:" + s.knopf()
                + ";--knopf-schrift:" + s.knopfSchrift();
    }

    /** a mit einem Anteil b (0 bis 1). */
    static String mische(String a, String b, double anteil) {
        StringBuilder out = new StringBuilder("#");
        for (int i = 1; i < 7; i += 2) {
            double x = Integer.parseInt(a.substring(i, i + 2), 16), y = Integer.parseInt(b.substring(i, i + 2), 16);
            out.append(String.format("%02X", Math.round(x + (y - x) * anteil)));
        }
        return out.toString();
    }

    static double kontrast(String a, String b) {
        double x = LandingController.helligkeit(a), y = LandingController.helligkeit(b);
        return (Math.max(x, y) + .05) / (Math.min(x, y) + .05);
    }
}
