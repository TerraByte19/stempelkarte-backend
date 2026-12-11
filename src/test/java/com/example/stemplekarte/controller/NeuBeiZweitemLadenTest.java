package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.service.AppleAnmeldung;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.EmailService;
import com.example.stemplekarte.service.GoogleAnmeldung;
import com.example.stemplekarte.service.QrPayload;
import com.example.stemplekarte.wallet.GoogleWalletService;
import com.example.stemplekarte.wallet.WalletNotifier;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Ein Kunde mit Karte bei Laden A kommt zum ersten Mal zu Laden B. Seit ein
 * alter Link eine geloeschte Karte nicht mehr still anlegt
 * (CustomerService.darfNachtraeglichAnlegen), legt ein blosser Aufruf bei B
 * nichts mehr an. Hier steht, dass trotzdem jeder echte Weg zu B geht: E-Mail,
 * Google, Apple, QR-Link, Empfehlungslink, NFC, Scan, 10er-Karte und Demo -
 * und dass eine geloeschte Karte auf keinem davon von selbst wiederkommt.
 *
 * Google und Apple sind Attrappen, Mail und Wallet auch. Eigene Datenbank.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:zweiterladentest;DB_CLOSE_DELAY=-1",
        "stempelkarte.nfc.enabled=true",
        "stempelkarte.nfc.cookie-secret=test-geheim-mindestens-32-zeichen-lang-ok"})
@AutoConfigureMockMvc
class NeuBeiZweitemLadenTest {

    /** Das Token ist hier einfach die E-Mail-Adresse. */
    @TestConfiguration
    static class Konfig {
        @Bean
        @Primary
        GoogleAnmeldung googleAttrappe() {
            return new GoogleAnmeldung("test.apps.googleusercontent.com") {
                @Override
                public Profil pruefe(String idToken) { return new Profil(idToken, "Ana"); }
            };
        }

        @Bean
        @Primary
        AppleAnmeldung appleAttrappe() {
            return new AppleAnmeldung("test.apple") {
                @Override
                public Profil pruefe(String idToken, String name) { return new Profil(idToken, "Ana"); }
            };
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;
    @Autowired private CustomerCardRepository customerCards;
    @Autowired private StaffTokenRepository staffTokens;
    @Autowired private CustomerService dienst;
    @MockitoBean private EmailService mail;
    @MockitoBean private GoogleWalletService google;
    @MockitoBean private WalletNotifier notifier;

    private final ObjectMapper json = new ObjectMapper();
    private Shop ladenB;
    private Card karteA, karteB;
    private Customer kunde;

    @BeforeEach
    void kundeMitKarteBeiA() {
        karteA = stempelkarte(laden("Laden A"));
        ladenB = laden("Laden B");
        karteB = stempelkarte(ladenB);
        kunde = dienst.registerForCardBestaetigt("Ana", UUID.randomUUID() + "@test.invalid", karteA.getId(),
                false, null, null, null).getCustomer();
    }

    // ── Aufbau ──────────────────────────────────────────────────────────

    private Shop laden(String name) {
        Shop s = Shop.create(UUID.randomUUID() + "@test.invalid", "hash", name, 3);
        s.setGeoBefreit(true);
        return shops.save(s);
    }

    private Card stempelkarte(Shop laden) {
        Card c = Card.create(laden, "Karte", "x", 10, "Kaffee");
        c.neuerNfcToken();
        return cards.save(c);
    }

    private MockHttpServletResponse ruf(MockHttpServletRequestBuilder anfrage) throws Exception {
        return mvc.perform(anfrage).andReturn().getResponse();
    }

    private static String text(MockHttpServletResponse antwort) throws Exception {
        return antwort.getContentAsString(StandardCharsets.UTF_8);
    }

    private MockHttpServletResponse sende(String pfad, Map<String, Object> inhalt, String staffToken) throws Exception {
        var p = post(pfad).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(inhalt));
        if (staffToken != null) p.header("X-Staff-Token", staffToken);
        return ruf(p);
    }

    /** Ergebnis: Adresse der Kartenseite aus der Antwort, null beim E-Mail-Weg. */
    private String anmelden(String weg, Card karte) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("cardId", karte.getId());
        m.put("marketingConsent", false);
        if (weg.equals("register")) {
            m.put("name", "Ana");
            m.put("email", kunde.getEmail());
        } else {
            m.put("credential", kunde.getEmail());
        }
        MockHttpServletResponse antwort = sende("/karte-neu/" + weg, m, null);
        assertThat(antwort.getStatus()).as(text(antwort)).isEqualTo(200);
        return json.readTree(text(antwort)).path("url").asText(null);
    }

