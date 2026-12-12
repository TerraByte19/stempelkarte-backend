package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Farbe;
import com.example.stemplekarte.model.Shop;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Live-Fund 12.12.: labelColor ' #8C0A0D' (Leerzeichen vorne) stand so in der
 * Datenbank. hexToRgb sah kein '#' am Anfang und gab den Wert roh in den
 * Pass - Apple nahm still seine Standardfarbe. Jetzt: speichern trimmt und
 * prueft, lesen trimmt und faellt bei Unsinn auf den Standard.
 */
class FarbeMitLeerzeichenTest {

    private Card karte() {
        Shop shop = mock(Shop.class);
        when(shop.getName()).thenReturn("Café Mokka");
        return Card.create(shop, "Kaffee", "Kaffee", 10, "1 Kaffee gratis");
    }

    @Test
    void hexToRgb_trimmtUndFaelltBeiUnsinnAufDenStandard() {
        assertThat(ApplePassService.hexToRgb(" #8C0A0D")).isEqualTo("rgb(140,10,13)");
        assertThat(ApplePassService.hexToRgb("#8c0a0d \n")).isEqualTo("rgb(140,10,13)");
        assertThat(ApplePassService.hexToRgb("rot")).isEqualTo("rgb(60,52,137)");
        assertThat(ApplePassService.hexToRgb("#12")).isEqualTo("rgb(60,52,137)");
        // leer = kein Feld im Pass, Apple nimmt seine Farbe (wie vor 19ad268)
        assertThat(ApplePassService.hexToRgb(null)).isNull();
        assertThat(ApplePassService.hexToRgb("  ")).isNull();
    }

    @Test
    void alteWerteInDerDatenbank_werdenBeimLesenGetrimmt() {
        Card card = karte();
        // So wie es live in der Datenbank stand - am Setter vorbei.
        ReflectionTestUtils.setField(card, "colorLabel", " #8C0A0D");
        ReflectionTestUtils.setField(card, "colorForeground", "kaputt");
        CustomerCard cc = CustomerCard.create(mock(Customer.class), card);

        String[] farben = PassTemplateGenerator.passFarben(card, card.getShop(), cc);

        assertThat(farben[2]).isEqualTo("#8C0A0D");
        assertThat(farben[1]).isEqualTo("#FFFFFF");
    }

    // Nach 19ad268 bekam eine Live-Karte mit color_label = '' ploetzlich
    // #FAC875; vorher fehlte labelColor und Apple nahm seine Standardfarbe.
    @Test
    void leereFarben_fehlenImPass_nurUnsinnFaelltAufDenStandard() {
        Shop shop = mock(Shop.class);
        when(shop.getColorLabel()).thenReturn("");
        Card card = Card.create(shop, "Kaffee", "Kaffee", 10, "1 Kaffee gratis");
        ReflectionTestUtils.setField(card, "colorLabel", "");
        CustomerCard cc = CustomerCard.create(mock(Customer.class), card);

        String[] farben = PassTemplateGenerator.passFarben(card, shop, cc);
        assertThat(farben[2]).isNull();
        assertThat(ApplePassService.hexToRgb(farben[2])).isNull();

        ReflectionTestUtils.setField(card, "colorLabel", "gelb");
        assertThat(PassTemplateGenerator.passFarben(card, shop, cc)[2]).isEqualTo("#FAC875");
        assertThat(Farbe.optional("  ", "#FAC875")).isNull();
        assertThat(Farbe.optional(" #8C0A0D", "#FAC875")).isEqualTo("#8C0A0D");
    }

    @Test
    void speichern_trimmtUndPrueft() {
        Card card = karte();
        card.updateColors(" #8C0A0D", "#fff", "  ");

        assertThat(card.getColorBackground()).isEqualTo("#8C0A0D");
        assertThat(card.getColorForeground()).isEqualTo("#ffffff");
        // leer = unveraendert
        assertThat(card.getColorLabel()).isEqualTo("#FAC875");
    }

    @Test
    void speichern_lehntUnsinnAbUndLaesstDieKarteGanzUnberuehrt() {
        Card card = karte();
        assertThatThrownBy(() -> card.updateColors("#112233", "#445566", "rgb(1,2,3)"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("#RRGGBB");
        assertThat(card.getColorBackground()).isEqualTo("#3C3489");
    }

    @Test
    void laden_trimmtBeimSpeichern() {
        Shop shop = Shop.create("laden@example.com", "x", "Laden", 5);
        shop.update(null, null, " #8C0A0D ", null, null);
        assertThat(shop.getColorBackground()).isEqualTo("#8C0A0D");
        assertThatThrownBy(() -> shop.update(null, null, "blau", null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void oder_wirftNie() {
        assertThat(Farbe.oder(" #abcdef ", "#000000")).isEqualTo("#abcdef");
        assertThat(Farbe.oder("#abc", "#000000")).isEqualTo("#aabbcc");
        assertThat(Farbe.oder("javascript:", "#000000")).isEqualTo("#000000");
    }
}
