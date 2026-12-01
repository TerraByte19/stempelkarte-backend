package com.example.stemplekarte.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Die Laden-App laedt ihre Seiten aus dem Paket: iOS meldet sich mit
 * capacitor://localhost, Android mit https://localhost. Ohne diese zwei
 * Adressen in der CORS-Liste scheitert in der App jeder Aufruf schon an
 * der Vorabfrage des Browsers. Fremde Adressen bleiben draussen.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:appcorstest;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class AppCorsTest {

    @Autowired private MockMvc mockMvc;

    @ParameterizedTest
    @ValueSource(strings = {"capacitor://localhost", "https://localhost"})
    void appAdresse_darfAnfragen(String ursprung) throws Exception {
        mockMvc.perform(options("/api/auth/login")
                        .header("Origin", ursprung)
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", ursprung));
    }

    @Test
    void fremdeAdresse_bleibtDraussen() throws Exception {
        mockMvc.perform(options("/api/auth/login")
                        .header("Origin", "https://boese.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
    }
}
