package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.config.KundenLink;
import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.PointsRounding;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.RewardService;
import de.brendamour.jpasskit.PKField;
import de.brendamour.jpasskit.passes.PKGenericPass;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Link "Karte oeffnen" auf der Rueckseite (Apple) und in den Details
 * (Google). Vorher kam ein Kunde aus der Wallet nicht zurueck auf seine
 * Kartenseite - die Adresse stand nur in der Bestaetigungs-Mail.
 *
 * Festgenagelt wird: der Link zeigt auf die Kundenadresse (karte.stampit-app.de),
 * nicht auf onrender.com; er steht in jeder Kartenart und in der Sprache
 * des Kunden; ohne Kunden-ID oder Adresse gibt es lieber gar kein Feld als
 * einen kaputten Link.
 */
class KartenLinkTest {

    private static final String SERVER = "https://stempelkarte-backend.onrender.com";
    private static final String KUNDEN = "https://karte.stampit-app.de";

    @AfterEach
    void zuruecksetzen() {
        KundenLink.setze(null);
    }

    private ApplePassService dienst(String baseUrl) {
        AppProperties props = mock(AppProperties.class);
        when(props.baseUrl()).thenReturn(baseUrl);
        return new ApplePassService(props, mock(PassTemplateGenerator.class), mock(RewardService.class));
    }

    private Customer kunde(String id, String sprache) {
        Customer c = mock(Customer.class);
        when(c.getId()).thenReturn(id);
        when(c.getName()).thenReturn("Ayşe");
        when(c.getLanguage()).thenReturn(sprache);
        return c;
    }

    private static PKField linkFeld(PKGenericPass pass) {
        if (pass.getBackFields() == null) return null;
        return pass.getBackFields().stream()
                .filter(f -> "karte-link".equals(f.getKey())).findFirst().orElse(null);
    }

    private CustomerCard stempelKarte(String sprache) {
        Card card = Card.create(mock(Shop.class), "Kaffee", "10 Stempel", 10, "Gratis Kaffee");
        return CustomerCard.create(kunde("CUST-ABC", sprache), card);
    }

    @Test
    void apple_aufKundenadresse_mitLinkText() {
        KundenLink.setze(KUNDEN);
        CustomerCard cc = stempelKarte(null);

        PKField f = linkFeld(dienst(SERVER).baueFelder(cc.getCard(), cc, false));

        String url = KUNDEN + "/karte/CUST-ABC/" + cc.getCard().getId();
        assertThat(f).isNotNull();
        assertThat(f.getLabel()).isEqualTo("DEINE KARTE");
        assertThat(f.getValue()).isEqualTo(url);
        assertThat(f.getAttributedValue()).isEqualTo("<a href='" + url + "'>Karte öffnen</a>");
        assertThat(f.getValue().toString()).doesNotContain("onrender.com");
        // Soll nie klingeln.
        assertThat(f.getChangeMessage()).isNull();
    }

    @Test
    void apple_ohneKundenadresse_serveradresse() {
        CustomerCard cc = stempelKarte(null);
        PKField f = linkFeld(dienst(SERVER).baueFelder(cc.getCard(), cc, false));
        assertThat(f.getValue()).isEqualTo(SERVER + "/karte/CUST-ABC/" + cc.getCard().getId());
    }

    @Test
    void apple_steht_amEndeDerRueckseite() {
        // Hinten angehaengt: die bestehenden Felder rutschen nicht.
        Shop shop = mock(Shop.class);
        when(shop.getName()).thenReturn("Café Mokka");
        when(shop.hatNachrichtenFeld()).thenReturn(true);
        Card card = Card.create(shop, "Kaffee", "10 Stempel", 10, "Gratis Kaffee");
        CustomerCard cc = CustomerCard.create(kunde("CUST-ABC", null), card);

        PKGenericPass pass = dienst(SERVER).baueFelder(card, cc, false);
        assertThat(pass.getBackFields()).extracting(PKField::getKey)
                .containsExactly("nachricht", "karte-link");
    }

