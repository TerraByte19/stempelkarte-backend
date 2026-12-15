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
import org.springframework.test.util.ReflectionTestUtils;
import com.example.stemplekarte.service.AgbService;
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
 *   <li>Nach dem Abschluss gibt es immer genau eine Stempelkarte mit
 *       Praemie, auch wenn alles uebersprungen wurde oder "Fertig" doppelt
 *       und gleichzeitig kommt.</li>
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

    /**
     * Schritt 1 nimmt den Inhaber mit (AVV, Rechtspruefung Frage 3: vor der
     * ersten Karte). Ohne Feld (aeltere App) bleibt der Schritt wie bisher;
     * ein ungueltiger Name ist 400 und speichert auch die Adresse nicht.
     */
    @Test
    void inhaberKommtMitDerAdresse() throws Exception {
        Shop s = laden(true);
        mvc.perform(als(s, put("/api/shop/me/einrichtung/adresse")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"strasse\":\"Weg 1\",\"plz\":\"10115\",\"ort\":\"Berlin\",\"inhaber\":\" Ali  Yilmaz \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inhaber").value("Ali Yilmaz"));
        assertThat(shops.findById(s.getId()).orElseThrow().getInhaber()).isEqualTo("Ali Yilmaz");
        mvc.perform(als(s, get("/api/shop/me/einrichtung")))
                .andExpect(jsonPath("$.inhaber").value("Ali Yilmaz"));

        // Aeltere App ohne Feld: Adresse geht, der Inhaber bleibt.
        mvc.perform(als(s, put("/api/shop/me/einrichtung/adresse")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"strasse\":\"Weg 2\",\"plz\":\"10115\",\"ort\":\"Berlin\"}"))
                .andExpect(status().isOk());
        assertThat(shops.findById(s.getId()).orElseThrow().getInhaber()).isEqualTo("Ali Yilmaz");

        mvc.perform(als(s, put("/api/shop/me/einrichtung/adresse")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"strasse\":\"Weg 3\",\"plz\":\"10115\",\"ort\":\"Berlin\",\"inhaber\":\"--\"}"))
                .andExpect(status().isBadRequest());
        assertThat(shops.findById(s.getId()).orElseThrow().getAdresse()).isEqualTo("Weg 2, 10115 Berlin");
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

    /**
     * Inhaber erst Pflicht, wenn die Zustimmung scharf ist (AGB_VERSION und
     * AVV_VERSION gesetzt). Heute (ohne Fassungen) schliesst auch die alte
     * App ohne Inhaber-Feld ab.
     */
    @Test
    void inhaberPflichtErstMitScharferZustimmung() throws Exception {
        Shop heute = laden(true);
        mvc.perform(als(heute, put("/api/shop/me/einrichtung/adresse")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"strasse\":\"Weg 1\",\"plz\":\"10115\",\"ort\":\"Berlin\"}"))
                .andExpect(status().isOk());
        mvc.perform(als(heute, get("/api/shop/me/einrichtung"))).andExpect(jsonPath("$.inhaberPflicht").value(false));
        mvc.perform(als(heute, post("/api/shop/me/einrichtung/fertig"))).andExpect(status().isOk());

        Object vorher = ReflectionTestUtils.getField(service, "agb");
        AgbService scharf = org.mockito.Mockito.mock(AgbService.class);
        org.mockito.Mockito.when(scharf.fassungenGesetzt()).thenReturn(true);
        ReflectionTestUtils.setField(service, "agb", scharf);
        try {
            Shop neu = laden(true);
            mvc.perform(als(neu, put("/api/shop/me/einrichtung/adresse")).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"strasse\":\"Weg 1\",\"plz\":\"10115\",\"ort\":\"Berlin\"}"))
                    .andExpect(status().isOk());
            mvc.perform(als(neu, get("/api/shop/me/einrichtung"))).andExpect(jsonPath("$.inhaberPflicht").value(true));
            mvc.perform(als(neu, post("/api/shop/me/einrichtung/fertig"))).andExpect(status().isBadRequest());

            mvc.perform(als(neu, put("/api/shop/me/einrichtung/adresse")).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"strasse\":\"Weg 1\",\"plz\":\"10115\",\"ort\":\"Berlin\",\"inhaber\":\"Ali Yilmaz\"}"))
                    .andExpect(status().isOk());
            mvc.perform(als(neu, post("/api/shop/me/einrichtung/fertig"))).andExpect(status().isOk());
        } finally {
            ReflectionTestUtils.setField(service, "agb", vorher);
        }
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

    /** Das Symbol liegt auf einem weissen Kreis: Beige oder Gelb waere dort kaum zu sehen. */
    @Test
    void stempelFarbeJederVorlageIstAufWeissLesbar() {
        for (com.example.stemplekarte.service.KartenVorlage v : com.example.stemplekarte.service.KartenVorlage.values()) {
            java.awt.Color c = java.awt.Color.decode(v.stempelFarbe);
            double hell = 0.2126 * linear(c.getRed()) + 0.7152 * linear(c.getGreen()) + 0.0722 * linear(c.getBlue());
            assertThat(1.05 / (hell + 0.05)).as(v.name()).isGreaterThan(4.5);
        }
    }

    private static double linear(int kanal) {
        double k = kanal / 255.0;
        return k <= 0.03928 ? k / 12.92 : Math.pow((k + 0.055) / 1.055, 2.4);
    }

    private Shop ladenMitAdresse() {
        Shop s = laden(true);
        s.setAdresse("Weg 1, 10115 Berlin");
        return shops.save(s);
    }

    @Test
    void allesUebersprungen_abschlussLegtGenauEineKarteAn() throws Exception {
        Shop s = ladenMitAdresse();
        assertThat(aktiveKarten(s)).isEmpty();
        // Zweimal nacheinander: der Doppelklick darf keine zweite anlegen.
        mvc.perform(als(s, post("/api/shop/me/einrichtung/fertig"))).andExpect(status().isOk());
        mvc.perform(als(s, post("/api/shop/me/einrichtung/fertig"))).andExpect(status().isOk());
        assertThat(aktiveKarten(s)).singleElement().satisfies(k -> {
            assertThat(k.isStamp()).isTrue();
            assertThat(k.getName()).isEqualTo("Treuekarte");
            assertThat(k.getRewardText()).isEqualTo("1 Geschenk gratis");
            assertThat(k.getRewardThreshold()).isEqualTo(10);
            assertThat(k.getWalletStyle()).isEqualTo("grid");
            assertThat(k.getStampPreset()).isEqualTo("star");
        });
        // Nichts gewaehlt heisst nichts gewaehlt - die Branche bleibt leer.
        assertThat(shops.findById(s.getId()).orElseThrow().getBranche()).isNull();
    }

    @Test
    void abschlussLaesstEineFertigeKarteInRuhe() throws Exception {
        Shop s = ladenMitAdresse();
        karte(s, "{\"branche\":\"CAFE\",\"rewardThreshold\":6,\"rewardText\":\"1 Croissant gratis\"}")
                .andExpect(status().isOk());
        mvc.perform(als(s, post("/api/shop/me/einrichtung/fertig"))).andExpect(status().isOk());
        assertThat(aktiveKarten(s)).singleElement().satisfies(k -> {
            assertThat(k.getRewardText()).isEqualTo("1 Croissant gratis");
            assertThat(k.getRewardThreshold()).isEqualTo(6);
        });
    }

    @Test
    void brancheUebersprungen_leereAnfrageLegtDieNeutraleKarteAn() throws Exception {
        Shop s = laden(true);
        // So meldet das Frontend "Später machen" im Branchen-Schritt.
        karte(s, "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Treuekarte"))
                .andExpect(jsonPath("$.rewardText").value("1 Geschenk gratis"))
                .andExpect(jsonPath("$.stampPreset").value("star"))
                .andExpect(jsonPath("$.stampColor").value("#3C3489"))
                .andExpect(jsonPath("$.stampIconType").value("preset"))
                .andExpect(jsonPath("$.stampIconUrl").value(""))
                .andExpect(jsonPath("$.walletStyle").value("grid"));
        assertThat(aktiveKarten(s)).hasSize(1);
        assertThat(shops.findById(s.getId()).orElseThrow().getBranche()).isNull();
    }

    @Test
    void stempelSchritt_symbolUeberDenEditorEndpunkt_eigenesBildUeberlebtDenBranchenwechsel() throws Exception {
        Shop s = laden(true);
        String id = json.readTree(karte(s, "{\"branche\":\"CAFE\"}").andReturn().getResponse().getContentAsString())
                .path("id").asText();
        // Der Assistent speichert das Symbol ueber denselben Weg wie der Karten-Editor.
        mvc.perform(als(s, put("/api/shop/cards/" + id + "/design")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"stampIconType\":\"preset\",\"stampPreset\":\"dot\",\"walletStyle\":\"grid\"}"))
                .andExpect(status().isOk());
        // Die Praemie danach laesst das Symbol stehen.
        karte(s, "{\"rewardThreshold\":8}").andExpect(jsonPath("$.stampPreset").value("dot"));
        // Neue Branche = neue Vorlage, also auch ihr Symbol.
        karte(s, "{\"branche\":\"FRISEUR\"}").andExpect(jsonPath("$.stampPreset").value("star"))
                .andExpect(jsonPath("$.stampIconType").value("preset"));

        Card k = karten.findById(id).orElseThrow();
        k.setStampIconUrl("https://res.cloudinary.com/demo/stempel.png");
        k.updateDesign(null, "upload", null, null, null);
        karten.save(k);
        karte(s, "{\"branche\":\"DOENER\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.stampIconType").value("upload"))
                .andExpect(jsonPath("$.stampIconUrl").value("https://res.cloudinary.com/demo/stempel.png"));
        // Nach dem Neuladen des Assistenten ist das Bild noch da.
        mvc.perform(als(s, get("/api/shop/me/einrichtung")))
                .andExpect(jsonPath("$.karte.stampIconType").value("upload"))
                .andExpect(jsonPath("$.karte.stampIconUrls.length()").value(1));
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
        Runnable klick = () -> service.karte(s.getId(), new EinrichtungService.KartenWunsch("CAFE", null, null,
                null, null, null, null));
        gleichzeitig(klick, klick);
        assertThat(aktiveKarten(s)).hasSize(1);
    }

    @Test
    void zweimalFertigGleichzeitig_undFertigNebenKarte_nurEineKarte() throws Exception {
        Shop s = ladenMitAdresse();
        Runnable fertig = () -> service.fertig(s.getId(), Instant.now());
        gleichzeitig(fertig, fertig);
        assertThat(aktiveKarten(s)).hasSize(1);

        // "Branche ueberspringen" laeuft noch, waehrend "Fertig" schon kommt.
        // Wer zu spaet ist, bekommt 409 - eine zweite Karte entsteht nie.
        Shop z = ladenMitAdresse();
        gleichzeitig(() -> service.fertig(z.getId(), Instant.now()), () -> {
            try {
                service.karte(z.getId(), new EinrichtungService.KartenWunsch(null, null, null, null, null, null, null));
            } catch (org.springframework.web.server.ResponseStatusException e) {
                if (e.getStatusCode().value() != 409) throw e;
            }
        });
        assertThat(aktiveKarten(z)).hasSize(1);
    }

    /** Beide Aufrufe starten im selben Moment; jeder Fehler laesst den Test scheitern. */
    private static void gleichzeitig(Runnable erster, Runnable zweiter) throws Exception {
        java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
        java.util.List<Throwable> fehler = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        java.util.function.Function<Runnable, Thread> faden = aufruf -> new Thread(() -> {
            try {
                start.await(5, java.util.concurrent.TimeUnit.SECONDS);
                aufruf.run();
            } catch (Throwable t) {
                fehler.add(t);
            }
        });
        Thread a = faden.apply(erster);
        Thread b = faden.apply(zweiter);
        a.start();
        b.start();
        a.join(20_000);
        b.join(20_000);
        assertThat(fehler).isEmpty();
    }
}
