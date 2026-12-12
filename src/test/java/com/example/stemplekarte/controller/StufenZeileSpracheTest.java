package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Status-Zeile der Kundenseite: Standard-Stufennamen in der Sprache des
 * Kunden (Live-Fund 12.12.: "Silber" auf der englischen Seite), eigene
 * Namen des Ladens bleiben wie getippt.
 */
class StufenZeileSpracheTest {

    @Test
    void standardnamenUebersetzt_eigeneNicht() {
        Card card = Card.create(mock(Shop.class), "Kaffee", "10 Stempel", 10, "Gratis Kaffee");
        card.updateStufen(true, null, null, 1, null, 25);
        CustomerCard cc = CustomerCard.create(mock(Customer.class), card);
        cc.addStamp();

        assertThat(LandingController.stufenZeile("en", card, cc)).contains("<b>Silver · 24 more visits until Gold</b>");
        assertThat(LandingController.stufenZeile("de", card, cc)).contains("Silber");

        card.updateStufen(true, null, "VIP", 1, null, 25);
        assertThat(LandingController.stufenZeile("tr", card, cc)).contains("VIP").contains("Altın");
    }
}
