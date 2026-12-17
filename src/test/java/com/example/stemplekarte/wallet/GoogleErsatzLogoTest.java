package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Das Ersatz-Logo fuer Google Wallet (programLogo ist dort Pflicht): PNG,
 * quadratisch, mindestens 660 x 660, Kartenfarbe randlos, Text in der Mitte
 * (Google schneidet rund aus, 15 % Rand) und gut lesbar.
 */
class GoogleErsatzLogoTest {

    private static BufferedImage lies(byte[] png) throws Exception {
        assertThat(png).startsWith(0x89, 'P', 'N', 'G');
        return ImageIO.read(new ByteArrayInputStream(png));
    }

    @Test
    void png_quadratisch_660_kartenfarbeRandlos() throws Exception {
        Shop shop = Shop.create("e@test.invalid", "hash", "Café Mokka", 3);
        Card card = Card.create(shop, "Kaffeekarte", "x", 10, "Kaffee");
        card.updateColors("#102030", null, null);

        BufferedImage bild = lies(GoogleErsatzLogo.png(card));

        assertThat(bild.getWidth()).isEqualTo(bild.getHeight()).isGreaterThanOrEqualTo(660);
        int grund = new Color(0x10, 0x20, 0x30).getRGB();
        for (int[] p : new int[][] {{0, 0}, {659, 0}, {0, 659}, {659, 659}, {330, 20}, {20, 330}}) {
            assertThat(bild.getRGB(p[0], p[1])).as("Pixel %s,%s", p[0], p[1]).isEqualTo(grund);
        }
    }

    @Test
    void text_inDerMitte_imSicherenKreis() throws Exception {
        BufferedImage bild = GoogleErsatzLogo.bild("CM", "#102030");
        int grund = bild.getRGB(0, 0);
        int n = bild.getWidth();
        double r = n * 0.35; // 15 % Rand je Seite
        int textPixel = 0;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (bild.getRGB(x, y) == grund) continue;
                textPixel++;
                assertThat(Math.hypot(x + 0.5 - n / 2.0, y + 0.5 - n / 2.0))
                        .as("Textpixel %s,%s ausserhalb des sicheren Kreises", x, y).isLessThanOrEqualTo(r);
            }
        }
        // Gross genug, um es zu sehen: mehr als 5 % der Flaeche.
        assertThat(textPixel).isGreaterThan(n * n / 20);
    }

    @Test
    void textfarbe_kontrastreich() {
        assertThat(GoogleErsatzLogo.textFarbe(Color.decode("#102030"))).isEqualTo(Color.WHITE);
        assertThat(GoogleErsatzLogo.textFarbe(Color.decode("#3C3489"))).isEqualTo(Color.WHITE);
        assertThat(GoogleErsatzLogo.textFarbe(Color.decode("#FAC875"))).isNotEqualTo(Color.WHITE);
        assertThat(GoogleErsatzLogo.textFarbe(Color.WHITE)).isNotEqualTo(Color.WHITE);
    }

    @Test
    void zeichen_anfangsbuchstaben() {
        assertThat(GoogleErsatzLogo.zeichen("Café am Markt")).isEqualTo("CA");
        assertThat(GoogleErsatzLogo.zeichen("BackBaron")).isEqualTo("B");
        assertThat(GoogleErsatzLogo.zeichen("  ölmühle  & Söhne ")).isEqualTo("ÖS");
        assertThat(GoogleErsatzLogo.zeichen("1. FC Kaffee")).isEqualTo("1F");
        assertThat(GoogleErsatzLogo.zeichen("— !! —")).isEqualTo("S");
        assertThat(GoogleErsatzLogo.zeichen(null)).isEqualTo("S");
    }

    @Test
    void kaputteFarbe_standardStattFehler() throws Exception {
        BufferedImage bild = lies(GoogleErsatzLogo.png("S", " unsinn"));
        assertThat(bild.getRGB(0, 0)).isEqualTo(Color.decode(GoogleErsatzLogo.STANDARD_FARBE).getRGB());
    }
}
