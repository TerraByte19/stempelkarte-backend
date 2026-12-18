package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.service.RewardService;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Google bekommt nur Daten von Kunden, die ihre Karte in Google Wallet haben.
 * Und umgekehrt: wer sie dort hat (oder haben koennte), verliert kein Update.
 *
 * Gemessen wird, was wirklich ueber die Leitung ginge: der echte Google-Client
 * mit nachgestellter Leitung, es geht nichts ins Netz.
 */
class GoogleNurMitWalletTest {

    /** Antwort von GET loyaltyObject: Status und hasUsers (null = Feld fehlt). */
    private int objektStatus = 200;
    private Boolean hasUsers = true;
    private int patchStatus = 200;
    private final List<String> aufrufe = new ArrayList<>();
    private final List<String> inhalte = new ArrayList<>();

    private final CustomerCardRepository repo = mock(CustomerCardRepository.class);
    private GoogleWalletService google;
    private CustomerCard cc;

    @BeforeEach
    void aufbau() throws Exception {
        MockHttpTransport leitung = new MockHttpTransport() {
            @Override
            public LowLevelHttpRequest buildRequest(String method, String url) {
                return new MockLowLevelHttpRequest(url) {
                    @Override
                    public LowLevelHttpResponse execute() throws IOException {
                        return antwort(method, url, getContentAsString());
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

        Shop shop = Shop.create("l@test.invalid", "hash", "Laden", 3);
        Card karte = Card.create(shop, "Kaffeekarte", "x", 10, "Kaffee");
        cc = CustomerCard.create(Customer.create("Maxi Muster", "m@test.invalid"), karte);
        when(repo.findById(cc.getId())).thenReturn(Optional.of(cc));
    }

    private MockLowLevelHttpResponse antwort(String method, String url, String body) {
        boolean objekt = url.contains("/loyaltyObject");
        String was = url.contains("/addMessage") ? "addMessage"
                : method.equals("PATCH") ? "patch" : method.equals("GET") ? "get" : "insert";
        aufrufe.add((objekt ? "objekt:" : "klasse:") + was);
        if (!body.isEmpty()) inhalte.add(body);
        int status = 200;
        String json = "{}";
        if (objekt) {
            status = was.equals("get") ? objektStatus : was.equals("insert") ? 200 : patchStatus;
            if (was.equals("get") && status == 200 && hasUsers != null) json = "{\"hasUsers\":" + hasUsers + "}";
        }
        return new MockLowLevelHttpResponse().setStatusCode(status)
                .setContentType("application/json").setContent(json);
    }

    /** Karte von vor der Spalte google_geholt: steht in der Datenbank leer. */
    private void altbestand() {
        merker(null);
    }

    private void merker(Boolean geholt) {
        ReflectionTestUtils.setField(cc, "googleGeholt", geholt);
    }

    private void alleNachrichten() {
        google.notifyUpdate(cc.getId());
        google.notifyUpdate(cc.getId(), GoogleWalletService.Meldung.STEMPEL);
        google.notifyCardFull(cc.getId(), "Kaffee");
        google.notifyFreigeschaltet(cc.getId());
        google.sendeNachricht(cc.getId(), "Titel", "Text");
        google.sendeNachricht(cc.getId(), "Titel", "Text", "kampagne");
    }

    // ── iPhone-Kunden und Kunden ohne Wallet ────────────────────────────

    @Test
    void nieGedrueckt_googleErfaehrtGarNichts() {
        alleNachrichten();
        assertThat(aufrufe).isEmpty();
    }

    @Test
    void altbestand_ohneNutzer_nurDieFrageKeineDaten() {
        google.altkartenStoppen(true);
        altbestand();
        hasUsers = false;
        alleNachrichten();
        assertThat(aufrufe).hasSize(6).containsOnly("objekt:get");
        assertThat(inhalte).isEmpty();
    }

    @Test
    void altbestand_googleMeldeteGespeichert_bekommtTrotzHasUsersFalseAlles() {
        // Rueckmeldung "save" (GoogleRueckmeldung) schlaegt hasUsers=false
        google.altkartenStoppen(true);
        altbestand();
        ReflectionTestUtils.setField(cc, "googleGespeichert", true);
        hasUsers = false;
        alleNachrichten();
        assertThat(aufrufe).filteredOn("objekt:addMessage"::equals).hasSize(5);
        assertThat(aufrufe).filteredOn("objekt:patch"::equals).hasSize(2);
    }

    @Test
    void altbestand_googleMeldeteGeloescht_wieOhneRueckmeldung() {
        // "del" stoppt allein nichts - es bleibt bei hasUsers und dem Schalter
        google.altkartenStoppen(true);
        altbestand();
        ReflectionTestUtils.setField(cc, "googleGespeichert", false);
        hasUsers = false;
        alleNachrichten();
        assertThat(aufrufe).hasSize(6).containsOnly("objekt:get");
    }

    @Test
    void altbestand_schalterAus_bekommtTrotzHasUsersFalseAlles() {
        altbestand();
        hasUsers = false;
        alleNachrichten();
        assertThat(aufrufe).filteredOn("objekt:addMessage"::equals).hasSize(5);
        assertThat(aufrufe).filteredOn("objekt:patch"::equals).hasSize(2);
        assertThat(aufrufe).doesNotContain("objekt:insert");
    }

    @Test
    void altbestand_ohneObjekt_wirdNichtAngelegt() {
        altbestand();
        objektStatus = 404;
        alleNachrichten();
        assertThat(aufrufe).hasSize(6).containsOnly("objekt:get");
    }

    // ── Android-Kunden verlieren nichts ─────────────────────────────────

    @Test
    void altbestand_mitNutzer_bekommtStandUndMitteilung() {
        altbestand();
        cc.addStamp();
        google.notifyUpdate(cc.getId(), GoogleWalletService.Meldung.STEMPEL);
        assertThat(aufrufe).containsExactly("objekt:get", "klasse:get", "klasse:patch", "objekt:patch", "objekt:addMessage");
        assertThat(inhalte).anyMatch(b -> b.contains("\"1/10\""));
    }

    @Test
    void mitNutzer_alleNachrichtenKommenAn() {
        altbestand();
        alleNachrichten();
        assertThat(aufrufe).filteredOn("objekt:addMessage"::equals).hasSize(5);
        assertThat(aufrufe).filteredOn("objekt:patch"::equals).hasSize(2);
    }

    @Test
    void feldFehlt_wirdAktualisiert() {
        altbestand();
        hasUsers = null;
        google.notifyUpdate(cc.getId());
        assertThat(aufrufe).contains("objekt:patch");
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 429, 500, 503})
    void abfrageKlapptNicht_wirdTrotzdemAktualisiert(int status) {
        altbestand();
        objektStatus = status;
        google.notifyUpdate(cc.getId(), GoogleWalletService.Meldung.STEMPEL);
        assertThat(aufrufe).contains("objekt:patch", "objekt:addMessage");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void knopfGedrueckt_hasUsersStopptNie_egalWieDerSchalterSteht(boolean stoppen) {
        google.altkartenStoppen(stoppen);
        merker(true);
        hasUsers = false;
        alleNachrichten();
        assertThat(aufrufe).filteredOn("objekt:addMessage"::equals).hasSize(5);
        assertThat(aufrufe).filteredOn("objekt:patch"::equals).hasSize(2);
    }

    @Test
    void update_legtNieEinObjektAn() {
        altbestand();
        objektStatus = 500;
        patchStatus = 404;
        google.notifyUpdate(cc.getId());
        assertThat(aufrufe).contains("objekt:patch").doesNotContain("objekt:insert");
    }

    // ── Der Knopf "Zu Google Wallet" ────────────────────────────────────

    @Test
    void knopf_legtObjektMitFrischemStandAn() {
        objektStatus = 404;
        // Die Seite kennt noch 0 Stempel, in der Datenbank steht schon einer.
        CustomerCard veraltet = CustomerCard.create(cc.getCustomer(), cc.getCard());
        ReflectionTestUtils.setField(veraltet, "id", cc.getId());
        cc.addStamp();

        String url = google.generateSaveUrl(veraltet);

        assertThat(url).startsWith("https://pay.google.com/gp/v/save/");
        var reihenfolge = org.mockito.Mockito.inOrder(repo);
        reihenfolge.verify(repo).googleGeholt(cc.getId());
        reihenfolge.verify(repo).findById(cc.getId());
        assertThat(aufrufe).contains("objekt:insert");
        assertThat(inhalte).anyMatch(b -> b.contains("\"1/10\"") && b.contains("Maxi Muster"));
    }

    @Test
    void knopf_karteGeradeGeloescht_nichtsAnGoogle() {
        when(repo.findById(cc.getId())).thenReturn(Optional.empty());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> google.generateSaveUrl(cc))
                .isInstanceOf(java.util.NoSuchElementException.class);
        assertThat(aufrufe).isEmpty();
    }

    @Test
    void knopf_vorhandenesObjektWirdAufgefrischt() {
        hasUsers = false;
        google.generateSaveUrl(cc);
        verify(repo).googleGeholt(cc.getId());
        assertThat(aufrufe).contains("objekt:patch").doesNotContain("objekt:insert");
    }
}
