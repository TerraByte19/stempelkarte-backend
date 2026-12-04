package com.example.stemplekarte.security;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.service.ApiKeyService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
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
 * Gesperrter Laden (Zahlung offen bzw. Testphase samt Schonfrist vorbei):
 * Stempeln und Buchen per API gingen frueher einfach weiter, weil der
 * ApiKeyFilter die Sperre nicht kannte. Jetzt 402 mit JSON fuer alles
 * Schreibende, Lesen bleibt offen - wie in der App.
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

    /** Laden mit API-Schluessel, danach gesperrt (Schluessel anlegen geht gesperrt nicht). */
    private String gesperrterLaden(boolean wegenZahlung) {
        Shop s = shops.save(Shop.create("api-" + UUID.randomUUID() + "@test.invalid", "hash", "API-Test", 3));
        s.setApiFreigeschaltet(true);
        shops.save(s);
        String key = apiKeys.anlegen(s.getId(), "Kasse").key();
        if (wegenZahlung) {
            s.setZahlungGesperrtAb(Instant.now().minus(Duration.ofHours(1)));
        } else {
            s.setTestBis(Instant.now().minus(Duration.ofDays(Shop.SCHONFRIST_TAGE + 1)));
        }
        shops.save(s);
        return key;
    }

    @Test
    void gesperrt_stempelnUndBuchen_402MitJson() throws Exception {
        for (boolean wegenZahlung : new boolean[]{true, false}) {
            String key = gesperrterLaden(wegenZahlung);
            mockMvc.perform(post("/api/v1/stamps").header(ApiKeyFilter.HEADER, key)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"customerId\":\"CUST-1\",\"cardId\":\"CARD-1\"}"))
                    .andExpect(status().isPaymentRequired())
                    .andExpect(jsonPath("$.error").value("Konto gesperrt – Zahlung offen"))
                    .andExpect(jsonPath("$.code").value("KONTO_GESPERRT"));
            mockMvc.perform(post("/api/v1/points").header(ApiKeyFilter.HEADER, key)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"customerId\":\"CUST-1\",\"cardId\":\"CARD-1\",\"amountCents\":500}"))
                    .andExpect(status().isPaymentRequired())
                    .andExpect(jsonPath("$.code").value("KONTO_GESPERRT"));
        }
    }

    /**
     * Die Sperre hing anfangs an der rohen URI (SecurityConfig.istExterneApi).
     * /api/%761/stamps ist dort nicht /api/v1, landet aber nach dem Dekodieren
     * trotzdem im Controller. Jetzt gilt die Sperre fuer jede schreibende
     * Anfrage mit Schluessel - egal, wie der Pfad geschrieben ist.
     */
    @Test
    void gesperrt_pfadvarianten_stempelnNie() throws Exception {
        String key = gesperrterLaden(true);
        String body = "{\"customerId\":\"CUST-1\",\"cardId\":\"CARD-1\"}";
        mockMvc.perform(post(new URI("/api/%761/stamps")).header(ApiKeyFilter.HEADER, key)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.code").value("KONTO_GESPERRT"));
        for (String pfad : new String[]{"/api//v1/stamps", "/api/./v1/stamps", "/api/v1/./stamps",
                "/api/v1/stamps;jsessionid=x", "/api/v1;x=y/stamps", "/api/v1/%73tamps", "/api/v1/stamps/"}) {
            mockMvc.perform(post(new URI(pfad)).header(ApiKeyFilter.HEADER, key)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(r -> {
                        int st = r.getResponse().getStatus();
                        org.junit.jupiter.api.Assertions.assertTrue(st == 402 || st == 400,
                                pfad + " -> " + st + " (erwartet 402 oder 400 von der Firewall)");
                    });
        }
    }

    @Test
    void gesperrt_lesenGehtWeiter() throws Exception {
        String key = gesperrterLaden(true);
        mockMvc.perform(get("/api/v1/cards").header(ApiKeyFilter.HEADER, key))
                .andExpect(status().isOk());
    }

    /** Die Sperre darf nicht verraten, ob es einen Laden gibt: falscher Schluessel bleibt 401. */
    @Test
    void gesperrt_falscherSchluessel_bleibt401() throws Exception {
        gesperrterLaden(true);
        mockMvc.perform(post("/api/v1/stamps").header(ApiKeyFilter.HEADER, "sk_gibtsnicht"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("Kein gültiger API-Schlüssel"));
    }

    /** In der Schonfrist laeuft noch alles - die Anfrage kommt am Filter vorbei. */
    @Test
    void schonfrist_sperrtNochNicht() throws Exception {
        Shop s = shops.save(Shop.create("api-" + UUID.randomUUID() + "@test.invalid", "hash", "API-Test", 3));
        s.setApiFreigeschaltet(true);
        shops.save(s);
        String key = apiKeys.anlegen(s.getId(), "Kasse").key();
        s.setTestBis(Instant.now().minus(Duration.ofDays(1)));
        shops.save(s);
        mockMvc.perform(post("/api/v1/stamps").header(ApiKeyFilter.HEADER, key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"customerId\":\"CUST-1\",\"cardId\":\"CARD-1\"}"))
                .andExpect(r -> org.junit.jupiter.api.Assertions.assertNotEquals(402, r.getResponse().getStatus()))
                .andExpect(r -> org.junit.jupiter.api.Assertions.assertNotEquals(401, r.getResponse().getStatus()));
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
