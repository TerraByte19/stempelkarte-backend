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
import java.time.LocalDate;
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
 * Laden muss die Zahlung neu einrichten und bekommt dafuer die Frist wie
 * nach jedem Abo-Ende. Vorher war er danach ganz ohne Frist frei, denn die
 * Stripe-Meldung zur Kuendigung kam waehrend der Loeschsperre und setzte
 * nichts. Eine Sperre von vor dem Antrag (AUSFALL) kommt mit ihrem Datum
 * zurueck, statt zu verschwinden. Ein Laden ohne beantragte Loeschung
 * behaelt seine Sperre - frueher hob der Knopf jede Sperre auf.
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
    @Autowired private ZahlungBuchung buchung;
    @Autowired private AboService abo;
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

    private Shop mitAbo(String status) {
        Shop s = laden();
        s.setStripeCustomerId("cus_" + s.getId());
        s.setStripeAbo("sub_" + s.getId(), status, "MONAT", Instant.now().plus(Duration.ofDays(30)), false);
        return shops.save(s);
    }

    private Shop frisch(Shop s) { return shops.findById(s.getId()).orElseThrow(); }

    private void zuruecknehmen(Shop s) throws Exception {
        mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/loeschung-zuruecknehmen")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk());
    }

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
    void abo_bleibtGekuendigt_undDerLadenBekommtEineFrist() throws Exception {
        Shop s = mitAbo("active");
        konto.beantragen(s.getId(), Instant.now());
        stripe.aufrufe.clear();

        Instant vorher = Instant.now();
        zuruecknehmen(s);
        Instant nachher = Instant.now();

        Shop f = frisch(s);
        assertThat(f.getStripeStatus()).isEqualTo("canceled");
        assertThat(f.hatLaufendesAbo()).isFalse();
        // Kein Stripe-Aufruf: weder ein neues Abo noch eine Kuendigung zuruecknehmen.
        assertThat(stripe.aufrufe).isEmpty();
        // Der Laden kann die Zahlung wieder selbst einrichten - und muss es:
        // ohne bezahlten Zeitraum dieselbe Frist wie nach jedem Abo-Ende.
        assertThat(zahlung.moeglich(f)).isTrue();
        assertThat(f.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);
        assertThat(f.getZahlungGesperrtAb()).isBetween(
                vorher.plus(Duration.ofDays(ZahlungBuchung.FRIST_TAGE)).truncatedTo(ChronoUnit.MILLIS),
                nachher.plus(Duration.ofDays(ZahlungBuchung.FRIST_TAGE)));
        // Die Frist ist auf Millisekunden gekuerzt, bevor sie in die Datenbank
        // geht. Vorher kam Instant.now() mit 100 ns an, H2/Postgres rundeten
        // auf Mikrosekunden AUF - und die Frist lag ab und zu nach "nachher".
        assertThat(f.getZahlungGesperrtAb().getNano() % 1_000_000).isZero();
    }

    @Test
    void stripeMeldetAboEnde_waehrendDerLoeschung_FristKommtBeimZuruecknehmen() throws Exception {
        Shop s = mitAbo("active");
        LocalDate bezahltBis = LocalDate.now(AboService.BERLIN).plusDays(10);
        s.setPaidUntil(bezahltBis);
        shops.save(s);
        konto.beantragen(s.getId(), Instant.now());

        // Stripe meldet die Kuendigung, waehrend die Loeschsperre steht: die
        // Loeschsperre bleibt, die Frist nach Abo-Ende landet darunter und
        // gilt, sobald der Admin zuruecknimmt.
        String aboId = s.getStripeSubscriptionId();
        stripe.antworten.put("/v1/subscriptions/" + aboId, stripe.node("{"
                + "\"id\":\"" + aboId + "\",\"customer\":\"" + s.getStripeCustomerId() + "\",\"status\":\"canceled\","
                + "\"metadata\":{\"shopId\":\"" + s.getId() + "\",\"zahlweise\":\"MONAT\"},"
                + "\"current_period_end\":" + Instant.now().getEpochSecond() + ","
                + "\"cancel_at_period_end\":false,\"items\":{\"data\":[]}}"));
        buchung.aboStand("evt_" + UUID.randomUUID(), "customer.subscription.deleted",
                new ZahlungBuchung.Hinweis(s.getId(), aboId, s.getStripeCustomerId()), Instant.now());
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_LOESCHUNG);

        zuruecknehmen(s);

        Shop f = frisch(s);
        assertThat(f.getLoeschungBeantragtAm()).isNull();
        // Bis zum Ende des bezahlten Zeitraums, wie ZahlungBuchung beim Abo-Ende.
        assertThat(f.getZahlungGesperrtAb())
                .isEqualTo(bezahltBis.plusDays(1).atStartOfDay(AboService.BERLIN).toInstant());
        assertThat(f.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);
    }

    @Test
    void ausfallWaehrendDerLoeschung_giltNachDemZuruecknehmen() throws Exception {
        Shop s = mitAbo("active");
        konto.beantragen(s.getId(), Instant.now());

        // Der Laden holt eine Lastschrift zurueck, waehrend die Loeschung laeuft.
        Instant jetzt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        buchung.zurueckgeholt("evt_" + UUID.randomUUID(), "charge.dispute.created", s.getStripeCustomerId(), jetzt);
        Shop mitten = frisch(s);
        assertThat(mitten.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_LOESCHUNG);
        assertThat(mitten.sperreWegenAusfall()).isTrue();

        zuruecknehmen(s);

        Shop f = frisch(s);
        assertThat(f.getZahlungGesperrtAb()).isEqualTo(jetzt.plus(Duration.ofDays(ZahlungBuchung.FRIST_TAGE)));
        assertThat(f.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
    }

    @Test
    void ueberweisungWaehrendDerLoeschung_keineAlteSperreUndKeineEndeFrist() throws Exception {
        Shop s = mitAbo("past_due");
        s.setZahlungGesperrtAb(Instant.now().plus(Duration.ofDays(3)), Shop.SPERRE_AUSFALL);
        shops.save(s);
        konto.beantragen(s.getId(), Instant.now());

        // Der Laden ueberweist, der Admin bucht es (AboService).
        abo.verlaengern(s.getId(), 1, "UEB-" + UUID.randomUUID(), new java.math.BigDecimal("49.00"),
                com.example.stemplekarte.model.ShopPayment.QUELLE_ADMIN);
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_LOESCHUNG);

        zuruecknehmen(s);

        Shop f = frisch(s);
        assertThat(f.getZahlungGesperrtAb()).isNull();
        assertThat(f.getZahlungSperrGrund()).isNull();
    }

    @Test
    void testphaseWaehrendDerLoeschung_bleibtNachDemZuruecknehmen() throws Exception {
        Shop s = mitAbo("active");
        s.setZahlungGesperrtAb(Instant.now().plus(Duration.ofDays(3)), Shop.SPERRE_ENDE);
        shops.save(s);
        konto.beantragen(s.getId(), Instant.now());

        mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/test")
                        .with(user("admin").roles("ADMIN"))
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"tage\":14}"))
                .andExpect(status().isOk());
        Instant testBis = frisch(s).getTestBis();
        assertThat(testBis).isNotNull();
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_LOESCHUNG);

        zuruecknehmen(s);

        Shop f = frisch(s);
        assertThat(f.getZahlungGesperrtAb()).isNull();
        assertThat(f.getZahlungSperrGrund()).isNull();
        assertThat(f.getTestBis()).isEqualTo(testBis);
    }

    @Test
    void aboLaengstBeendet_ueberweisung_dannAntrag_keineNeueEndeFrist() throws Exception {
        // Stripe-Abo vor Monaten beendet, seitdem zahlt der Laden per
        // Ueberweisung (die ENDE-Frist hat AboService aufgehoben).
        Shop s = mitAbo("canceled");
        s.setPaidUntil(LocalDate.now(AboService.BERLIN).plusDays(5));
        shops.save(s);
        konto.beantragen(s.getId(), Instant.now());
        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("DELETE"));

        zuruecknehmen(s);

        Shop f = frisch(s);
        assertThat(f.getZahlungGesperrtAb()).isNull();
        assertThat(f.getZahlungSperrGrund()).isNull();
    }

    @Test
    void ausfall_vorDemAntrag_kommtMitDemselbenDatumZurueck() throws Exception {
        Shop s = mitAbo("past_due");
        Instant frist = Instant.now().plus(Duration.ofDays(3)).truncatedTo(ChronoUnit.MILLIS);
        s.setZahlungGesperrtAb(frist, Shop.SPERRE_AUSFALL);
        shops.save(s);
        konto.beantragen(s.getId(), Instant.now());
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_LOESCHUNG);

        zuruecknehmen(s);

        Shop f = frisch(s);
        assertThat(f.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(f.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
        assertThat(f.sperreWegenAusfall()).isTrue();
    }

    @Test
    void gratisMonat_bleibtWieErWar() throws Exception {
        Shop s = laden();
        Instant testBis = Instant.now().plus(Duration.ofDays(20)).truncatedTo(ChronoUnit.MILLIS);
        s.setTestBis(testBis);
        shops.save(s);
        konto.beantragen(s.getId(), Instant.now());

        zuruecknehmen(s);

        Shop f = frisch(s);
        assertThat(f.getZahlungGesperrtAb()).isNull();
        assertThat(f.getZahlungSperrGrund()).isNull();
        assertThat(f.getTestBis()).isEqualTo(testBis);
    }

    @Test
    void vonHandBezahlt_ohneStripe_bekommtKeineFrist() throws Exception {
        // Laeden, die per Ueberweisung zahlen (AboService), haben kein
        // Stripe-Abo und keine Frist. Das bleibt nach dem Zuruecknehmen so.
        Shop s = laden();
        s.setPaidUntil(LocalDate.now(AboService.BERLIN).plusDays(5));
        shops.save(s);
        konto.beantragen(s.getId(), Instant.now());

        zuruecknehmen(s);

        Shop f = frisch(s);
        assertThat(f.getZahlungGesperrtAb()).isNull();
        assertThat(f.getZahlungSperrGrund()).isNull();
    }

    @Test
    void ohneLoeschung_andereSperreBleibt() throws Exception {
        Shop s = laden();
        Instant ab = Instant.now().minus(Duration.ofDays(2)).truncatedTo(ChronoUnit.MILLIS);
        s.setZahlungGesperrtAb(ab, Shop.SPERRE_AUSFALL);
        shops.save(s);

        zuruecknehmen(s);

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