    private CustomerCard kundenkarte(Card karte) {
        return customerCards.findByCustomer_Id(kunde.getId()).stream()
                .filter(cc -> cc.getCard().getId().equals(karte.getId())).findFirst().orElse(null);
    }

    private String seite(Card karte) {
        return "/karte/" + kunde.getId() + "/" + karte.getId();
    }

    private String altesQr(Card karte) {
        return "{\"cid\":\"" + kunde.getId() + "\",\"cardId\":\"" + karte.getId() + "\"}";
    }

    /** Eine Karte bei A wie vorher, eine neue bei B, beide Seiten gehen auf. */
    private void hatBeideKarten() throws Exception {
        assertThat(customerCards.findByCustomer_Id(kunde.getId())).extracting(cc -> cc.getCard().getId())
                .containsExactlyInAnyOrder(karteA.getId(), karteB.getId());
        for (Card karte : new Card[]{karteA, karteB}) {
            assertThat(ruf(get(seite(karte))).getStatus()).isEqualTo(200);
            assertThat(ruf(get("/api/customer/" + kunde.getId() + "/card/" + karte.getId())).getStatus()).isEqualTo(200);
        }
    }

    // ── Anmelden bei B ──────────────────────────────────────────────────

    @Test
    void mitEmail_bestaetigungFuehrtZurNeuenKarte() throws Exception {
        assertThat(anmelden("register", karteB)).isNull();
        String token = customers.findById(kunde.getId()).orElseThrow().getConfirmToken();
        MockHttpServletResponse bestaetigt = ruf(get("/mail/confirm").param("token", token)
                .param("customerId", kunde.getId()).param("cardId", karteB.getId()));
        assertThat(bestaetigt.getStatus()).isEqualTo(302);
        assertThat(bestaetigt.getHeader("Location")).isEqualTo(seite(karteB));
        hatBeideKarten();
    }

    @Test
    void mitGoogle() throws Exception {
        assertThat(anmelden("register-google", karteB)).isEqualTo(seite(karteB));
        hatBeideKarten();
    }

    @Test
    void mitApple() throws Exception {
        assertThat(anmelden("register-apple", karteB)).isEqualTo(seite(karteB));
        hatBeideKarten();
    }

    /** Aushang (lange und kurze Adresse) und Empfehlungslink (ref) oeffnen dieselbe Anmeldeseite. */
    @Test
    void mitQrLinkOderEmpfehlung() throws Exception {
        for (String adresse : new String[]{"/karte-neu/" + karteB.getId(), "/" + karteB.getId(),
                "/karte-neu/" + karteB.getId() + "?ref=" + kunde.getId()}) {
            MockHttpServletResponse seite = ruf(get(adresse));
            assertThat(seite.getStatus()).as(adresse).isEqualTo(200);
            assertThat(text(seite)).as(adresse).contains("const CARD_ID = \"" + karteB.getId() + "\"");
        }
        // Oeffnen allein legt nichts an.
        assertThat(kundenkarte(karteB)).isNull();
        anmelden("register-google", karteB);
        hatBeideKarten();
    }

    /** Laden ohne Anmeldung: neuer Kunde ohne Namen, die Karte bei A bleibt unberuehrt. */
    @Test
    void ohneAnmeldung() throws Exception {
        ladenB.updateAnmeldungOhneMail(true);
        shops.save(ladenB);
        MockHttpServletResponse antwort = sende("/karte-neu/register-direkt", Map.of("cardId", karteB.getId()), null);
        assertThat(antwort.getStatus()).isEqualTo(200);
        assertThat(ruf(get(json.readTree(text(antwort)).path("url").asText())).getStatus()).isEqualTo(200);
        assertThat(customerCards.findByCustomer_Id(kunde.getId())).hasSize(1);
    }

    // ── Stempeln bei B ──────────────────────────────────────────────────

    /** Erstes Antippen fuehrt zur Anmeldung, nach dem Oeffnen der Karte gibt es den Stempel. */
    @Test
    void mitNfc() throws Exception {
        // Das Handy kennt nur die Karte bei A.
        Cookie[] vonA = ruf(get(seite(karteA))).getCookies();
        assertThat(vonA).isNotEmpty();
        String tag = "/t/" + karteB.getNfcToken() + "?weiter=1";
        assertThat(text(ruf(get(tag).cookie(vonA)))).contains("Noch keine Karte").contains(karteB.getId());
        assertThat(kundenkarte(karteB)).isNull();

        Cookie[] vonB = ruf(get(anmelden("register-google", karteB))).getCookies();
        assertThat(text(ruf(get(tag).cookie(vonB)))).contains("Stempel erhalten");
        assertThat(kundenkarte(karteB).getStamps()).isEqualTo(1);
        assertThat(kundenkarte(karteA).getStamps()).isZero();
        hatBeideKarten();
    }

