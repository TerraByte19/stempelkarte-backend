package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.GoogleAnmeldung;
import com.example.stemplekarte.service.RewardService;
import com.example.stemplekarte.wallet.GoogleWalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Live-Funde 12.12. auf den Kundenseiten:
 * - K1: die Anmeldung fragt Name und E-Mail ab, verlinkte aber weder
 *   Datenschutz noch Impressum.
 * - W-C: in Instagram/Facebook/WhatsApp (eigenes Fenster) gehen weder Apple
 *   Wallet noch "Weiter mit Google" - die Kunden bekamen keinen Hinweis.
 * - W-D: iPadOS-Safari meldet sich als Mac. Nach der Fable-Pruefung bleibt das
 *   iPad vorerst wie ein Rechner (Pass auf dem iPad nicht geprueft).
 */
class KundenSeiteHinweiseTest {

    private CustomerService kunden;
    private CardService karten;
    private LandingController controller;
    private Shop shop;
    private Card card;

    @BeforeEach
    void aufbau() {
        kunden = mock(CustomerService.class);
        karten = mock(CardService.class);
        controller = new LandingController(kunden, karten, mock(GoogleWalletService.class), mock(RewardService.class));
        ReflectionTestUtils.setField(controller, "baseUrl", "https://api.example");
        shop = mock(Shop.class);
        when(shop.getName()).thenReturn("Café Nord");
        card = Card.create(shop, "Kaffee", "x", 10, "Gratis Kaffee");
        when(karten.getById("CARD-1")).thenReturn(card);
    }

    @Test
    void anmeldung_verlinktDatenschutzUndImpressumUnterDemKnopf() {
        String html = controller.newCustomerPage("CARD-1", null).getBody();
        assertThat(html).contains("Infos zu deinen Daten:")
                .contains("href='https://www.stampit-app.de/datenschutz'")
                .contains("href='https://www.stampit-app.de/impressum'");
        assertThat(html.indexOf("onclick=\"getCard()\"")).isLessThan(html.indexOf("/datenschutz'"));
        // Im Formular, also vor der Erfolgsmeldung und der Sprachleiste.
        assertThat(html.indexOf("/datenschutz'")).isLessThan(html.indexOf("id=\"success\""));

        assertThat(controller.newCustomerPage("CARD-1", "en").getBody())
                .contains("About your data:").contains(">Privacy policy</a>").contains(">Legal notice</a>");
    }

    @Test
    void anmeldung_ohneMail_undKartenseite_habenDieLinksAuch() {
        when(shop.isAnmeldungOhneMail()).thenReturn(true);
        assertThat(controller.newCustomerPage("CARD-1", null).getBody())
                .contains("/datenschutz'").contains("/impressum'").contains("id='inapp'");

        String seite = kartenSeite();
        assertThat(seite).contains("class='recht'").contains("/datenschutz'").contains("/impressum'");
        assertThat(seite.indexOf("class='recht'")).isLessThan(seite.indexOf("class='sprachen'"));
    }

    @Test
    void inAppBrowser_hinweisObenInDerKarte_aufAnmeldungUndKartenseite() {
        for (String html : new String[]{controller.newCustomerPage("CARD-1", null).getBody(), kartenSeite()}) {
            assertThat(html).contains("<div class=\"card\"><div id='inapp'")
                    .contains("Für Apple/Google Wallet bitte im Browser öffnen")
                    .contains("„In Safari öffnen“").contains("„In Chrome öffnen“")
                    .contains("/Instagram|FBAN|FBAV|FB_IAB|WhatsApp|BytedanceWebview|musical_ly|TikTok|Snapchat|LinkedInApp| Line\\/|Twitter/.test(ua)")
                    .contains("/; wv\\)/.test(ua)")
                    .contains("package=com.android.chrome;S.browser_fallback_url='")
                    .contains("encodeURIComponent(location.href) + ';end'");
            // versteckt, bis das Skript ein In-App-Fenster erkennt
            assertThat(html).contains("<div id='inapp' role='note' style='display:none;");
        }
        assertThat(controller.newCustomerPage("CARD-1", "tr").getBody())
                .contains("Apple/Google Wallet için lütfen sayfayı tarayıcıda aç");
    }

    @Test
    void inAppBrowser_blendetGoogleAus_undEmailWirdHauptknopf() {
        ReflectionTestUtils.setField(controller, "googleAnmeldung", new GoogleAnmeldung("123.apps.googleusercontent.com"));
        String html = controller.newCustomerPage("CARD-1", null).getBody();
        assertThat(html).contains("class='g_id_signin'")
                .contains("html.inapp .g_id_signin, html.inapp #g_id_onload { display: none !important; }")
                .contains("k.classList.remove('zweit')");
    }

    @Test
    void ipad_meldetSichAlsMac_bleibtVorerstWieEinRechner() {
        String seite = kartenSeite();
        assertThat(seite).contains("const isIOS = /iPad|iPhone|iPod/.test(navigator.userAgent);")
                .doesNotContain("maxTouchPoints");
        assertThat(controller.newCustomerPage("CARD-1", null).getBody()).doesNotContain("maxTouchPoints");
    }

    @Test
    void wTextPasstZuAllenWegen() {
        ReflectionTestUtils.setField(controller, "googleAnmeldung", new GoogleAnmeldung("123.apps.googleusercontent.com"));
        assertThat(controller.newCustomerPage("CARD-1", null).getBody())
                .contains("Melde dich an und hol dir die Stempelkarte in deine Wallet.")
                .doesNotContain("Einmal tippen");
        assertThat(controller.newCustomerPage("CARD-1", "en").getBody())
                .contains("Sign up and get the stamp card into your wallet.");
    }

    private String kartenSeite() {
        Customer kunde = mock(Customer.class);
        when(kunde.getName()).thenReturn("Ana");
        CustomerCard cc = CustomerCard.create(kunde, card);
        when(kunden.getOrCreateCustomerCard("CUST-1", "CARD-1")).thenReturn(cc);
        return controller.landingPage("CUST-1", "CARD-1", null).getBody();
    }
}
