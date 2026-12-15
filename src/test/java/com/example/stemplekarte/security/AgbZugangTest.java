package com.example.stemplekarte.security;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AGB-Zustimmung durch die ECHTE Filterkette, Schalter an.
 * Nur der Inhaber (Rolle SHOP) stimmt zu, nicht der Support-Zugang des
 * Betreibers, keine Filiale. Ohne Zustimmung bleibt alles offen.
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:agbzugang;DB_CLOSE_DELAY=-1",
        "stempelkarte.agb.pflicht=true",
        "stempelkarte.agb.version=2027-01",
        "stempelkarte.avv.version=2027-01-avv"
})
@AutoConfigureMockMvc
class AgbZugangTest {

    // Neuer Dialog: beide Fassungen, dazu Inhaber und Anschrift (fehlen beim neuen Laden).
    private static final String ZUSTIMMUNG = "{\"version\":\"2027-01\",\"avvVersion\":\"2027-01-avv\","
            + "\"inhaber\":\"Erika Muster\",\"strasse\":\"Ringstraße 5\",\"plz\":\"70173\","
            + "\"ort\":\"Stuttgart\",\"language\":\"de\",\"unternehmer\":true}";

    @Autowired private com.example.stemplekarte.repository.ZustimmungNachweisRepository nachweise;

    @Autowired private MockMvc mockMvc;
    @Autowired private ShopRepository shops;
    @Autowired private JwtService jwt;

    private Shop neuerLaden() {
        return shops.save(Shop.create("agb-" + UUID.randomUUID() + "@test.invalid", "hash", "AGB-Test", 3));
    }

    private String bearer(String token) {
        return "Bearer " + token;
    }

