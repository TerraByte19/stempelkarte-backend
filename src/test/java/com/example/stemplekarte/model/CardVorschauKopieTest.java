package com.example.stemplekarte.model;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Die Kopie fuer die Testkarte im Wallet (Card#vorschauKopie): jedes Feld
 * kommt mit, auch eins, das spaeter dazukommt - und eine Aenderung an der
 * Kopie erreicht die gespeicherte Karte nie.
 */
class CardVorschauKopieTest {

    private static Card befuellt(Shop shop) {
        Card c = Card.create(shop, "Kaffeekarte", "Beschreibung", 10, "Gratis Kaffee");
        c.updateColors("#112233", "#FFFFFF", "#ABCDEF");
        c.updateDesign("grid", "upload", "star", "#FF0000", "faded");
        c.setLogoUrl("https://bilder.test/x/logo.png");
        c.setStripImageUrl("https://bilder.test/x/strip.png");
        c.setStampIconListe(List.of("https://bilder.test/x/s1.png", "https://bilder.test/x/s2.png"));
        c.updateWalletName("Filiale Mitte");
        c.updateWillkommen(true, "Gratis Keks");
        c.updateStufen(true, "A", "B", 5, "C", 9);
        return c;
    }

    @Test
    void jedesFeldWirdUebernommen_nurDerLadenIstDerAngemeldete() throws Exception {
        Shop shop = Shop.create("kopie@test.invalid", "hash", "Laden", 3);
        Card original = befuellt(shop);

        Card kopie = original.vorschauKopie(shop);

        assertThat(kopie).isNotSameAs(original);
        for (Field f : Card.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) continue;
            f.setAccessible(true);
            assertThat(f.get(kopie)).as(f.getName()).isEqualTo(f.get(original));
        }
        assertThat(kopie.getShop()).isSameAs(shop);
    }

    @Test
    void aenderungAnDerKopie_laesstDieKarteUnberuehrt() {
        Shop shop = Shop.create("kopie2@test.invalid", "hash", "Laden", 3);
        Card original = befuellt(shop);

        Card kopie = original.vorschauKopie(shop);
        kopie.setName("Neu");
        kopie.updateColors("#000000", "#000000", "#000000");
        kopie.setStampIconListe(List.of());
        kopie.setRewardThreshold(3);

        assertThat(original.getName()).isEqualTo("Kaffeekarte");
        assertThat(original.getColorBackground()).isEqualTo("#112233");
        assertThat(original.getStampIconListe()).hasSize(2);
        assertThat(original.getRewardThreshold()).isEqualTo(10);
    }

    @Test
    void fremderLaden_wirdAbgelehnt() {
        Shop eigener = Shop.create("a@test.invalid", "hash", "A", 3);
        Shop fremder = Shop.create("b@test.invalid", "hash", "B", 3);
        Card original = befuellt(eigener);

        assertThatThrownBy(() -> original.vorschauKopie(fremder))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> original.vorschauKopie(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testKundenkarte_hatEigeneSeriennummer_undWirdAlsVorschauErkannt() {
        Shop shop = Shop.create("c@test.invalid", "hash", "C", 3);
        Card card = Card.create(shop, "K", "K", 10, "R");
        CustomerCard test = CustomerCard.vorschau(Customer.vorschau("Max", "de"), card, 3, 0, 0);
        CustomerCard echt = CustomerCard.create(Customer.create("Echt", "echt@test.invalid"), card);

        assertThat(test.getId()).isEqualTo("VORSCHAU-" + card.getId());
        assertThat(test.istVorschau()).isTrue();
        assertThat(echt.istVorschau()).isFalse();
        assertThat(echt.getId()).startsWith("CC-");
        assertThat(CustomerCard.istVorschauSerial(null)).isFalse();
        assertThat(test.getStamps()).isEqualTo(3);
        assertThat(test.isWillkommenOffen()).isFalse();
        assertThat(test.getCustomer().getId()).isEqualTo("VORSCHAU-KUNDE");
        assertThat(test.getCustomer().getLanguage()).isEqualTo("de");
    }
}
