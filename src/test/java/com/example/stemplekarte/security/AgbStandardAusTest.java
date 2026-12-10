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

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Ohne AGB_PFLICHT (Standard): kein Dialog, nichts in Kraft, Zustimmen geht nicht.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:agbstandardaus;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class AgbStandardAusTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ShopRepository shops;
    @Autowired private JwtService jwt;

    @Test
    void standard_istAus() throws Exception {
        Shop s = shops.save(Shop.create("agb-" + UUID.randomUUID() + "@test.invalid", "hash", "AGB-Aus", 3));
        String token = "Bearer " + jwt.generateToken(s.getId(), s.getEmail());

        mockMvc.perform(get("/api/shop/me").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.agb.pflicht").value(false))
                .andExpect(jsonPath("$.agb.zustimmungNoetig").value(false));

        mockMvc.perform(get("/api/public/agb"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inKraft").value(false));

        mockMvc.perform(post("/api/shop/agb").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":\"\"}"))
                .andExpect(status().isConflict());
    }

    /** Admin-Panel: pflicht=false sagt dem Frontend, dass "noch nicht zugestimmt" kein Fehler ist. */
    @Test
    void adminListe_meldetDassDiePflichtAusIst() throws Exception {
        Shop s = shops.save(Shop.create("agb-" + UUID.randomUUID() + "@test.invalid", "hash", "AGB-Aus", 3));
        String agb = "$[?(@.id=='" + s.getId() + "')].agb.";
        mockMvc.perform(get("/api/admin/shops").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath(agb + "pflicht", contains(false)))
                .andExpect(jsonPath(agb + "zustimmungNoetig", contains(false)))
                .andExpect(jsonPath(agb + "akzeptierteVersion", contains(nullValue())));
    }
}
