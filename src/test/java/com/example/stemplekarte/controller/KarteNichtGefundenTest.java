package com.example.stemplekarte.controller;

import com.example.stemplekarte.i18n.Texts;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Unbekannte Karte auf der Kundenadresse (karte.stampit-app.de/CARD-...,
 * /karte-neu/..., /karte/...): 404 mit der gestalteten Hinweisseite der
 * NFC-Karten statt nacktem Text - in der Sprache aus ?lang=, Arabisch
 * von rechts nach links. Durch die ECHTE Filterkette, damit auch die
 * Freigaben in SecurityConfig mitgeprueft sind.
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:kartenichtgefunden;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class KarteNichtGefundenTest {

    @Autowired private MockMvc mockMvc;

    private MockHttpServletResponse abrufen(String pfad) throws Exception {
        return mockMvc.perform(get(pfad)).andReturn().getResponse();
    }

    @Test
    void kurzeAdresse_404_gestaltetUndDeutsch() throws Exception {
        var r = abrufen("/CARD-TEST123");
        assertThat(r.getStatus()).isEqualTo(404);
        assertThat(r.getContentType()).startsWith("text/html");
        // Body als UTF-8 (Arabisch, Tuerkisch); die Seite sagt es selbst per meta charset.
        String html = r.getContentAsString(StandardCharsets.UTF_8);
        assertThat(html)
                .contains("<html lang=\"de\" dir=\"ltr\">")
                .contains("<title>Karte nicht gefunden</title>")
                .contains("<h1>Karte nicht gefunden</h1>")
                .contains(Texts.t("de", "card.not_found_text"))
                // Gestaltung der NFC-Seite
                .contains("class=\"zeichen\"")
                .contains("<meta name=\"viewport\"");
    }

    @Test
    void langeAdresse_wieDieKurze() throws Exception {
        var lang = abrufen("/karte-neu/xyz");
        assertThat(lang.getStatus()).isEqualTo(404);
        assertThat(lang.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(abrufen("/CARD-TEST123").getContentAsString(StandardCharsets.UTF_8));
    }

    @Test
    void sprachen_ausDemParameter() throws Exception {
        assertThat(abrufen("/CARD-TEST123?lang=en").getContentAsString(StandardCharsets.UTF_8))
                .contains("lang=\"en\" dir=\"ltr\"").contains("<h1>Card not found</h1>");
        assertThat(abrufen("/karte-neu/xyz?lang=tr").getContentAsString(StandardCharsets.UTF_8))
                .contains("lang=\"tr\" dir=\"ltr\"").contains("<h1>Kart bulunamadı</h1>");
        assertThat(abrufen("/CARD-TEST123?lang=ar").getContentAsString(StandardCharsets.UTF_8))
                .contains("lang=\"ar\" dir=\"rtl\"").contains("<h1>البطاقة غير موجودة</h1>");
        // Unbekannte Sprache: Deutsch.
        assertThat(abrufen("/CARD-TEST123?lang=xx").getContentAsString(StandardCharsets.UTF_8))
                .contains("lang=\"de\" dir=\"ltr\"").contains("<h1>Karte nicht gefunden</h1>");
    }

    @Test
    void kartenseite_unbekannterKundeOderKarte_ebenso() throws Exception {
        var r = abrufen("/karte/KUNDE-GIBTSNICHT/CARD-GIBTSNICHT?lang=ar");
        assertThat(r.getStatus()).isEqualTo(404);
        String html = r.getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("dir=\"rtl\"").contains("<h1>البطاقة غير موجودة</h1>")
                // Die interne Meldung samt IDs stand frueher roh auf der Seite.
                .doesNotContain("KUNDE-GIBTSNICHT").doesNotContain("nicht gefunden:");
    }

    @Test
    void jedeSpracheHatDenText() {
        for (String l : Texts.SPRACHEN) {
            assertThat(Texts.alle(l)).containsKey("card.not_found_text").containsKey("card.server_error_text");
        }
    }

    @Test
    void unerwarteterFehler_500_nichtAlsNichtGefunden() {
        ResponseEntity<String> r = LandingController.karteNichtGefunden("en",
                new RuntimeException("kaputt"));
        assertThat(r.getStatusCode().value()).isEqualTo(500);
        assertThat(r.getBody()).doesNotContain("kaputt").contains("lang=\"en\"")
                // kein "Karte gibt es nicht": sonst meldet sich der Kunde neu an
                .doesNotContain("no longer exists").contains("Your card is safe");
    }
}
