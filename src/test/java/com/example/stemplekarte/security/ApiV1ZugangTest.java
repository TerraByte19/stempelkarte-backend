package com.example.stemplekarte.security;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.service.ApiKeyService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Externe API durch die ECHTE Filterkette: ohne oder mit falschem
 * X-Api-Key 401 mit JSON statt 403. Die uebrigen Bereiche bleiben bei 403 -
 * darauf meldet das Frontend ab (src/api.js).
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:apiv1zugang;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class ApiV1ZugangTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ShopRepository shops;
    @Autowired private ApiKeyService apiKeys;

    @Test
    void ohneSchluessel_401MitJson() throws Exception {
        mockMvc.perform(get("/api/v1/cards"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().exists("WWW-Authenticate"))
                .andExpect(jsonPath("$.error").value("Kein gültiger API-Schlüssel"));
    }

    @Test
    void falscherSchluessel_401MitJson() throws Exception {
        mockMvc.perform(get("/api/v1/cards").header(ApiKeyFilter.HEADER, "sk_gibtsnicht"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("Kein gültiger API-Schlüssel"));
        mockMvc.perform(post("/api/v1/stamps").header(ApiKeyFilter.HEADER, "sk_gibtsnicht"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void schluesselEinesNichtFreigeschaltetenLadens_401() throws Exception {
        Shop s = shops.save(Shop.create("api-" + UUID.randomUUID() + "@test.invalid", "hash", "API-Test", 3));
        s.setApiFreigeschaltet(true);
        shops.save(s);
        String key = apiKeys.anlegen(s.getId(), "Kasse").key();
        s.setApiFreigeschaltet(false);
        shops.save(s);
        mockMvc.perform(get("/api/v1/cards").header(ApiKeyFilter.HEADER, key))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void richtigerSchluessel_kommtDurch() throws Exception {
        Shop s = shops.save(Shop.create("api-" + UUID.randomUUID() + "@test.invalid", "hash", "API-Test", 3));
        s.setApiFreigeschaltet(true);
        shops.save(s);
        String key = apiKeys.anlegen(s.getId(), "Kasse").key();
        mockMvc.perform(get("/api/v1/cards").header(ApiKeyFilter.HEADER, key))
                .andExpect(status().isOk());
    }

    @Test
    void angemeldetOhneRolleApi_bleibt403() throws Exception {
        mockMvc.perform(get("/api/v1/cards").with(user("laden").roles("SHOP")))
                .andExpect(status().isForbidden());
    }

    @Test
    void andereBereiche_ohneAnmeldung_bleiben403() throws Exception {
        mockMvc.perform(get("/api/admin/shops")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/shop/me")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/filiale/me")).andExpect(status().isForbidden());
        mockMvc.perform(get("/irgendwas")).andExpect(status().isForbidden());
        // Nur /api/v1 selbst und darunter - nicht alles, was so anfaengt.
        mockMvc.perform(get("/api/v1x/cards")).andExpect(status().isForbidden());
    }
}
