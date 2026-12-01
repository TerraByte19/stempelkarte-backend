package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Hat ein Laden aus Versehen "Konto loeschen" getippt, nimmt der Admin das
 * bis zum Loeschtag zurueck: Sperre weg, kein Loeschdatum mehr. Nur der
 * Admin - ein Laden darf sich nicht selbst entsperren, und auch der
 * Abo-Schluessel (Rolle ABO) nicht.
 *
 * Das Stripe-Abo bleibt gekuendigt: Zuruecknehmen legt kein neues an, der
 * Laden richtet die Zahlung selbst neu ein. Und ein Laden ohne beantragte
 * Loeschung behaelt seine Sperre (AUSFALL) - vorher hob der Knopf jede
 * Sperre auf, egal welchen Grund sie hatte.
 *
 * Stripe ist die Attrappe aus ZahlungTest. Eigene Datenbank im Speicher.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:loeschzuruecktest;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class LoeschungZuruecknehmenTest {

    @TestConfiguration
    static class Konfig {
        @Bean
        @Primary
        ZahlungTest.Attrappe stripeAttrappe() { return new ZahlungTest.Attrappe(); }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ShopRepository shops;
    @Autowired private KontoLoeschung konto;
    @Autowired private ZahlungService zahlung;
    @Autowired private ZahlungTest.Attrappe stripe;
    @MockitoBean private EmailService mail;

    @BeforeEach
    void vorher() {
        stripe.aufrufe.clear();
        stripe.live = true;
    }

    private Shop laden() {
        return shops.save(Shop.create("zurueck-" + UUID.randomUUID() + "@test.invalid", "hash", "Laden", 3));
    }

    private Shop beantragt() {
        Shop s = laden();
        konto.beantragen(s.getId(), Instant.now());
        return s;
    }

    private Shop frisch(Shop s) { return shops.findById(s.getId()).orElseThrow(); }

    @Test
    void admin_nimmtZurueck() throws Exception {
        Shop s = beantragt();
        mockMvc.perform(get("/api/admin/shops").with(user("admin").roles("ADMIN")))
                .andExpect(jsonPath("$[?(@.id == '" + s.getId() + "')].loeschungAm").isNotEmpty());

        mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/loeschung-zuruecknehmen")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));

        Shop f = frisch(s);
        assertThat(f.getLoeschungBeantragtAm()).isNull();
        assertThat(f.getZahlungGesperrtAb()).isNull();
        assertThat(f.getZahlungSperrGrund()).isNull();
        assertThat(TarifPruefung.sperrGrund(f)).isNotEqualTo(TarifPruefung.GRUND_LOESCHUNG);

        // Die Ladenliste nennt danach kein Loeschdatum mehr.
        mockMvc.perform(get("/api/admin/shops").with(user("admin").roles("ADMIN")))
                .andExpect(jsonPath("$[?(@.id == '" + s.getId() + "')].loeschungAm").value(contains(nullValue())));
    }

    @Test
    void abo_bleibtGekuendigt() throws Exception {
        Shop s = laden();
        s.setStripeCustomerId("cus_zurueck");
        s.setStripeAbo("sub_" + s.getId(), "active", "MONAT", Instant.now().plus(Duration.ofDays(30)), false);
        shops.save(s);
        konto.beantragen(s.getId(), Instant.now());
        stripe.aufrufe.clear();

        mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/loeschung-zuruecknehmen")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk());

        Shop f = frisch(s);
        assertThat(f.getStripeStatus()).isEqualTo("canceled");
        assertThat(f.hatLaufendesAbo()).isFalse();
        // Kein Stripe-Aufruf: weder ein neues Abo noch eine Kuendigung zuruecknehmen.
        assertThat(stripe.aufrufe).isEmpty();
        // Der Laden kann die Zahlung wieder selbst einrichten.
        assertThat(zahlung.moeglich(f)).isTrue();
    }

    @Test
    void ohneLoeschung_andereSperreBleibt() throws Exception {
        Shop s = laden();
        Instant ab = Instant.now().minus(Duration.ofDays(2)).truncatedTo(ChronoUnit.MILLIS);
        s.setZahlungGesperrtAb(ab, Shop.SPERRE_AUSFALL);
        shops.save(s);

        mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/loeschung-zuruecknehmen")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk());

        Shop f = frisch(s);
        assertThat(f.getZahlungGesperrtAb()).isEqualTo(ab);
        assertThat(f.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
        assertThat(f.getLoeschungBeantragtAm()).isNull();
    }

    @Test
    void laden_darfNicht() throws Exception {
        Shop s = beantragt();
        mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/loeschung-zuruecknehmen")
                        .with(user("laden").roles("SHOP")))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/loeschung-zuruecknehmen")
                        .with(user("abo").roles("ABO")))
                .andExpect(status().isForbidden());
        assertThat(frisch(s).getLoeschungBeantragtAm()).isNotNull();
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_LOESCHUNG);
    }

    @Test
    void unbekannt_404() throws Exception {
        mockMvc.perform(post("/api/admin/shops/gibt-es-nicht/loeschung-zuruecknehmen")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isNotFound());
    }
}
