package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.BetreiberHinweis;
import com.example.stemplekarte.repository.BetreiberHinweisRepository;
import com.example.stemplekarte.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Zahlungs-Hinweise im Admin-Panel: Liste, gelesen, alle gelesen - und nur
 * mit Admin-Login, durch die ECHTE Filterkette.
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:hinweisetest;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class AdminHinweiseControllerTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private BetreiberHinweisRepository liste;
    @Autowired private JwtService jwt;

    @BeforeEach
    void leeren() {
        liste.deleteAll();
    }

    private BetreiberHinweis hinweis(String shopName, Instant am) {
        BetreiberHinweis h = BetreiberHinweis.create("FEHLGESCHLAGEN", "SHOP-" + shopName, shopName,
                "Abbuchung fehlgeschlagen: " + shopName, "Text zu " + shopName);
        org.springframework.test.util.ReflectionTestUtils.setField(h, "erstelltAm", am);
        return liste.save(h);
    }

    private static MockHttpServletRequestBuilder admin(MockHttpServletRequestBuilder r) {
        return r.with(user("admin").roles("ADMIN"));
    }

    @Test
    void liste_neuesteZuerst_mitAnzahlUngelesen() throws Exception {
        hinweis("Alt", Instant.parse("2026-12-01T10:00:00Z"));
        BetreiberHinweis neu = hinweis("Neu", Instant.parse("2026-12-02T10:00:00Z"));

        mockMvc.perform(admin(get("/api/admin/hinweise")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ungelesen").value(2))
                .andExpect(jsonPath("$.hinweise.length()").value(2))
                .andExpect(jsonPath("$.hinweise[0].id").value(neu.getId()))
                .andExpect(jsonPath("$.hinweise[0].shopName").value("Neu"))
                .andExpect(jsonPath("$.hinweise[0].shopId").value("SHOP-Neu"))
                .andExpect(jsonPath("$.hinweise[0].art").value("FEHLGESCHLAGEN"))
                .andExpect(jsonPath("$.hinweise[0].betreff").value("Abbuchung fehlgeschlagen: Neu"))
                .andExpect(jsonPath("$.hinweise[0].text").value("Text zu Neu"))
                .andExpect(jsonPath("$.hinweise[0].erstelltAm").value("2026-12-02T10:00:00Z"))
                .andExpect(jsonPath("$.hinweise[0].gelesen").value(false))
                .andExpect(jsonPath("$.hinweise[1].shopName").value("Alt"));
    }

    @Test
    void liste_hoechstens100() throws Exception {
        Instant t = Instant.parse("2026-12-01T00:00:00Z");
        for (int i = 0; i < 101; i++) hinweis("L" + i, t.plusSeconds(i));

        mockMvc.perform(admin(get("/api/admin/hinweise")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ungelesen").value(101))
                .andExpect(jsonPath("$.hinweise.length()").value(100))
                .andExpect(jsonPath("$.hinweise[0].shopName").value("L100"));
    }

    @Test
    void gelesen_markiertEinen() throws Exception {
        BetreiberHinweis a = hinweis("A", Instant.parse("2026-12-01T10:00:00Z"));
        BetreiberHinweis b = hinweis("B", Instant.parse("2026-12-02T10:00:00Z"));

        mockMvc.perform(admin(post("/api/admin/hinweise/" + a.getId() + "/gelesen")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ungelesen").value(1));
        assertThat(liste.findById(a.getId()).orElseThrow().isGelesen()).isTrue();
        assertThat(liste.findById(b.getId()).orElseThrow().isGelesen()).isFalse();

        // Zweimal ist egal.
        mockMvc.perform(admin(post("/api/admin/hinweise/" + a.getId() + "/gelesen")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ungelesen").value(1));
    }

    @Test
    void gelesen_unbekannt_404() throws Exception {
        mockMvc.perform(admin(post("/api/admin/hinweise/BH-gibts-nicht/gelesen")))
                .andExpect(status().isNotFound());
    }

    @Test
    void alleGelesen() throws Exception {
        hinweis("A", Instant.parse("2026-12-01T10:00:00Z"));
        hinweis("B", Instant.parse("2026-12-02T10:00:00Z"));

        mockMvc.perform(admin(post("/api/admin/hinweise/gelesen")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.markiert").value(2))
                .andExpect(jsonPath("$.ungelesen").value(0));
        assertThat(liste.findAll()).allMatch(BetreiberHinweis::isGelesen);
    }

    @Test
    void echterAdminToken_darf() throws Exception {
        mockMvc.perform(get("/api/admin/hinweise").header("Authorization", "Bearer " + jwt.generateAdminToken()))
                .andExpect(status().isOk());
    }

    // ── Zugang ──────────────────────────────────────────────────────────

    @Test
    void ohneLogin_abgewiesen() throws Exception {
        BetreiberHinweis h = hinweis("A", Instant.parse("2026-12-01T10:00:00Z"));
        List<MockHttpServletRequestBuilder> alle = List.of(
                get("/api/admin/hinweise"),
                post("/api/admin/hinweise/" + h.getId() + "/gelesen"),
                post("/api/admin/hinweise/gelesen"));
        for (MockHttpServletRequestBuilder r : alle) {
            int code = mockMvc.perform(r).andReturn().getResponse().getStatus();
            assertThat(code).isIn(401, 403);
        }
        assertThat(liste.findById(h.getId()).orElseThrow().isGelesen()).isFalse();
    }

    @Test
    void andereRollen_403() throws Exception {
        BetreiberHinweis h = hinweis("A", Instant.parse("2026-12-01T10:00:00Z"));
        for (String rolle : new String[]{"SHOP", "FILIALE", "API", "STAFF", "ABO"}) {
            mockMvc.perform(get("/api/admin/hinweise").with(user("x").roles(rolle)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/admin/hinweise/" + h.getId() + "/gelesen").with(user("x").roles(rolle)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/admin/hinweise/gelesen").with(user("x").roles(rolle)))
                    .andExpect(status().isForbidden());
        }
        assertThat(liste.findById(h.getId()).orElseThrow().isGelesen()).isFalse();
    }
}
