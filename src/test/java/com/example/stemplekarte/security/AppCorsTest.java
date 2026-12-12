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
 *
 * Live-Pruefung 12.12.: jedes https://*.vercel.app durfte mit Credentials
 * anfragen - ein eigenes Vercel-Projekt hat jeder. Jetzt nur noch unsere
 * Produktions-Adresse dort und Muster aus CORS_VORSCHAU.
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

    @ParameterizedTest
    @ValueSource(strings = {"https://www.stampit-app.de", "https://stampit-app.de",
            "https://stempelkarte-frontend.vercel.app"})
    void eigeneAdressen_duerfenAnfragen(String ursprung) throws Exception {
        mockMvc.perform(options("/api/auth/login")
                        .header("Origin", ursprung)
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", ursprung));
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://irgendwer.vercel.app", "https://stempelkarte-frontend-boese.vercel.app",
            "https://www.stampit-app.de.evil.test"})
    void fremdeVercelProjekte_bleibenDraussen(String ursprung) throws Exception {
        mockMvc.perform(options("/api/auth/login")
                        .header("Origin", ursprung)
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
    }

    @Test
    void vorschauMuster_ausDerUmgebung() {
        org.assertj.core.api.Assertions.assertThat(SecurityConfig.erlaubteMuster(
                        " https://stempelkarte-frontend-*-team.vercel.app , ,"))
                .containsExactly("https://*.stampit-app.de", "https://stampit-app.de",
                        "https://stempelkarte-frontend-*-team.vercel.app");
        org.assertj.core.api.Assertions.assertThat(SecurityConfig.erlaubteMuster(""))
                .containsExactly("https://*.stampit-app.de", "https://stampit-app.de");
    }

    @Test
    void fremdeAdresse_bleibtDraussen() throws Exception {
        mockMvc.perform(options("/api/auth/login")
                        .header("Origin", "https://boese.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
    }
}
