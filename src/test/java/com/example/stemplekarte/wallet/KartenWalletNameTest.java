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
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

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
    void dreissigZeichen_gehen_einunddreissig_nicht() {
        Card card = karte(laden(null));
        String dreissig = "x".repeat(Card.WALLET_NAME_MAX);
        assertThat(card.updateWalletName(dreissig)).isTrue();

        assertThatThrownBy(() -> card.updateWalletName(dreissig + "y"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("höchstens 30 Zeichen");
        assertThat(card.getWalletName()).isEqualTo(dreissig);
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
}