    @Test
    void apple_jedeKartenart_hatDenLink() {
        Shop shop = mock(Shop.class);
        Customer k = kunde("CUST-ABC", null);
        ApplePassService d = dienst(SERVER);

        Card punkte = Card.createPoints(shop, "Bistro", "Punkte", 20, PointsRounding.GENAU);
        Card mitglied = Card.createMember(shop, "Club", "x");
        Card paket = Card.createPackage(shop, "Yoga", "x", 10, "Kurse");
        Card raster = Card.create(shop, "Kaffee", "x", 10, "Gratis Kaffee");

        for (Card card : List.of(punkte, mitglied, paket, raster)) {
            CustomerCard cc = CustomerCard.create(k, card);
            assertThat(linkFeld(d.baueFelder(card, cc, true))).as(card.getName()).isNotNull();
        }

        // Gesperrte Karte (Willkommensgeschenk offen) ebenso.
        CustomerCard gesperrt = CustomerCard.create(k, raster);
        gesperrt.willkommenVormerken("Erster Tee gratis");
        assertThat(gesperrt.isWillkommenOffen()).isTrue();
        assertThat(linkFeld(d.baueFelder(raster, gesperrt, false))).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "ar", "tr"})
    void apple_inDerSpracheDesKunden(String sprache) {
        CustomerCard cc = stempelKarte(sprache);
        PKField f = linkFeld(dienst(SERVER).baueFelder(cc.getCard(), cc, false));
        assertThat(f.getLabel()).isEqualTo(Texts.t(sprache, "pass.card_link_label"));
        assertThat(f.getAttributedValue().toString())
                .endsWith("'>" + Texts.t(sprache, "pass.card_link_text") + "</a>");
        if (!"de".equals(sprache)) {
            assertThat(f.getLabel()).isNotEqualTo("DEINE KARTE");
        }
    }

    @Test
    void apple_ohneKundenId_keinFeld() {
        Card card = Card.create(mock(Shop.class), "Kaffee", "x", 10, "Gratis Kaffee");
        CustomerCard cc = CustomerCard.create(kunde(null, null), card);
        assertThat(linkFeld(dienst(SERVER).baueFelder(card, cc, false))).isNull();
    }

    @Test
    void apple_ohneAdresse_keinFeld() {
        CustomerCard cc = stempelKarte(null);
        assertThat(linkFeld(dienst(null).baueFelder(cc.getCard(), cc, false))).isNull();
    }

    // ── Google ──

    @Test
    void google_linkBaustein_aufKundenadresse() {
        KundenLink.setze(KUNDEN);
        CustomerCard cc = stempelKarte("en");

        var links = GoogleWalletService.kartenLinks(cc, SERVER, "en", null);

        assertThat(links.getUris()).hasSize(1);
        var uri = links.getUris().get(0);
        assertThat(uri.getId()).isEqualTo("karte");
        assertThat(uri.getUri()).isEqualTo(KUNDEN + "/karte/CUST-ABC/" + cc.getCard().getId());
        assertThat(uri.getDescription()).isEqualTo("Open card");
    }

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "ar", "tr"})
    void google_inDerSpracheDesKunden(String sprache) {
        var links = GoogleWalletService.kartenLinks(stempelKarte(sprache), SERVER, sprache, null);
        assertThat(links.getUris().get(0).getDescription()).isEqualTo(Texts.t(sprache, "gw.card_link"));
    }

    @Test
    void google_ohneKundenIdOderAdresse_keinBaustein() {
        Card card = Card.create(mock(Shop.class), "Kaffee", "x", 10, "Gratis Kaffee");
        assertThat(GoogleWalletService.kartenLinks(CustomerCard.create(kunde(null, null), card), SERVER, "de", null)).isNull();
        assertThat(GoogleWalletService.kartenLinks(stempelKarte(null), null, "de", null)).isNull();
    }

    // ── KundenLink ──

    @Test
    void kartenseite_fehlendeTeile_null() {
        assertThat(KundenLink.kartenseite(SERVER, "CUST-1", "CARD-1")).isEqualTo(SERVER + "/karte/CUST-1/CARD-1");
        assertThat(KundenLink.kartenseite(null, "CUST-1", "CARD-1")).isNull();
        assertThat(KundenLink.kartenseite(SERVER, null, "CARD-1")).isNull();
        assertThat(KundenLink.kartenseite(SERVER, "CUST-1", " ")).isNull();
    }
}
