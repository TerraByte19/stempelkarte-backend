package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.EinrichtungService;
import com.example.stemplekarte.service.EmailService;
import com.example.stemplekarte.service.Geocoder;
import com.example.stemplekarte.service.StandortPflicht;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Einrichtungs-Assistent nach der Selbst-Anmeldung. Festgenagelt:
 *
 * <ul>
 *   <li>Nur selbst angemeldete Laeden sehen ihn; die vom Admin angelegten
 *       bekommen ihn nie (assistentOffen=false).</li>
 *   <li>Die Adresse wird gleich zum Standort - sonst duerfte der neue Laden
 *       nicht scannen (StandortPflicht). Nicht gefunden: Adresse bleibt,
 *       ein schon gesetzter Standort wird nicht geloescht.</li>
 *   <li>Branche wechseln legt keine zweite Karte an, sondern wendet die
 *       Vorlage auf dieselbe Karte an.</li>
 *   <li>Abschliessen geht nur mit Adresse (Pflichtschritt).</li>
 *   <li>Aendern nur, solange der Assistent offen ist, sonst 409. Vorher
 *       konnte jeder Laden jederzeit eine Vorlage ueber seine laufende Karte
 *       legen (Review 07.12.).</li>
 *   <li>Zwei gleichzeitige PUT /karte legen nicht zwei Karten an.</li>
 *   <li>Der Support-Zugang darf schauen, aber keine Vorlage anwenden und
 *       nicht abschliessen (409 wie bei den AGB).</li>
 * </ul>
 */
// Gleiche Einstellungen wie SelbstAnmeldungTest: derselbe Spring-Kontext wird wiederverwendet.
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:selbstanmeldung;DB_CLOSE_DELAY=-1",
        "stempelkarte.selbst-anmeldung.aktiv=true",
        "stempelkarte.gratis-monat-schluessel=test-geheimnis",
        "stempelkarte.selbst-anmeldung.mails-pro-tag=1000",
        "FRONTEND_URL=https://app.test"})
@AutoConfigureMockMvc
class EinrichtungTest {

    @Autowired private MockMvc mvc;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository karten;
    @Autowired private JwtService jwt;
    @Autowired private EinrichtungService service;
    @MockitoBean private EmailService mail;
    @MockitoBean private Geocoder geocoder;
    // Sonst ruft das Aendern einer Karte echt bei Google an (Dienstkonto liegt lokal).
    @MockitoBean private com.example.stemplekarte.wallet.GoogleWalletService googleWallet;

    private final ObjectMapper json = new ObjectMapper();

    private Shop laden(boolean selbst) {
        Shop s = Shop.create("einr-" + UUID.randomUUID().toString().substring(0, 8) + "@test.invalid",
                "hash", "Testladen", 3);
        if (selbst) s.setSelbstAngemeldetAm(Instant.now());
        return shops.save(s);
    }

    private MockHttpServletRequestBuilder als(Shop s, MockHttpServletRequestBuilder r) {
        return r.header("Authorization", "Bearer " + jwt.generateToken(s.getId(), s.getEmail()));
    }

