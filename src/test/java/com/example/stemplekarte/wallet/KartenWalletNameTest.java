package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.RewardService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Eigener Name neben dem Logo im Apple-Pass, je Karte (Kette: "BackBaron
 * Wittenau"). Leer = Ladenname wie bisher. logoText und das Logo-Bild mit
 * eigener Namensfarbe muessen denselben Namen tragen.
 */
class KartenWalletNameTest {

    private Shop laden(String namensFarbe) {
        Shop shop = mock(Shop.class);
        when(shop.getName()).thenReturn("BackBaron");
        when(shop.getNameColor()).thenReturn(namensFarbe);
        when(shop.getColorBackground()).thenReturn("#3C3489");
        when(shop.getColorForeground()).thenReturn("#FFFFFF");
        when(shop.getColorLabel()).thenReturn("#FAC875");
        return shop;
    }

    private Card karte(Shop shop) {
        return Card.create(shop, "Brotkarte", "Brot", 10, "1 Brot gratis");
    }

    // ── Wert und Rueckfall ─────────────────────────────────────────────

    @Test
    void ohneEigenenNamen_giltDerLadenname() {
        Card card = karte(laden(null));
        assertThat(card.getWalletName()).isNull();
        assertThat(card.walletNameOderLaden()).isEqualTo("BackBaron");
    }

    @Test
    void eigenerName_wirdGetrimmtUndGenutzt() {
        Card card = karte(laden(null));
        assertThat(card.updateWalletName("  BackBaron Wittenau \n")).isTrue();
        assertThat(card.getWalletName()).isEqualTo("BackBaron Wittenau");
        assertThat(card.walletNameOderLaden()).isEqualTo("BackBaron Wittenau");
    }

    @Test
    void leererName_fuehrtZurueckZumLadennamen() {
        Card card = karte(laden(null));
        card.updateWalletName("BackBaron Wittenau");
        assertThat(card.updateWalletName("   ")).isTrue();
        assertThat(card.getWalletName()).isNull();
        assertThat(card.walletNameOderLaden()).isEqualTo("BackBaron");
    }

    @Test
    void gleicherName_istKeineAenderung() {
        Card card = karte(laden(null));
        card.updateWalletName("BackBaron Wittenau");
        assertThat(card.updateWalletName(" BackBaron Wittenau ")).isFalse();
        assertThat(karte(laden(null)).updateWalletName("")).isFalse();
    }

    @Test
    void zwanzigZeichen_gehen_einundzwanzig_nicht() {
        assertThat(Card.WALLET_NAME_MAX).isEqualTo(20);
        Card card = karte(laden(null));
        String zwanzig = "x".repeat(20);
        assertThat(card.updateWalletName(zwanzig)).isTrue();

        assertThatThrownBy(() -> card.updateWalletName(zwanzig + "y"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("höchstens 20 Zeichen");
        assertThat(card.getWalletName()).isEqualTo(zwanzig);
    }

    @Test
    void backBaronWittenau_passt() {
        Card card = karte(laden(null));
        assertThat(card.updateWalletName("BackBaron Wittenau")).isTrue();
        assertThat(card.getWalletName()).isEqualTo("BackBaron Wittenau");
    }

    // ── Bereinigen: Unicode-Leerraum ─────────────────────────────────

    @Test
    void nurGeschuetzteOderNullBreitenLeerzeichen_giltAlsLeer() {
        // trim() kennt nur ASCII-Leerraum: vorher blieb so ein Name stehen
        // und der Pass zeigte oben eine leere Zeile statt des Ladennamens.
        assertThat(Card.sauberWalletName("  ")).isNull();
        assertThat(Card.sauberWalletName("​​​")).isNull();
        assertThat(Card.sauberWalletName(" ​  　﻿")).isNull();
        assertThat(Card.sauberWalletName("\t\n\r")).isNull();

        Card card = karte(laden(null));
        card.updateWalletName("BackBaron Wittenau");
        assertThat(card.updateWalletName(" ​")).isTrue();
        assertThat(card.getWalletName()).isNull();
        assertThat(card.walletNameOderLaden()).isEqualTo("BackBaron");
    }

    @Test
    void sonderLeerraumInnen_wirdZuEinemLeerzeichen() {
        assertThat(Card.sauberWalletName(" BackBaron  ​Wittenau "))
                .isEqualTo("BackBaron Wittenau");
        assertThat(Card.sauberWalletName("BackBaron   Wittenau")).isEqualTo("BackBaron Wittenau");
        assertThat(Card.sauberWalletName("BackBaron\tWittenau")).isEqualTo("BackBaron Wittenau");
    }

    @Test
    void formatZeichen_fallenErsatzlosWeg() {
        // Ein Null-Breiten-Leerzeichen mitten im Wort darf das Wort nicht
        // zerreissen (vorher wurde daraus "Back Baron").
        assertThat(Card.sauberWalletName("Back​Baron")).isEqualTo("BackBaron");
        assertThat(Card.sauberWalletName("﻿BackBaron‎ Wittenau‍")).isEqualTo("BackBaron Wittenau");
    }

    @Test
    void laengeZaehltNachDemBereinigen() {
        // 20 sichtbare Zeichen mit Null-Breiten- und doppelten Leerzeichen drumherum: erlaubt.
        assertThat(Card.sauberWalletName("​  " + "x".repeat(20) + "   "))
                .isEqualTo("x".repeat(20));
    }

    // ── logoText ──────────────────────────────────────────────────────

    @Test
    void logoText_traegtDenEigenenNamen() {
        Card card = karte(laden(null));
        card.updateWalletName("BackBaron Wittenau");
        assertThat(ApplePassService.logoTextFuer(card)).isEqualTo("BackBaron Wittenau");
    }

    @Test
    void logoText_ohneEigenenNamen_wieBisher() {
        assertThat(ApplePassService.logoTextFuer(karte(laden(null)))).isEqualTo("BackBaron");
    }

    @Test
    void logoText_mitNamensFarbe_bleibtLeer() {
        Card card = karte(laden("#FF8800"));
        card.updateWalletName("BackBaron Wittenau");
        assertThat(ApplePassService.logoTextFuer(card)).isNull();
    }

    // ── Name im Logo-Bild (eigene Namensfarbe) ─────────────────────────

    private PassTemplateGenerator generator(Path ordner) {
        PassTemplateGenerator gen = new PassTemplateGenerator(mock(RewardService.class));
        ReflectionTestUtils.setField(gen, "uploadPath", ordner.toString());
        ReflectionTestUtils.setField(gen, "passTypeIdentifier", "pass.com.test");
        ReflectionTestUtils.setField(gen, "teamIdentifier", "TEAM123");
        return gen;
    }

    private static CustomerCard kundenkarte(Card card, String kundeId) {
        Customer kunde = mock(Customer.class);
        when(kunde.getId()).thenReturn(kundeId);
        return CustomerCard.create(kunde, card);
    }

    private static boolean gleich(BufferedImage a, BufferedImage b) {
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) return false;
        for (int x = 0; x < a.getWidth(); x++) {
            for (int y = 0; y < a.getHeight(); y++) {
                if (a.getRGB(x, y) != b.getRGB(x, y)) return false;
            }
        }
        return true;
    }

    @Test
    void logoBild_zeichnetJeKarteDenEigenenNamen(@TempDir Path ordner) throws Exception {
        Color orange = new Color(0xFF8800);
        Shop shop = laden("#FF8800");
        Card haupt = karte(shop);
        Card wittenau = karte(shop);
        wittenau.updateWalletName("BackBaron Wittenau");
        PassTemplateGenerator gen = generator(ordner);

        Path pfadHaupt = Path.of(gen.generateTemplate(kundenkarte(haupt, "CUST-1")));
        Path pfadWittenau = Path.of(gen.generateTemplate(kundenkarte(wittenau, "CUST-1")));

        // Vorlage je Kundenkarte: zwei Karten desselben Ladens teilen kein Logo.
        assertThat(pfadHaupt).isNotEqualTo(pfadWittenau);

        BufferedImage logoHaupt = ImageIO.read(pfadHaupt.resolve("logo.png").toFile());
        BufferedImage logoWittenau = ImageIO.read(pfadWittenau.resolve("logo.png").toFile());

        // Ohne Logo-URL zeichnet logoMitName nur den Namen - genau so erwartet.
        assertThat(gleich(logoHaupt,
                PassTemplateGenerator.logoMitName(null, "BackBaron", orange, 160, 50))).isTrue();
        assertThat(gleich(logoWittenau,
                PassTemplateGenerator.logoMitName(null, "BackBaron Wittenau", orange, 160, 50))).isTrue();
        assertThat(gleich(logoHaupt, logoWittenau)).isFalse();

        // pass.json der Vorlage: organizationName bleibt der Laden.
        String passJson = Files.readString(pfadWittenau.resolve("pass.json"));
        assertThat(passJson).contains("\"organizationName\": \"BackBaron\"")
                .contains("\"logoText\": \"BackBaron Wittenau\"");
    }

    // ── Langer Name neben dem Logo: nicht kuerzen ────────────────────
    // Vorher bekam das Logo immer bis 45 % der Breite und die Schrift ging
    // nur bis 0,26 h: neben einem quadratischen Logo endete "BackBaron
    // Wittenau" auf "…". Der erste Fix war nur unter Windows gruen - dort
    // ist SansSerif Arial, auf Render das breitere DejaVu Sans. Seitdem ist
    // die Schrift mitgeliefert, und diese Tests laufen auf jedem Rechner
    // mit derselben.

    private static final int[][] GROESSEN = {{160, 50}, {320, 100}, {480, 150}};

    private static final List<String> LANGE_NAMEN = List.of(
            "BackBaron Wittenau", "Café Mokka Kreuzberg", "Döner König Neukölln",
            "Bäckerei Mustermann1", "Pizzeria Da Giovanni");

    private static BufferedImage quadratischesLogo() {
        return new BufferedImage(400, 400, BufferedImage.TYPE_INT_ARGB);
    }

    private static BufferedImage breitesLogo() {
        return new BufferedImage(600, 200, BufferedImage.TYPE_INT_ARGB);
    }

    @Test
    void mitgelieferteSchrift_wirdGeladen() {
        assertThat(PassTemplateGenerator.eigeneSchriftGeladen()).isTrue();
        assertThat(PassTemplateGenerator.namensSchrift(18).getFamily()).isEqualTo("DejaVu Sans");
    }

    private static void ohneKuerzung(BufferedImage logo, String name) {
        for (int[] g : GROESSEN) {
            String wo = name + " bei " + g[0] + "x" + g[1];
            PassTemplateGenerator.Aufteilung a = PassTemplateGenerator.aufteilen(logo, name, g[0], g[1]);
            assertThat(a.zeilen()).as(wo).noneMatch(z -> z.contains("…"));
            assertThat(a.text()).as(wo).isEqualTo(name);
            assertThat(a.logoW() + a.abstand() + a.textBreite())
                    .as(wo + ": passt in die Breite").isLessThanOrEqualTo(g[0]);
            assertThat(a.zeilen().size() * (a.fm().getAscent() + a.fm().getDescent()))
                    .as(wo + ": passt in die Hoehe").isLessThanOrEqualTo(g[1]);
            assertThat(a.logoW()).as(wo + ": Logo bleibt sichtbar").isGreaterThan(0);
            BufferedImage img = PassTemplateGenerator.logoMitName(logo, name, Color.RED, g[0], g[1]);
            assertThat(img.getWidth()).isLessThanOrEqualTo(g[0]);
            assertThat(img.getHeight()).isEqualTo(g[1]);
        }
    }

    @Test
    void langeNamen_quadratischesLogo_ohneKuerzung() {
        for (String name : LANGE_NAMEN) ohneKuerzung(quadratischesLogo(), name);
    }

    @Test
    void langeNamen_breitesLogo_ohneKuerzung() {
        for (String name : LANGE_NAMEN) ohneKuerzung(breitesLogo(), name);
    }

    /**
     * Die alte Regel, nachgebaut: eine Zeile, Logo bis 45 % der Breite,
     * Abstand 0,16 h, groesste Schrift von 0,36 h bis 0,26 h, die passt.
     * null = passte schon frueher nicht.
     */
    private static int[] alteRegel(BufferedImage logo, String name, int maxW, int h) {
        double f = Math.min((double) h / logo.getHeight(), maxW * 0.45 / logo.getWidth());
        int logoW = Math.max(1, (int) Math.round(logo.getWidth() * f));
        int platz = maxW - logoW - (int) Math.round(h * 0.16);
        Graphics2D mg = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics();
        try {
            for (int gr = (int) Math.round(h * 0.36); gr >= (int) Math.round(h * 0.26); gr--) {
                if (mg.getFontMetrics(PassTemplateGenerator.namensSchrift(gr)).stringWidth(name) <= platz) {
                    return new int[] {logoW, gr};
                }
            }
            return null;
        } finally {
            mg.dispose();
        }
    }

    @Test
    void namenDieSchonPassten_bleibenWieBisher() {
        int geprueft = 0;
        for (String name : List.of("BackBaron", "Café Mokka", "UMA Hub", "KING OF CUT", "HAFERMILCH", "doppio coffe")) {
            for (BufferedImage logo : List.of(quadratischesLogo(), breitesLogo())) {
                for (int[] g : GROESSEN) {
                    int[] alt = alteRegel(logo, name, g[0], g[1]);
                    if (alt == null) continue; // passte schon frueher nicht
                    geprueft++;
                    PassTemplateGenerator.Aufteilung a = PassTemplateGenerator.aufteilen(logo, name, g[0], g[1]);
                    assertThat(a.zeilen()).containsExactly(name);
                    assertThat(a.logoW()).as(name).isEqualTo(alt[0]);
                    assertThat(a.font().getSize()).as(name).isEqualTo(alt[1]);
                    assertThat(a.abstand()).isEqualTo((int) Math.round(g[1] * 0.16));
                }
            }
        }
        assertThat(geprueft).as("genug Faelle, die schon frueher passten").isGreaterThanOrEqualTo(20);
    }

    @Test
    void kurzerName_quadratischesLogo_volleHoeheUndGroessteSchrift() {
        PassTemplateGenerator.Aufteilung a = PassTemplateGenerator.aufteilen(quadratischesLogo(), "BackBaron", 160, 50);
        assertThat(a.zeilen()).containsExactly("BackBaron");
        assertThat(a.logoW()).isEqualTo(50);
        assertThat(a.abstand()).isEqualTo(8);
        // 18 px waeren 109 breit, Platz neben dem Logo ist 102.
        assertThat(a.font().getSize()).isEqualTo(17);
    }

    // ── Name passt auch so nicht: Aussehen wie bisher ────────────────
    // Wird gekuerzt, bringt ein kleineres Logo nichts. Bestehende Laeden mit
    // sehr langem Namen sollen pixelgleich bleiben.

    /** Die alte Regel inklusive Kuerzen: {logoW, Schriftgroesse}, text in [0]. */
    private static String alteRegelText(BufferedImage logo, String name, int maxW, int h, int[] logoUndSchrift) {
        double f = Math.min((double) h / logo.getHeight(), maxW * 0.45 / logo.getWidth());
        int logoW = Math.max(1, (int) Math.round(logo.getWidth() * f));
        int platz = Math.max(1, maxW - logoW - (int) Math.round(h * 0.16));
        Graphics2D mg = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics();
        try {
            int gr = (int) Math.round(h * 0.36);
            int min = (int) Math.round(h * 0.26);
            java.awt.FontMetrics fm = mg.getFontMetrics(PassTemplateGenerator.namensSchrift(gr));
            while (fm.stringWidth(name) > platz && gr > min) {
                fm = mg.getFontMetrics(PassTemplateGenerator.namensSchrift(--gr));
            }
            String text = name;
            while (fm.stringWidth(text) > platz && text.length() > 1) {
                text = text.substring(0, text.length() - 2).stripTrailing() + "…";
            }
            logoUndSchrift[0] = logoW;
            logoUndSchrift[1] = gr;
            return text;
        } finally {
            mg.dispose();
        }
    }

    @Test
    void zuLangeNamen_sehenAusWieMitDerAltenRegel() {
        List<String> namen = List.of(
                "Bäckerei und Konditorei Mustermann Mitte",   // 40 Zeichen
                "Baeckereikonditoreimustermannberlinmitte",   // 40 ohne Leerzeichen
                "WWWWWWWWWWWWWWWWWWWW");
        for (String name : namen) {
            for (BufferedImage logo : List.of(quadratischesLogo(), breitesLogo())) {
                for (int[] g : GROESSEN) {
                    String wo = name + " bei " + g[0] + "x" + g[1];
                    int[] alt = new int[2];
                    String altText = alteRegelText(logo, name, g[0], g[1], alt);
                    PassTemplateGenerator.Aufteilung a = PassTemplateGenerator.aufteilen(logo, name, g[0], g[1]);
                    assertThat(a.zeilen()).as(wo).containsExactly(altText);
                    assertThat(altText).as(wo + ": wird gekuerzt").endsWith("…");
                    assertThat(a.logoW()).as(wo).isEqualTo(alt[0]);
                    assertThat(a.font().getSize()).as(wo).isEqualTo(alt[1]);
                    assertThat(a.abstand()).as(wo).isEqualTo((int) Math.round(g[1] * 0.16));
                }
            }
        }
    }

    @Test
    void einzeiligKleineSchrift_logoBleibtBeiMindestens30Prozent() {
        // Ohne Leerzeichen geht keine zweite Zeile: Stufe 3.
        String name = "Kaffeehausmeisterei";
        for (BufferedImage logo : List.of(quadratischesLogo(), breitesLogo())) {
            for (int[] g : GROESSEN) {
                PassTemplateGenerator.Aufteilung a = PassTemplateGenerator.aufteilen(logo, name, g[0], g[1]);
                assertThat(a.zeilen()).containsExactly(name);
                assertThat(a.logoW()).as(name + " bei " + g[0]).isGreaterThanOrEqualTo((int) Math.round(g[0] * 0.30) - 1);
            }
        }
    }

    // ── Text-Logo (kein Logo-Bild, keine Namensfarbe) ─────────────────

    private static int breite(java.awt.Font font, String text) {
        Graphics2D mg = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics();
        try {
            return mg.getFontMetrics(font).stringWidth(text);
        } finally {
            mg.dispose();
        }
    }

    @Test
    void textLogo_kurzerName_wieBisher() {
        // Passte schon: Schrift h/2, Text unveraendert - gleiches Bild wie vorher.
        for (String name : List.of("BackBaron", "UMA Hub", "Café Ole")) {
            for (int[] g : GROESSEN) {
                PassTemplateGenerator.TextLogo t = PassTemplateGenerator.textLogoAufteilen(name, g[0], g[1]);
                assertThat(t.text()).isEqualTo(name);
                assertThat(t.font().getSize()).as(name + " bei " + g[0]).isEqualTo(g[1] / 2);
            }
        }
    }

    @Test
    void textLogo_langerName_wirdKleinerStattAbgeschnitten() {
        for (String name : LANGE_NAMEN) {
            for (int[] g : GROESSEN) {
                String wo = name + " bei " + g[0] + "x" + g[1];
                PassTemplateGenerator.TextLogo t = PassTemplateGenerator.textLogoAufteilen(name, g[0], g[1]);
                assertThat(t.text()).as(wo).isEqualTo(name);
                assertThat(breite(t.font(), t.text())).as(wo).isLessThanOrEqualTo(g[0]);
                assertThat(t.font().getSize()).as(wo).isLessThan(g[1] / 2)
                        .isGreaterThanOrEqualTo((int) Math.round(g[1] * 0.22));
            }
        }
    }

    @Test
    void textLogo_vielZuBreit_wirdMitAuslassungGekuerzt() {
        String name = "WWWWWWWWWWWWWWWWWWWW";
        for (int[] g : GROESSEN) {
            PassTemplateGenerator.TextLogo t = PassTemplateGenerator.textLogoAufteilen(name, g[0], g[1]);
            assertThat(t.text()).endsWith("…");
            assertThat(breite(t.font(), t.text())).isLessThanOrEqualTo(g[0]);
            assertThat(t.font().getSize()).isEqualTo((int) Math.round(g[1] * 0.22));
        }
    }
}
