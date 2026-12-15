package com.example.stemplekarte.security;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.ZustimmungNachweisRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Der geplante Betrieb nach der Entscheidung vom 15.12.2026: AGB und AVV
 * stehen fest (beide Fassungen gesetzt), neue Laeden stimmen bei der
 * Selbst-Anmeldung zu - aber AGB_PFLICHT bleibt aus, Bestandslaeden werden
 * erst spaeter "auf Kommando" gefragt.
 *
 * <p>Haelt fest: fuer einen Bestandsladen passiert dann NICHTS. Kein Dialog,
 * Zustimmen geht nicht (409), am Laden und im Nachweis wird nichts
 * geschrieben. /agb zeigt die Fassung trotzdem als in Kraft - die neuen
 * Laeden haben ihr ja zugestimmt.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:agbpflichtaus;DB_CLOSE_DELAY=-1",
        "stempelkarte.agb.version=2027-01",
        "stempelkarte.avv.version=2027-01-avv"
})
@AutoConfigureMockMvc
class AgbPflichtAusMitFassungenTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ShopRepository shops;
    @Autowired private ZustimmungNachweisRepository nachweise;
    @Autowired private JwtService jwt;

    @Test
    void bestandsladen_bleibtUnberuehrt() throws Exception {
        Shop s = shops.save(Shop.create("alt-" + UUID.randomUUID() + "@test.invalid", "hash", "Altladen", 3));
        String token = "Bearer " + jwt.generateToken(s.getId(), s.getEmail());

        mockMvc.perform(get("/api/shop/me").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.agb.pflicht").value(false))
                .andExpect(jsonPath("$.agb.zustimmungNoetig").value(false));

        mockMvc.perform(post("/api/shop/agb").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":\"2027-01\",\"avvVersion\":\"2027-01-avv\",\"inhaber\":\"Erika Muster\","
                                + "\"strasse\":\"Ringstraße 5\",\"plz\":\"70173\",\"ort\":\"Stuttgart\"}"))
                .andExpect(status().isConflict());

        Shop g = shops.findById(s.getId()).orElseThrow();
        assertThat(g.getAgbVersion()).isNull();
        assertThat(g.getAvvVersion()).isNull();
        assertThat(g.getInhaber()).isNull();
        assertThat(g.getAdresse()).isNull();
        assertThat(nachweise.findByShopIdOrderByZeitpunktAsc(s.getId())).isEmpty();
    }

    @Test
    void agbSeite_zeigtDieFassungAlsInKraft() throws Exception {
        mockMvc.perform(get("/api/public/agb"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inKraft").value(true))
                .andExpect(jsonPath("$.version").value("2027-01"))
                .andExpect(jsonPath("$.avvVersion").value("2027-01-avv"));
    }
}
