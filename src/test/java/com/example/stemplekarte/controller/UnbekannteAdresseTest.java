package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Adresse, die der Server nicht kennt: 404 ohne "error", nicht 500. Das
 * Frontend sagt daran "der Server wird gerade aktualisiert" (nfcLink.js,
 * adminArchiv.js, Kunden.jsx). Ein 404 MIT "error" kommt weiter von einem
 * Endpunkt selbst. Durch die echte Filterkette.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:unbekannteadresse;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class UnbekannteAdresseTest {

    @Autowired private MockMvc mvc;
    @Autowired private ShopRepository shops;
    @Autowired private JwtService jwt;

    private String login() {
        Shop s = shops.save(Shop.create("adresse-" + UUID.randomUUID() + "@test.invalid", "hash", "Laden", 3));
        return "Bearer " + jwt.generateToken(s.getId(), s.getEmail());
    }

    @Test
    void unbekannteAdresse_404_ohneError_ohneFehlerImLog(CapturedOutput log) throws Exception {
        String login = login();
        mvc.perform(post("/api/shop/cards/CARD-1/gibt-es-nicht").header("Authorization", login))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ADRESSE_UNBEKANNT"))
                .andExpect(jsonPath("$.error").doesNotExist())
                .andExpect(jsonPath("$.message").doesNotExist());
        mvc.perform(get("/api/public/gibt-es-nicht").accept("text/html"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ADRESSE_UNBEKANNT"));
        assertThat(log).doesNotContain("Unerwarteter Fehler");
    }

    @Test
    void unbekannteKarte_bleibt404MitMeldung() throws Exception {
        mvc.perform(post("/api/shop/cards/CARD-GIBTSNICHT/nfc/neu").header("Authorization", login()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").isNotEmpty());
    }

    @Test
    void ohneLogin_bleibt403() throws Exception {
        mvc.perform(get("/api/shop/gibt-es-nicht")).andExpect(status().isForbidden());
        mvc.perform(get("/gibt-es-nicht")).andExpect(status().isForbidden()).andExpect(content().string(""));
    }
}
