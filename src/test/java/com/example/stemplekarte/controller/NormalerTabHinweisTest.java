package com.example.stemplekarte.controller;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.RewardService;
import com.example.stemplekarte.wallet.GoogleWalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Anmeldeseite: "Bitte im normalen Tab anmelden". Das Kunden-Cookie, an dem
 * NFC und Selbst-Scan den Kunden erkennen, ueberlebt keinen privaten Tab.
 * Die Zeile steht nur, wenn NFC eingeschaltet ist (sonst gibt es kein Cookie).
 */
class NormalerTabHinweisTest {

    private LandingController controller;
    private Shop shop;

    @BeforeEach
    void aufbau() {
        CardService cardService = mock(CardService.class);
        controller = new LandingController(mock(CustomerService.class), cardService,
                mock(GoogleWalletService.class), mock(RewardService.class));
        shop = mock(Shop.class);
        when(shop.getName()).thenReturn("Cafe Test");
        Card card = Card.create(shop, "Kaffee", "x", 10, "Kaffee gratis");
        when(cardService.getById("CARD-1")).thenReturn(card);
    }

    private void nfc(boolean an, String geheim) {
        ReflectionTestUtils.setField(controller, "nfcEnabled", an);
        ReflectionTestUtils.setField(controller, "nfcCookieSecret", geheim);
    }

    private String seite(String lang) {
        return controller.newCustomerPage("CARD-1", lang).getBody();
    }

    @Test
    void ohneAnmeldung_hinweisStehtAuchDa() {
        nfc(true, "geheim-mindestens-32-zeichen-lang-0123456789");
        when(shop.isAnmeldungOhneMail()).thenReturn(true);
        assertThat(seite(null)).contains(LandingController.escapeHtml(Texts.t("de", "signup.normal_tab")));
    }

    @Test
    void nfcAn_hinweisSteht() {
        nfc(true, "geheim-mindestens-32-zeichen-lang-0123456789");
        assertThat(seite(null)).contains(LandingController.escapeHtml(Texts.t("de", "signup.normal_tab")));
        assertThat(Texts.t("de", "signup.normal_tab")).contains("normalen Tab");
    }

    @Test
    void nfcAn_inDerGewaehltenSprache() {
        nfc(true, "geheim-mindestens-32-zeichen-lang-0123456789");
        assertThat(seite("en")).contains(LandingController.escapeHtml(Texts.t("en", "signup.normal_tab")));
    }

    @Test
    void nfcAus_keinHinweis() {
        nfc(false, "geheim-mindestens-32-zeichen-lang-0123456789");
        assertThat(seite(null)).doesNotContain(LandingController.escapeHtml(Texts.t("de", "signup.normal_tab")));
    }

    @Test
    void ohneGeheimwert_keinHinweis() {
        nfc(true, "");
        assertThat(seite(null)).doesNotContain(LandingController.escapeHtml(Texts.t("de", "signup.normal_tab")));
    }
}