    private ResultActions karte(Shop s, String body) throws Exception {
        return mvc.perform(als(s, put("/api/shop/me/einrichtung/karte"))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private List<Card> aktiveKarten(Shop s) {
        return karten.findByShopAndActiveTrue(shops.findById(s.getId()).orElseThrow());
    }

    @Test
    void nurSelbstAngemeldeteSehenDenAssistenten() throws Exception {
        mvc.perform(als(laden(false), get("/api/shop/me/einrichtung")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selbstAngemeldet").value(false))
                .andExpect(jsonPath("$.assistentOffen").value(false));
        mvc.perform(als(laden(true), get("/api/shop/me/einrichtung")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.assistentOffen").value(true))
                .andExpect(jsonPath("$.karte").isEmpty())
                .andExpect(jsonPath("$.vorlagen.length()").value(5))
                .andExpect(jsonPath("$.vorlagen[0].branche").value("CAFE"));
    }

    @Test
    void ohneLoginKeinZugang() throws Exception {
        mvc.perform(get("/api/shop/me/einrichtung")).andExpect(status().isForbidden());
    }

    @Test
    void adresseWirdZumStandort() throws Exception {
        when(geocoder.suche(contains("Hauptstraße 1"))).thenReturn(
                Optional.of(new Geocoder.Punkt(52.52, 13.405, "Hauptstraße 1, Berlin")));
        Shop s = laden(true);
        mvc.perform(als(s, put("/api/shop/me/einrichtung/adresse")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"strasse\":\" Hauptstraße 1 \",\"plz\":\"10115\",\"ort\":\"Berlin\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.adresse").value("Hauptstraße 1, 10115 Berlin"))
                .andExpect(jsonPath("$.standortGefunden").value(true));
        Shop neu = shops.findById(s.getId()).orElseThrow();
        assertThat(neu.getAdresse()).isEqualTo("Hauptstraße 1, 10115 Berlin");
        assertThat(neu.getLatitude()).isEqualTo(52.52);
        assertThat(StandortPflicht.darfScannen(neu, Instant.now())).isTrue();
    }

    @Test
    void adresseNichtGefunden_bleibtGespeichertUndAlterStandortBleibt() throws Exception {
        Shop s = laden(true);
        s.updateLockScreen(null, 48.1, 11.5);
        shops.save(s);
        mvc.perform(als(s, put("/api/shop/me/einrichtung/adresse")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"strasse\":\"Nirgendwo 99\",\"plz\":\"99999\",\"ort\":\"Irgendwo\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.standortGefunden").value(false));
        Shop neu = shops.findById(s.getId()).orElseThrow();
        assertThat(neu.getAdresse()).isEqualTo("Nirgendwo 99, 99999 Irgendwo");
        assertThat(neu.getLatitude()).isEqualTo(48.1);
    }

    @Test
    void adresseMussVollstaendigSein() throws Exception {
        Shop s = laden(true);
        mvc.perform(als(s, put("/api/shop/me/einrichtung/adresse")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"strasse\":\"\",\"plz\":\"10115\",\"ort\":\"Berlin\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(als(s, put("/api/shop/me/einrichtung/adresse")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"strasse\":\"Weg 1\",\"plz\":\"<b>\",\"ort\":\"Berlin\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void zuVieleAdressSuchenSind429() throws Exception {
        Shop s = laden(true);
        String body = "{\"strasse\":\"Weg 1\",\"plz\":\"10115\",\"ort\":\"Berlin\"}";
        for (int i = 0; i < 10; i++) {
            mvc.perform(als(s, put("/api/shop/me/einrichtung/adresse")).contentType(MediaType.APPLICATION_JSON)
                    .content(body)).andExpect(status().isOk());
        }
        mvc.perform(als(s, put("/api/shop/me/einrichtung/adresse")).contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isTooManyRequests());
    }

    @Test
    void brancheLegtKarteAusVorlageAnUndWechselBleibtBeiEinerKarte() throws Exception {
        Shop s = laden(true);
        String id = json.readTree(karte(s, "{\"branche\":\"cafe\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Kaffeekarte"))
                .andExpect(jsonPath("$.rewardThreshold").value(10))
                .andExpect(jsonPath("$.rewardText").value("1 Kaffee gratis"))
                .andExpect(jsonPath("$.stampPreset").value("coffee"))
                .andReturn().getResponse().getContentAsString()).path("id").asText();

        karte(s, "{\"branche\":\"FRISEUR\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.rewardText").value("1 Haarschnitt gratis"))
                .andExpect(jsonPath("$.colorBackground").value("#1F2A44"));

        assertThat(aktiveKarten(s)).hasSize(1);
        Shop neu = shops.findById(s.getId()).orElseThrow();
        assertThat(neu.getBranche()).isEqualTo("FRISEUR");
        // Die Farben gehen auch an den Laden (Mails, spaetere Karten).
        assertThat(neu.getColorBackground()).isEqualTo("#1F2A44");
    }

    @Test
    void praemieUndFarbenAendernDieKarte_ohneBrancheGiltSonstiges() throws Exception {
        Shop s = laden(true);
        karte(s, "{\"rewardThreshold\":8,\"rewardText\":\" 1 Croissant gratis \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Treuekarte"))
                .andExpect(jsonPath("$.rewardThreshold").value(8))
                .andExpect(jsonPath("$.rewardText").value("1 Croissant gratis"));
        karte(s, "{\"colorBackground\":\"#112233\",\"colorForeground\":\"#FFFFFF\",\"colorLabel\":\"#AABBCC\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.colorBackground").value("#112233"))
                .andExpect(jsonPath("$.rewardThreshold").value(8));
        assertThat(aktiveKarten(s)).hasSize(1);
    }

    @Test
    void falscheEingabenWerdenAbgelehnt() throws Exception {
        Shop s = laden(true);
        karte(s, "{\"branche\":\"BAECKEREI\"}").andExpect(status().isBadRequest());
        karte(s, "{\"rewardThreshold\":0}").andExpect(status().isBadRequest());
        karte(s, "{\"rewardText\":\"" + "x".repeat(26) + "\"}").andExpect(status().isBadRequest());
        karte(s, "{\"colorBackground\":\"red;background:url(x)\"}").andExpect(status().isBadRequest());
        assertThat(aktiveKarten(s)).isEmpty();
    }

    /** Laden-Logo ohne Original (Foto zu gross): die Karte behaelt kein aelteres. */
    @Test
    void ohneOriginalAmLadenFaelltAuchDasDerKarteWeg() throws Exception {
        Shop s = laden(true);
        s.update(null, "https://res.cloudinary.com/demo/logo1.png", null, null, null);
        s.setLogoOriginalUrl("https://res.cloudinary.com/demo/original1.png");
        shops.save(s);
        karte(s, "{\"branche\":\"CAFE\",\"logoUebernehmen\":true}").andExpect(status().isOk());
        assertThat(aktiveKarten(s).get(0).getLogoOriginalUrl()).isEqualTo("https://res.cloudinary.com/demo/original1.png");

        s = shops.findById(s.getId()).orElseThrow();
        s.update(null, "https://res.cloudinary.com/demo/logo2.png", null, null, null);
        s.setLogoOriginalUrl(null);
        shops.save(s);
        karte(s, "{\"logoUebernehmen\":true}").andExpect(status().isOk());

        Card karte = aktiveKarten(s).get(0);
        assertThat(karte.getLogoUrl()).isEqualTo("https://res.cloudinary.com/demo/logo2.png");
        assertThat(karte.getLogoOriginalUrl()).isNull();
    }

    @Test
    void logoDesLadensKommtAufDieKarte() throws Exception {
        Shop s = laden(true);
        s.update(null, "https://res.cloudinary.com/demo/logo.png", null, null, null);
        shops.save(s);
        karte(s, "{\"branche\":\"DOENER\",\"logoUebernehmen\":true}").andExpect(status().isOk())
                .andExpect(jsonPath("$.logoUrl").value("https://res.cloudinary.com/demo/logo.png"));
    }

    @Test
    void abschliessenNurMitAdresse() throws Exception {
        Shop s = laden(true);
        mvc.perform(als(s, post("/api/shop/me/einrichtung/fertig"))).andExpect(status().isBadRequest());

        mvc.perform(als(s, put("/api/shop/me/einrichtung/adresse")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"strasse\":\"Weg 1\",\"plz\":\"10115\",\"ort\":\"Berlin\"}"))
                .andExpect(status().isOk());
        mvc.perform(als(s, post("/api/shop/me/einrichtung/fertig"))).andExpect(status().isOk());
        mvc.perform(als(s, get("/api/shop/me/einrichtung")))
                .andExpect(jsonPath("$.assistentOffen").value(false))
                .andExpect(jsonPath("$.selbstAngemeldet").value(true));
    }

    @Test
    void nachDemAbschlussOderOhneSelbstAnmeldung409() throws Exception {
        Shop admin = laden(false);
        karte(admin, "{\"branche\":\"CAFE\"}").andExpect(status().isConflict());
        mvc.perform(als(admin, put("/api/shop/me/einrichtung/adresse")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"strasse\":\"Weg 1\",\"plz\":\"10115\",\"ort\":\"Berlin\"}"))
                .andExpect(status().isConflict());
        mvc.perform(als(admin, post("/api/shop/me/einrichtung/fertig"))).andExpect(status().isConflict());
        assertThat(aktiveKarten(admin)).isEmpty();

        Shop s = laden(true);
        s.setAdresse("Weg 1, 10115 Berlin");
        s.setEinrichtungFertigAm(Instant.now());
        shops.save(s);
        karte(s, "{\"branche\":\"CAFE\"}").andExpect(status().isConflict());
        assertThat(aktiveKarten(s)).isEmpty();
        // Doppelklick auf "Fertig": kein Fehler, nichts passiert.
        mvc.perform(als(s, post("/api/shop/me/einrichtung/fertig"))).andExpect(status().isOk());
        // Schauen geht weiter.
        mvc.perform(als(s, get("/api/shop/me/einrichtung"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.assistentOffen").value(false));
    }

    @Test
    void supportZugangDarfSchauenAberNichtAnwendenOderAbschliessen() throws Exception {
        Shop s = laden(true);
        s.setAdresse("Weg 1, 10115 Berlin");
        shops.save(s);
        String support = "Bearer " + jwt.generateSupportToken(s.getId());
        mvc.perform(get("/api/shop/me/einrichtung").header("Authorization", support))
                .andExpect(status().isOk());
        mvc.perform(put("/api/shop/me/einrichtung/karte").header("Authorization", support)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"branche\":\"CAFE\"}"))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/shop/me/einrichtung/fertig").header("Authorization", support))
                .andExpect(status().isConflict());
        Shop neu = shops.findById(s.getId()).orElseThrow();
        assertThat(neu.isAssistentOffen()).isTrue();
        assertThat(aktiveKarten(s)).isEmpty();
    }

    @Test
    void zweiGleichzeitigeKartenAnfragenLegenNurEineKarteAn() throws Exception {
        Shop s = laden(true);
        java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
        java.util.List<Throwable> fehler = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        Runnable klick = () -> {
            try {
                start.await(5, java.util.concurrent.TimeUnit.SECONDS);
                service.karte(s.getId(), new EinrichtungService.KartenWunsch("CAFE", null, null,
                        null, null, null, null));
            } catch (Throwable t) {
                fehler.add(t);
            }
        };
        Thread a = new Thread(klick);
        Thread b = new Thread(klick);
        a.start();
        b.start();
        a.join(20_000);
        b.join(20_000);
        assertThat(fehler).isEmpty();
        assertThat(aktiveKarten(s)).hasSize(1);
    }
}