    @Test
    void inhaber_siehtDialog_stimmtZu_undDerNachweisIstGespeichert() throws Exception {
        Shop s = neuerLaden();
        String token = bearer(jwt.generateToken(s.getId(), s.getEmail()));

        mockMvc.perform(get("/api/shop/me").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.agb.pflicht").value(true))
                .andExpect(jsonPath("$.agb.version").value("2027-01"))
                .andExpect(jsonPath("$.agb.avvVersion").value("2027-01-avv"))
                .andExpect(jsonPath("$.agb.angabenFehlen").value(true))
                .andExpect(jsonPath("$.agb.zustimmungNoetig").value(true));

        mockMvc.perform(post("/api/shop/agb").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(ZUSTIMMUNG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.akzeptiert").value(true))
                .andExpect(jsonPath("$.zustimmungNoetig").value(false));

        Shop gespeichert = shops.findById(s.getId()).orElseThrow();
        assertThat(gespeichert.getAgbVersion()).isEqualTo("2027-01");
        assertThat(gespeichert.getAgbAkzeptiertVon()).isEqualTo(s.getEmail());
        assertThat(gespeichert.getAgbAkzeptiertAm()).isNotNull();
        assertThat(gespeichert.hatAvvAkzeptiert("2027-01-avv")).isTrue();
        assertThat(gespeichert.getInhaber()).isEqualTo("Erika Muster");
        assertThat(gespeichert.getAdresse()).isEqualTo("Ringstraße 5, 70173 Stuttgart");
        var n = nachweise.findByShopIdOrderByZeitpunktAsc(s.getId());
        assertThat(n).hasSize(1);
        assertThat(n.get(0).getHakenText())
                .isEqualTo("Ich stimme den AGB und dem Vertrag zur Auftragsverarbeitung (AVV) zu. "
                        + "Sie gelten ab heute für meinen Laden.\n"
                        + "Ich melde meinen Laden als Unternehmer an, nicht als Privatperson.");
        assertThat(n.get(0).getUnternehmer()).isTrue();
        assertThat(n.get(0).getEmail()).isEqualTo(s.getEmail());
        assertThat(n.get(0).getSprache()).isEqualTo("de");

        mockMvc.perform(get("/api/shop/me").header("Authorization", token))
                .andExpect(jsonPath("$.agb.zustimmungNoetig").value(false))
                .andExpect(jsonPath("$.agb.akzeptierteVersion").value("2027-01"))
                .andExpect(jsonPath("$.inhaber").value("Erika Muster"))
                .andExpect(jsonPath("$.adresse").value("Ringstraße 5, 70173 Stuttgart"));
    }

    /** Fehlen Inhaber und Anschrift, nimmt der neue Dialog die Zustimmung nicht an (400). */
    @Test
    void neuerDialog_ohneAngaben_400_undNichtsGespeichert() throws Exception {
        Shop s = neuerLaden();
        mockMvc.perform(post("/api/shop/agb").header("Authorization", bearer(jwt.generateToken(s.getId(), s.getEmail())))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":\"2027-01\",\"avvVersion\":\"2027-01-avv\"}"))
                .andExpect(status().isBadRequest());
        Shop g = shops.findById(s.getId()).orElseThrow();
        assertThat(g.getAgbVersion()).isNull();
        assertThat(g.getAvvVersion()).isNull();
        assertThat(nachweise.findByShopIdOrderByZeitpunktAsc(s.getId())).isEmpty();
    }

    /** Profil: Inhaber und Anschrift aendern, beides Pflicht. */
    @Test
    void profil_vertragsangabenAendern() throws Exception {
        Shop s = neuerLaden();
        String token = bearer(jwt.generateToken(s.getId(), s.getEmail()));
        mockMvc.perform(put("/api/shop/me/vertragsangaben").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inhaber\":\"Ali Yilmaz\",\"strasse\":\"Hauptstraße 1\",\"plz\":\"10115\",\"ort\":\"Berlin\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inhaber").value("Ali Yilmaz"))
                .andExpect(jsonPath("$.adresse").value("Hauptstraße 1, 10115 Berlin"));
        mockMvc.perform(put("/api/shop/me/vertragsangaben").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inhaber\":\"\",\"strasse\":\"Hauptstraße 1\",\"plz\":\"10115\",\"ort\":\"Berlin\"}"))
                .andExpect(status().isBadRequest());
        assertThat(shops.findById(s.getId()).orElseThrow().getInhaber()).isEqualTo("Ali Yilmaz");

        // Support-Zugang: 409, die Angaben im Vertrag macht der Laden selbst.
        mockMvc.perform(put("/api/shop/me/vertragsangaben")
                        .header("Authorization", bearer(jwt.generateSupportToken(s.getId())))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inhaber\":\"Max Fremd\",\"strasse\":\"Weg 9\",\"plz\":\"10115\",\"ort\":\"Berlin\"}"))
                .andExpect(status().isConflict());
        assertThat(shops.findById(s.getId()).orElseThrow().getInhaber()).isEqualTo("Ali Yilmaz");
    }

    @Test
    void ohneZustimmung_bleibtDieApiOffen() throws Exception {
        Shop s = neuerLaden();
        String token = bearer(jwt.generateToken(s.getId(), s.getEmail()));
        // Stichproben: Karten, Tarif und Statistik antworten normal.
        for (String pfad : new String[]{"/api/shop/cards", "/api/shop/tarif", "/api/shop/stats/summary"}) {
            int code = mockMvc.perform(get(pfad).header("Authorization", token))
                    .andReturn().getResponse().getStatus();
            assertThat(code).as(pfad).isEqualTo(200);
        }
    }

    @Test
    void supportZugang_darfNichtZustimmen_undWirdNichtAbgemeldet() throws Exception {
        Shop s = neuerLaden();
        String token = bearer(jwt.generateSupportToken(s.getId()));
        // 409, nicht 403: auf 403 meldet das Frontend ab.
        mockMvc.perform(post("/api/shop/agb").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content(ZUSTIMMUNG))
                .andExpect(status().isConflict());
        assertThat(shops.findById(s.getId()).orElseThrow().getAgbVersion()).isNull();
    }

    @Test
    void filialeUndScanner_kommenNichtAnDieZustimmung() throws Exception {
        mockMvc.perform(post("/api/shop/agb").with(user("filiale").roles("FILIALE"))
                        .contentType(MediaType.APPLICATION_JSON).content(ZUSTIMMUNG))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/shop/agb").with(user("kasse").roles("API"))
                        .contentType(MediaType.APPLICATION_JSON).content(ZUSTIMMUNG))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/shop/agb")
                        .contentType(MediaType.APPLICATION_JSON).content(ZUSTIMMUNG))
                .andExpect(status().isForbidden());
    }

    @Test
    void falscheFassung_409() throws Exception {
        Shop s = neuerLaden();
        mockMvc.perform(post("/api/shop/agb").header("Authorization", bearer(jwt.generateToken(s.getId(), s.getEmail())))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":\"2026-12\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void oeffentlich_ohneAnmeldung() throws Exception {
        mockMvc.perform(get("/api/public/agb"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inKraft").value(true))
                .andExpect(jsonPath("$.version").value("2027-01"));
    }
}
