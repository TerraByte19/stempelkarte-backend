package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.service.RewardService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.http.LowLevelHttpResponse;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import com.google.api.services.walletobjects.Walletobjects;
import com.google.auth.oauth2.ServiceAccountCredentials;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Testkarte aus dem Karten-Editor in Google Wallet
 * (GoogleWalletService#vorschauSaveUrl), gemessen an dem, was wirklich ueber
 * die Leitung ginge (echter Google-Client, nachgestellte Leitung).
 *
 * Das Wichtigste: die Klasse des Ladens ("shop_...") wird nie angefasst - an
 * ihr haengen alle echten Kundenkarten, ein ungespeichertes Design stuende
 * sonst sofort bei jedem Kunden. Und keine Kundenkarte, kein Merker
 * google_geholt: die Datenbank wird gar nicht gefragt.
 */
class GoogleVorschauTest {

    private final List<String> urls = new ArrayList<>();
    private final List<String> inhalte = new ArrayList<>();
    private int status = 200;

    private final CustomerCardRepository repo = mock(CustomerCardRepository.class);
    private final ObjectMapper json = new ObjectMapper();
    private GoogleWalletService google;
    private Shop shop;
    private Card karte;

    @BeforeEach
    void aufbau() throws Exception {
        MockHttpTransport leitung = new MockHttpTransport() {
            @Override
            public LowLevelHttpRequest buildRequest(String method, String url) {
                return new MockLowLevelHttpRequest(url) {
                    @Override
                    public LowLevelHttpResponse execute() throws IOException {
                        urls.add(method + " " + url);
                        String body = getContentAsString();
                        if (!body.isEmpty()) inhalte.add(body);
                        return new MockLowLevelHttpResponse().setStatusCode(status)
                                .setContentType("application/json").setContent("{}");
                    }
                };
            }
        };
        var schluessel = KeyPairGenerator.getInstance("RSA");
        schluessel.initialize(2048);
        var creds = ServiceAccountCredentials.newBuilder()
                .setClientEmail("test@test.invalid")
                .setPrivateKey(schluessel.generateKeyPair().getPrivate())
                .build();
        var props = new AppProperties(10, "https://server.test", null,
                new AppProperties.Google("338", "klasse", ""), null, null);
        google = new GoogleWalletService(props, repo, mock(RewardService.class), creds,
                new Walletobjects.Builder(leitung, GsonFactory.getDefaultInstance(), null)
                        .setApplicationName("Test").build());

        shop = Shop.create("g@test.invalid", "hash", "Laden", 3);
        karte = Card.create(shop, "Kaffeekarte", "x", 10, "Kaffee");
    }

    private CustomerCard testKarte(String bg) {
        Card kopie = karte.vorschauKopie(shop);
        kopie.updateColors(bg, null, null);
        kopie.setName("Neuer Name");
        return CustomerCard.vorschau(Customer.vorschau("TEST · Max Muster", "de"), kopie, 3, 0, 0);
    }

    private JsonNode jwtPayload(String saveUrl) throws Exception {
        String jwt = saveUrl.substring("https://pay.google.com/gp/v/save/".length());
        return json.readTree(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]));
    }

    @Test
    void eigeneKlasseJeKarte_nieDieDesLadens() throws Exception {
        String url = google.vorschauSaveUrl(testKarte("#102030"));

        String klasse = "338.vorschau_" + karte.getId().replace("-", "_");
        String objekt = "338.VORSCHAU_" + karte.getId().replace("-", "_");
        assertThat(urls).isNotEmpty().noneMatch(u -> u.contains("shop_"));
        assertThat(urls).anyMatch(u -> u.contains("/loyaltyClass/" + klasse));
        assertThat(urls).anyMatch(u -> u.contains("/loyaltyObject/" + objekt));
        assertThat(String.join("\n", inhalte)).doesNotContain("shop_")
                .contains("#102030").contains("Neuer Name");

        JsonNode p = jwtPayload(url);
        assertThat(p.path("typ").asText()).isEqualTo("savetowallet");
        JsonNode o = p.path("payload").path("loyaltyObjects").get(0);
        assertThat(o.path("id").asText()).isEqualTo(objekt);
        assertThat(o.path("classId").asText()).isEqualTo(klasse);
    }

    @Test
    void keineKundenkarte_keinMerker_keineDatenbank() {
        google.altkartenStoppen(true);
        google.vorschauSaveUrl(testKarte("#102030"));
        verifyNoInteractions(repo);
        assertThat(google.altkartenStoppen()).isTrue();
    }

    @Test
    void objekt_traegtTestHinweis_undKeinenKartenLink() {
        google.vorschauSaveUrl(testKarte("#102030"));
        String alles = String.join("\n", inhalte);
        assertThat(alles).contains("\"vorschau\"").contains("TEST - NUR VORSCHAU")
                .contains("TEST · Max Muster").contains("3/10")
                // Google-Text: aendert sich beim erneuten Testen (nicht "keine Updates").
                .contains("erneut").doesNotContain("keine Updates")
                .doesNotContain("\"karte\"").doesNotContain("/api/customer/");
    }

    @Test
    void googleLehntAb_fehlerGehtAnDenLaden() {
        status = 500;
        assertThatThrownBy(() -> google.vorschauSaveUrl(testKarte("#102030")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void echteKundenkarte_wirdAbgelehnt() {
        CustomerCard echt = CustomerCard.create(Customer.create("Echt", "e@test.invalid"), karte);
        assertThatThrownBy(() -> google.vorschauSaveUrl(echt)).isInstanceOf(IllegalArgumentException.class);
        assertThat(urls).isEmpty();
    }

    @Test
    void jwtNurMitIdUndKlasse() throws Exception {
        String url = google.vorschauSaveUrl(testKarte("#102030"));
        String payload = new String(Base64.getUrlDecoder().decode(
                url.substring(url.lastIndexOf('/') + 1).split("\\.")[1]), StandardCharsets.UTF_8);
        assertThat(jwtPayload(url).path("payload").path("loyaltyObjects").get(0).size()).isEqualTo(2);
        assertThat(payload).doesNotContain("Max Muster");
    }
}