    @Test
    void mitScanDurchDasPersonal_kurzerUndLangerCode() throws Exception {
        anmelden("register-google", karteB);
        String kasse = staffTokens.save(StaffToken.create(ladenB, "Kasse")).getToken();
        for (String qr : new String[]{QrPayload.fuer(kundenkarte(karteB)), altesQr(karteB)}) {
            MockHttpServletResponse antwort = sende("/api/scan", Map.of("qrPayload", qr, "count", 1), kasse);
            assertThat(antwort.getStatus()).as(text(antwort)).isEqualTo(200);
        }
        assertThat(kundenkarte(karteB).getStamps()).isEqualTo(2);
        hatBeideKarten();
    }

    @Test
    void mitPaketkauf() throws Exception {
        karteB = cards.save(Card.createPackage(ladenB, "10er-Karte", "x", 10, null));
        anmelden("register-apple", karteB);
        String kasse = staffTokens.save(StaffToken.create(ladenB, "Kasse")).getToken();
        MockHttpServletResponse antwort = sende("/api/scan/aufladen",
                Map.of("qrPayload", QrPayload.fuer(kundenkarte(karteB))), kasse);
        assertThat(antwort.getStatus()).as(text(antwort)).isEqualTo(200);
        assertThat(kundenkarte(karteB).getPaketRest()).isEqualTo(10);
        hatBeideKarten();
    }

    @Test
    void beiDerDemo() throws Exception {
        ladenB.setDemo(true);
        shops.save(ladenB);
        anmelden("register-google", karteB);
        MockHttpServletResponse antwort = sende("/api/public/demo/stempel",
                Map.of("customerId", kunde.getId(), "cardId", karteB.getId()), null);
        assertThat(antwort.getStatus()).as(text(antwort)).isEqualTo(200);
        assertThat(kundenkarte(karteB).getStamps()).isEqualTo(1);
        hatBeideKarten();
    }

    // ── Geloescht bleibt geloescht ──────────────────────────────────────

    /** Karte bei B geloescht: kein alter Link, Code oder Cookie legt sie wieder an. Neu anmelden geht. */
    @Test
    void geloeschteKarte_kommtAufKeinemAltenWegZurueck_neuAnmeldenGeht() throws Exception {
        ladenB.setDemo(true);
        shops.save(ladenB);
        Cookie[] altesCookie = ruf(get(anmelden("register-google", karteB))).getCookies();
        String kasse = staffTokens.save(StaffToken.create(ladenB, "Kasse")).getToken();
        sende("/api/scan", Map.of("qrPayload", altesQr(karteB), "count", 3), kasse);
        String kurz = QrPayload.fuer(kundenkarte(karteB));
        assertThat(dienst.karteBeiLadenLoeschen(kunde.getId(), ladenB.getId()))
                .isEqualTo(CustomerService.LadenLoeschErgebnis.NUR_LADEN);

        ruf(get(seite(karteB)));
        ruf(get("/api/customer/" + kunde.getId() + "/card/" + karteB.getId()));
        ruf(get("/api/customer/" + kunde.getId() + "/card/" + karteB.getId() + "/apple-pass"));
        assertThat(text(ruf(get("/t/" + karteB.getNfcToken() + "?weiter=1").cookie(altesCookie))))
                .doesNotContain("Stempel erhalten");
        for (String qr : new String[]{kurz, altesQr(karteB)}) {
            assertThat(sende("/api/scan", Map.of("qrPayload", qr, "count", 1), kasse).getStatus()).isNotEqualTo(200);
        }
        assertThat(sende("/api/public/demo/stempel",
                Map.of("customerId", kunde.getId(), "cardId", karteB.getId()), null).getStatus()).isNotEqualTo(200);
        assertThat(kundenkarte(karteB)).isNull();

        anmelden("register-google", karteB);
        assertThat(kundenkarte(karteB).getStamps()).isZero();
        hatBeideKarten();
    }

    /** Auch eine geloeschte 10er-Karte laedt der alte Code nicht wieder auf. */
    @Test
    void geloeschtePaketkarte_alterCodeLaedtNichtAuf() throws Exception {
        karteB = cards.save(Card.createPackage(ladenB, "10er-Karte", "x", 10, null));
        anmelden("register-google", karteB);
        String kasse = staffTokens.save(StaffToken.create(ladenB, "Kasse")).getToken();
        dienst.karteBeiLadenLoeschen(kunde.getId(), ladenB.getId());
        assertThat(sende("/api/scan/aufladen", Map.of("qrPayload", altesQr(karteB)), kasse).getStatus())
                .isNotEqualTo(200);
        assertThat(kundenkarte(karteB)).isNull();
    }
}
