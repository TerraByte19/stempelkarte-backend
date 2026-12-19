package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.RewardService;
import com.example.stemplekarte.wallet.GoogleWalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Die "Karte ohne Anmeldung" gibt es nicht mehr (2026-12-19): ohne E-Mail
 * fand ein Kunde in einem anderen Browser seine Karte nie wieder und bekam
 * eine zweite. Jede Anmeldeseite hat jetzt das Formular mit Name und E-Mail.
 */
class AnmeldeseiteFormularTest {

    private LandingController controller;

    @BeforeEach
    void aufbau() {
        CardService cardService = mock(CardService.class);
        controller = new LandingController(mock(CustomerService.class), cardService,
                mock(GoogleWalletService.class), mock(RewardService.class));
        Shop shop = mock(Shop.class);
        when(shop.getName()).thenReturn("Café <Nord>");
        Card card = Card.create(shop, "Kaffee", "x", 10, "Gratis Kaffee");
        when(cardService.getById("CARD-1")).thenReturn(card);
    }

    @Test
    void jederLaden_hatDasFormularMitNameUndEmail() {
        String html = controller.newCustomerPage("CARD-1", null).getBody();

        assertThat(html).contains("id=\"name\"").contains("id=\"email\"").contains("getCard()");
        // Der alte Ein-Knopf-Weg ist weg.
        assertThat(html).doesNotContain("register-direkt").doesNotContain("stampit_karte_")
                .doesNotContain("karteHolen()").doesNotContain("/karte-neu/vorhanden/");
        // Der Ladenname kommt vom Laden und darf kein HTML einschleusen.
        assertThat(html).doesNotContain("<Nord>");
    }
}
