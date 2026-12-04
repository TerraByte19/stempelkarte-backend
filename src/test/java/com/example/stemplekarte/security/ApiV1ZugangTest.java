package com.example.stemplekarte.security;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.service.ApiKeyService;
import com.example.stemplekarte.service.TarifPruefung;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;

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

    /** Dieselbe Antwort wie TestVorbei in der App: code TEST_VORBEI, Text passend zum Grund. */
    @Test
    void gesperrt_stempelnUndBuchen_402MitJson() throws Exception {
        for (boolean wegenZahlung : new boolean[]{true, false}) {
            String key = gesperrterLaden(wegenZahlung);
            String text = wegenZahlung ? TarifPruefung.ZAHLUNG_OFFEN_TEXT : TarifPruefung.TEST_VORBEI_TEXT;
            mockMvc.perform(post("/api/v1/stamps").header(ApiKeyFilter.HEADER, key)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"customerId\":\"CUST-1\",\"cardId\":\"CARD-1\"}"))
                    .andExpect(status().isPaymentRequired())
                    .andExpect(jsonPath("$.error").value(text))
                    .andExpect(jsonPath("$.code").value("TEST_VORBEI"));
            mockMvc.perform(post("/api/v1/points").header(ApiKeyFilter.HEADER, key)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"customerId\":\"CUST-1\",\"cardId\":\"CARD-1\",\"amountCents\":500}"))
                    .andExpect(status().isPaymentRequired())
                    .andExpect(jsonPath("$.error").value(text))
                    .andExpect(jsonPath("$.code").value("TEST_VORBEI"));
        }
    }

    /** Jede schreibende Methode, nicht nur POST - auch auf Pfade ohne Endpunkt. */
    @Test
    void gesperrt_patchPutDelete_402() throws Exception {
        String key = gesperrterLaden(true);
        mockMvc.perform(patch("/api/v1/stamps").header(ApiKeyFilter.HEADER, key))
                .andExpect(status().isPaymentRequired()).andExpect(jsonPath("$.code").value("TEST_VORBEI"));
        mockMvc.perform(put("/api/v1/customers/CUST-1").header(ApiKeyFilter.HEADER, key))
                .andExpect(status().isPaymentRequired()).andExpect(jsonPath("$.code").value("TEST_VORBEI"));
        mockMvc.perform(delete("/api/v1/customers/CUST-1").header(ApiKeyFilter.HEADER, key))
                .andExpect(status().isPaymentRequired()).andExpect(jsonPath("$.code").value("TEST_VORBEI"));
    }

    /** Karte und Kunde zum echten Stempeln, damit "geht wieder" wirklich 2xx heisst. */
    private String[] karteUndKunde(Shop s) {
        Card card = cards.save(Card.create(s, "Kaffeekarte", "10 Stempel", 10, "1 Kaffee"));
        Customer c = customers.save(Customer.create("Kim", "kim-" + UUID.randomUUID() + "@test.invalid"));
        return new String[]{c.getId(), card.getId()};
    }

    private String stempelBody(String[] ids) {
        return "{\"customerId\":\"" + ids[0] + "\",\"cardId\":\"" + ids[1] + "\"}";
    }

    @Test
    void entsperren_erst402_dannWieder2xx() throws Exception {
        Shop s = shops.save(Shop.create("api-" + UUID.randomUUID() + "@test.invalid", "hash", "API-Test", 3));
        s.setApiFreigeschaltet(true);
        shops.save(s);
        String key = apiKeys.anlegen(s.getId(), "Kasse").key();
        String[] ids = karteUndKunde(s);
        s.setZahlungGesperrtAb(Instant.now().minus(Duration.ofHours(1)));
        shops.save(s);
        mockMvc.perform(post("/api/v1/stamps").header(ApiKeyFilter.HEADER, key)
                        .contentType(MediaType.APPLICATION_JSON).content(stempelBody(ids)))
                .andExpect(status().isPaymentRequired());

        s = shops.findById(s.getId()).orElseThrow();
        s.setZahlungGesperrtAb(null);
        shops.save(s);
        mockMvc.perform(post("/api/v1/stamps").header(ApiKeyFilter.HEADER, key)
                        .contentType(MediaType.APPLICATION_JSON).content(stempelBody(ids)))
                .andExpect(status().is2xxSuccessful())
                .andExpect(jsonPath("$.action").value("stamped"));
    }

    /** Laufendes Stripe-Abo: eine alte, abgelaufene Testphase sperrt nichts (Shop.schonfristBis). */
    @Test
    void aktivesAbo_trotzAlterTestphase_nichtGesperrt() throws Exception {
        Shop s = shops.save(Shop.create("api-" + UUID.randomUUID() + "@test.invalid", "hash", "API-Test", 3));
        s.setApiFreigeschaltet(true);
        shops.save(s);
        String key = apiKeys.anlegen(s.getId(), "Kasse").key();
        String[] ids = karteUndKunde(s);
        s.setTestBis(Instant.now().minus(Duration.ofDays(Shop.SCHONFRIST_TAGE + 30)));
        s.setStripeAbo("sub_test", "active", null, Instant.now().plus(Duration.ofDays(20)), false);
        shops.save(s);
        mockMvc.perform(post("/api/v1/stamps").header(ApiKeyFilter.HEADER, key)
                        .contentType(MediaType.APPLICATION_JSON).content(stempelBody(ids)))
                .andExpect(status().is2xxSuccessful())
                .andExpect(jsonPath("$.action").value("stamped"));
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
                .andExpect(jsonPath("$.code").value("TEST_VORBEI"));
        // Ohne Endpunkt dahinter: 402 kann hier nur der Filter liefern (ohne
        // ihn gaebe es 404). Beweist, dass er die Variante selbst abfaengt
        // und nicht erst die zweite Pruefung im ApiV1Controller.
        mockMvc.perform(post(new URI("/api/%761/gibtsnicht")).header(ApiKeyFilter.HEADER, key)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isPaymentRequired());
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
