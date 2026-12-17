package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Farbe;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.GlyphVector;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;

/**
 * Ersatz-Logo fuer Google Wallet, wenn Karte und Laden kein erreichbares
 * Logo haben.
 *
 * Live-Fund 17.12.: neue Guthabenkarte eines Ladens ohne Logo, Google zeigte
 * beim Speichern nur "Ein Problem ist aufgetreten", im Log "HTTP 400".
 * programLogo ist bei LoyaltyClass Pflicht (Google-Referenz: "Required. The
 * logo of the loyalty program or company"). Alte Laden-Klassen hatten es
 * irgendwann einmal; jede Guthabenkarte bekommt aber eine NEUE Klasse, und
 * das insert ohne Logo lehnt Google ab. Dasselbe traf neue Stempelkarten
 * von Laeden ohne Logo.
 *
 * Das Bild: quadratisch, 660 x 660 (Googles Mindestgroesse), Kartenfarbe
 * randlos, darauf die Anfangsbuchstaben des Ladens in Schwarz oder Weiss,
 * je nachdem was mehr Kontrast hat. Google schneidet das Logo rund aus und
 * verlangt 15 % Rand - der Text bleibt deshalb in der Mitte.
 *
 * Der Text kommt immer aus der Datenbank (Ladenname), nie aus der Adresse:
 * sonst waere der Endpunkt ein Bildgenerator fuer beliebige Texte.
 */
public final class GoogleErsatzLogo {

    public static final int GROESSE = 660;
    public static final String PFAD = "/wallet/logo/";
    static final String STANDARD_FARBE = "#3C3489";

    // Fertige PNGs: ein Bild kostet einige Millisekunden, und die Adresse ist
    // oeffentlich. Schluessel ist Text + Farbe, nicht die Karte - Karten
    // desselben Ladens teilen sich das Bild.
    private static final int SPEICHER_MAX = 128;
    private static final Map<String, byte[]> SPEICHER = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, byte[]> aeltester) {
            return size() > SPEICHER_MAX;
        }
    };

    private GoogleErsatzLogo() {}

    /**
     * Hintergrund der Karte, auch fuer hexBackgroundColor der Google-Klasse.
     * Getrimmt und geprueft (Farbe): ' #8C0A0D' aus alten Daten nimmt Google sonst nicht.
     */
    public static String farbe(Card card) {
        String c = card.getColorBackground() != null ? card.getColorBackground()
                : card.getShop().getColorBackground();
        return Farbe.oder(c, STANDARD_FARBE);
    }

    /**
     * Anfangsbuchstaben der ersten zwei Woerter, gross ("Café am Markt" ->
     * "CA"). Woerter ohne Buchstaben oder Ziffern zaehlen nicht. Ohne
     * brauchbaren Namen "S" (Stampit), damit das Bild nie leer ist.
     */
    public static String zeichen(String name) {
        StringBuilder sb = new StringBuilder();
        if (name != null) {
            for (String wort : name.strip().split("\\s+")) {
                int cp = wort.codePoints().filter(Character::isLetterOrDigit).findFirst().orElse(-1);
                if (cp < 0) continue;
                sb.appendCodePoint(Character.toUpperCase(cp));
                if (sb.codePointCount(0, sb.length()) == 2) break;
            }
        }
        return sb.isEmpty() ? "S" : sb.toString();
    }

    /**
     * Absolute Adresse des Ersatz-Logos fuer diese Karte. Nur die Karten-ID
     * (steht ohnehin im QR-Code am Tresen), keine Kundenkarte, kein Code.
     *
     * ?v= aendert sich mit Text und Farbe: Google laedt Bilder einmal und
     * haelt sie fest. Neue Farbe = neue Adresse = Google holt neu.
     */
    public static String url(String baseUrl, Card card) {
        String basis = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return basis + PFAD + card.getId() + ".png?v=" + version(card);
    }

    static String version(Card card) {
        CRC32 crc = new CRC32();
        crc.update((zeichen(card.getShop().getName()) + "|" + farbe(card)).getBytes(StandardCharsets.UTF_8));
        return String.format("%08x", crc.getValue());
    }

    /** PNG fuer diese Karte (Ladenname und Kartenfarbe aus der Datenbank). */
    public static byte[] png(Card card) {
        return png(zeichen(card.getShop().getName()), farbe(card));
    }

    static byte[] png(String zeichen, String farbe) {
        String schluessel = zeichen + "|" + farbe;
        synchronized (SPEICHER) {
            byte[] fertig = SPEICHER.get(schluessel);
            if (fertig != null) return fertig;
        }
        byte[] neu;
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(bild(zeichen, farbe), "PNG", out);
            neu = out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        synchronized (SPEICHER) {
            SPEICHER.put(schluessel, neu);
        }
        return neu;
    }

    static BufferedImage bild(String zeichen, String farbe) {
        int n = GROESSE;
        Color grund = Color.decode(Farbe.oder(farbe, STANDARD_FARBE));
        BufferedImage img = new BufferedImage(n, n, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            g.setColor(grund);
            g.fillRect(0, 0, n, n);

            // Sicherer Bereich: Kreis mit 70 % Durchmesser (15 % Rand je
            // Seite). 50 % x 40 % passt hinein (Diagonale 0,64).
            double maxB = n * 0.50;
            double maxH = n * 0.40;
            GlyphVector gv = null;
            Rectangle2D b = null;
            for (int gr = (int) (n * 0.45); gr >= 40; gr -= 4) {
                gv = schrift(zeichen, gr).createGlyphVector(g.getFontRenderContext(), zeichen);
                b = gv.getVisualBounds();
                if (b.getWidth() <= maxB && b.getHeight() <= maxH) break;
            }
            g.setColor(textFarbe(grund));
            // Nach den sichtbaren Umrissen mittig, nicht nach der Grundlinie:
            // sonst saessen Grossbuchstaben sichtbar zu hoch.
            float x = (float) ((n - b.getWidth()) / 2 - b.getX());
            float y = (float) ((n - b.getHeight()) / 2 - b.getY());
            g.drawGlyphVector(gv, x, y);
        } finally {
            g.dispose();
        }
        return img;
    }

    /** Die mitgelieferte Schrift des Apple-Passes; kann sie ein Zeichen nicht, die des Systems. */
    private static Font schrift(String zeichen, int groesse) {
        Font f = PassTemplateGenerator.namensSchrift(groesse);
        return f.canDisplayUpTo(zeichen) == -1 ? f : new Font(Font.SANS_SERIF, Font.BOLD, groesse);
    }

    /** Weiss oder fast Schwarz, was auf dem Grund mehr Kontrast hat (WCAG-Formel). */
    static Color textFarbe(Color grund) {
        double l = helligkeit(grund);
        double mitWeiss = 1.05 / (l + 0.05);
        Color dunkel = new Color(0x1C, 0x1C, 0x1E);
        double mitDunkel = (l + 0.05) / (helligkeit(dunkel) + 0.05);
        return mitWeiss >= mitDunkel ? Color.WHITE : dunkel;
    }

    private static double helligkeit(Color c) {
        return 0.2126 * kanal(c.getRed()) + 0.7152 * kanal(c.getGreen()) + 0.0722 * kanal(c.getBlue());
    }

    private static double kanal(int wert) {
        double c = wert / 255.0;
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}
