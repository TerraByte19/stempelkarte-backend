package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Gutschein;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.GutscheinRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Konto loeschen (Apple 5.1.1(v), Google Play): nur der Inhaber, nur mit
 * Bestaetigung und dem Passwort des Kontos. Wirkt sofort: Sperre LOESCHUNG, Stripe-Abo gekuendigt,
 * Mail an Laden und Betreiber. Mitarbeiter-Geraete, Filial-Unterkonten und
 * der Support-Zugang des Betreibers bekommen 403 - ein Klick im falschen
 * Konto wuerde sonst einen ganzen Laden abschalten.
 *
 * Stripe ist die Attrappe aus ZahlungTest. Eigene Datenbank im Speicher.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:kontoloeschentest;DB_CLOSE_DELAY=-1",
        "stempelkarte.stripe.betreiber-mail=betreiber@test.invalid",
        "stempelkarte.loeschung.geschuetzt=SHOP-KONTOSCHUTZ"
})
@AutoConfigureMockMvc
class KontoLoeschenTest {

    private static final String PASSWORT = "richtig-geheim-1";
    private static final String JA = "{\"bestaetigung\":\"LOESCHEN\",\"passwort\":\"" + PASSWORT + "\"}";

    @TestConfiguration
    static class Konfig {
        @Bean
        @Primary
        ZahlungTest.Attrappe stripeAttrappe() { return new ZahlungTest.Attrappe(); }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ZahlungTest.Attrappe stripe;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private GutscheinRepository gutscheine;
    @Autowired private StaffTokenRepository zugaenge;
    @Autowired private JwtService jwt;
    @Autowired private ZahlungService zahlung;
    @Autowired private PasswordEncoder passwoerter;
    @MockitoBean private EmailService mail;

    @BeforeEach
    void vorher() {
        stripe.aufrufe.clear();
        stripe.live = true;
        stripe.deleteFehler = null;
        clearInvocations(mail);
    }

    private Shop laden() {
        return shops.save(Shop.create("konto-" + UUID.randomUUID() + "@test.invalid",
                passwoerter.encode(PASSWORT), "Café Test", 3));
    }

    private Shop mitAbo() {
        Shop s = laden();
        s.setStripeCustomerId("cus_konto");
        s.setStripeAbo("sub_" + s.getId(), "active", "MONAT", Instant.now().plus(Duration.ofDays(30)), false);
        return shops.save(s);
    }

    private Shop frisch(Shop s) { return shops.findById(s.getId()).orElseThrow(); }

    private String inhaber(Shop s) { return "Bearer " + jwt.generateToken(s.getId(), s.getEmail()); }

    private MockHttpServletRequestBuilder loeschen(String body) {
        return post("/api/shop/konto/loeschen").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void inhaber_sperrtSofortKuendigtUndSchreibtBeiden() throws Exception {
        Shop s = mitAbo();
        mockMvc.perform(loeschen(JA).header("Authorization", inhaber(s)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.loeschungAm").isNotEmpty());

        Shop f = frisch(s);
        assertThat(f.getLoeschungBeantragtAm()).isNotNull();
        assertThat(TarifPruefung.sperrGrund(f)).isEqualTo(TarifPruefung.GRUND_LOESCHUNG);
        assertThat(TarifPruefung.testVorbei(f, Instant.now())).isTrue();
        assertThat(stripe.letzter("DELETE", "/v1/subscriptions/sub_" + s.getId())).isNotNull();
        assertThat(f.getStripeStatus()).isEqualTo("canceled");
        verify(mail).sendLoeschungMail(eq(s.getEmail()), eq("Café Test"), anyString(),
                eq(EmailService.AboBeiLoeschung.GEKUENDIGT));
        verify(mail).sendBetreiberHinweis(eq("betreiber@test.invalid"), anyString(), anyString());
    }

    /** Ein festes Datum waere falsch: solange Guthaben offen ist, loescht die Nacht den Laden nicht. */
    @Test
    void offenesGuthaben_mailUndHinweisOhneFestesDatum() throws Exception {
        Shop s = laden();
        Card karte = cards.save(Card.createBalance(s, "Guthaben", "x"));
        gutscheine.save(Gutschein.ausstellen(karte, 1350, null, LocalDate.now().plusYears(3), "Kasse", null, null,
                UUID.randomUUID().toString(), Instant.now()));
        mockMvc.perform(loeschen(JA.replace("}", ",\"guthabenCents\":1350}")).header("Authorization", inhaber(s)))
                .andExpect(status().isOk());
        verify(mail).sendLoeschungMail(eq(s.getEmail()), eq("Café Test"), anyString(),
                eq(EmailService.AboBeiLoeschung.KEINS), eq(1350L));
        verify(mail, times(0)).sendLoeschungMail(anyString(), anyString(), anyString(), any());
        verify(mail).sendBetreiberHinweis(eq("betreiber@test.invalid"), anyString(),
                org.mockito.ArgumentMatchers.argThat(t -> t.contains("frühestens am") && t.contains("13,50 €")
                        && t.contains("erst, wenn kein Guthaben mehr offen ist") && !t.contains("gelöscht wird am")));
    }

    @Test
    void ohneAbo_keinStripeAufruf() throws Exception {
        Shop s = laden();
        mockMvc.perform(loeschen(JA).header("Authorization", inhaber(s))).andExpect(status().isOk());
        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("DELETE"));
        assertThat(frisch(s).getLoeschungBeantragtAm()).isNotNull();
        verify(mail).sendLoeschungMail(eq(s.getEmail()), anyString(), anyString(),
                eq(EmailService.AboBeiLoeschung.KEINS));
    }

    /**
     * Stripe lehnt die Kuendigung ab: die Mail an den Laden darf nicht
     * "gekündigt" sagen, der Betreiber bekommt den Auftrag, von Hand zu
     * kuendigen, und das Abo gilt weiter als laufend (der Aufraeumer
     * versucht es vor dem endgueltigen Loeschen noch einmal).
     */
    @Test
    void kuendigungScheitert_mailSagtDieWahrheit() throws Exception {
        Shop s = mitAbo();
        stripe.deleteFehler = new StripeFehler(500, "api_error", "kaputt");
        mockMvc.perform(loeschen(JA).header("Authorization", inhaber(s))).andExpect(status().isOk());

        Shop f = frisch(s);
        assertThat(f.getLoeschungBeantragtAm()).isNotNull();
        assertThat(f.hatLaufendesAbo()).isTrue();
        verify(mail).sendLoeschungMail(eq(s.getEmail()), anyString(), anyString(),
                eq(EmailService.AboBeiLoeschung.FEHLGESCHLAGEN));
        verify(mail).sendBetreiberHinweis(eq("betreiber@test.invalid"), anyString(),
                org.mockito.ArgumentMatchers.contains("von Hand kündigen"));
    }

    @Test
    void zweimal_bleibtEsBeimErstenDatumUndEinerMail() throws Exception {
        Shop s = laden();
        String erst = mockMvc.perform(loeschen(JA).header("Authorization", inhaber(s)))
                .andReturn().getResponse().getContentAsString();
        String zweit = mockMvc.perform(loeschen(JA).header("Authorization", inhaber(s)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(zweit).isEqualTo(erst);
        verify(mail, times(1)).sendLoeschungMail(anyString(), anyString(), anyString(), any());
    }

    @Test
    void ohneOderMitFalscherBestaetigung_400() throws Exception {
        Shop s = laden();
        mockMvc.perform(loeschen("{}").header("Authorization", inhaber(s))).andExpect(status().isBadRequest());
        mockMvc.perform(loeschen("{\"bestaetigung\":\"ja\"}").header("Authorization", inhaber(s)))
                .andExpect(status().isBadRequest());
        assertThat(frisch(s).getLoeschungBeantragtAm()).isNull();
    }

    @Test
    void mitarbeiterGeraet_403() throws Exception {
        Shop s = laden();
        StaffToken kasse = zugaenge.save(StaffToken.create(s, "Kasse"));
        mockMvc.perform(loeschen(JA).header("X-Staff-Token", kasse.getToken())).andExpect(status().isForbidden());
        assertThat(frisch(s).getLoeschungBeantragtAm()).isNull();
    }

    @Test
    void filialUnterkonto_403() throws Exception {
        mockMvc.perform(loeschen(JA).with(user("filiale").roles("FILIALE"))).andExpect(status().isForbidden());
    }

    @Test
    void supportZugang_409() throws Exception {
        Shop s = laden();
        mockMvc.perform(loeschen(JA).header("Authorization", "Bearer " + jwt.generateSupportToken(s.getId())))
                .andExpect(status().isConflict());
        assertThat(frisch(s).getLoeschungBeantragtAm()).isNull();
    }

    @Test
    void danach_keineBezahlseiteMehr() throws Exception {
        Shop s = laden();
        assertThat(zahlung.moeglich(s)).isTrue();
        mockMvc.perform(loeschen(JA).header("Authorization", inhaber(s))).andExpect(status().isOk());
        assertThat(zahlung.moeglich(frisch(s))).isFalse();
    }

    @Test
    void me_nenntDasLoeschDatum() throws Exception {
        Shop s = laden();
        mockMvc.perform(get("/api/shop/me").header("Authorization", inhaber(s)))
                .andExpect(jsonPath("$.loeschungAm").isEmpty());
        mockMvc.perform(loeschen(JA).header("Authorization", inhaber(s))).andExpect(status().isOk());
        mockMvc.perform(get("/api/shop/me").header("Authorization", inhaber(s)))
                .andExpect(jsonPath("$.loeschungAm").isNotEmpty());
    }

    @Test
    void ohneOderMitFalschemPasswort_400_undNichtsPassiert() throws Exception {
        Shop s = mitAbo();
        String ohne = "{\"bestaetigung\":\"LOESCHEN\"}";
        String leer = "{\"bestaetigung\":\"LOESCHEN\",\"passwort\":\"\"}";
        String falsch = "{\"bestaetigung\":\"LOESCHEN\",\"passwort\":\"falsch\"}";
        for (String body : new String[] { ohne, leer, falsch }) {
            mockMvc.perform(loeschen(body).header("Authorization", inhaber(s)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value(com.example.stemplekarte.controller.KontoController.PASSWORT_FALSCH));
        }
        Shop f = frisch(s);
        assertThat(f.getLoeschungBeantragtAm()).isNull();
        assertThat(f.getStripeStatus()).isEqualTo("active");
        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("DELETE"));
        verify(mail, times(0)).sendLoeschungMail(anyString(), anyString(), anyString(), any());
    }

    /** Wie der Login: nach 10 Fehlversuchen 10 Minuten Pause, auch mit dem richtigen Passwort. */
    @Test
    void zuVieleFalschePasswoerter_429_auchDanachMitRichtigem() throws Exception {
        Shop s = laden();
        String falsch = "{\"bestaetigung\":\"LOESCHEN\",\"passwort\":\"falsch\"}";
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(loeschen(falsch).header("Authorization", inhaber(s))).andExpect(status().isBadRequest());
        }
        mockMvc.perform(loeschen(JA).header("Authorization", inhaber(s)))
                .andExpect(status().isTooManyRequests());
        assertThat(frisch(s).getLoeschungBeantragtAm()).isNull();

        // Ein anderer Laden ist davon nicht betroffen.
        Shop anderer = laden();
        mockMvc.perform(loeschen(JA).header("Authorization", inhaber(anderer))).andExpect(status().isOk());
    }
    // ── Geschuetzte Laeden: Demo, LOESCHUNG_GESCHUETZT, Ordner "Intern" ──

    /**
     * Wie beim Loeschen nach Vertragsende: diese Laeden loescht nie eine
     * Automatik. Schon der Antrag wird abgelehnt - 400 mit code, nicht 403
     * (darauf meldet das Frontend ab). Keine Sperre, kein Stripe, keine Mail,
     * kein Fehlversuch beim Passwort.
     */
    private void abgelehnt(Shop s) throws Exception {
        mockMvc.perform(loeschen(JA).header("Authorization", inhaber(s)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("KONTO_GESCHUETZT"))
                .andExpect(jsonPath("$.error").value(com.example.stemplekarte.controller.KontoController.GESCHUETZT));
        Shop f = frisch(s);
        assertThat(f.getLoeschungBeantragtAm()).isNull();
        assertThat(f.getStripeStatus()).isEqualTo("active");
        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("DELETE"));
        verify(mail, times(0)).sendLoeschungMail(anyString(), anyString(), anyString(), any());
        verify(mail, times(0)).sendBetreiberHinweis(anyString(), anyString(), anyString());
    }

    @Test
    void demoLaden_400_nichtsPassiert() throws Exception {
        Shop s = mitAbo();
        s.setDemo(true);
        abgelehnt(shops.save(s));
    }

    @Test
    void ordnerIntern_400_nichtsPassiert() throws Exception {
        Shop s = mitAbo();
        s.setAdminOrdner("Intern");
        abgelehnt(shops.save(s));
    }

    /**
     * Geschuetzt geht vor dem Passwort: auch mit falschem Passwort kommt
     * KONTO_GESCHUETZT, und die Versuche zaehlen nicht - nach 11 Anlaeufen
     * kein 429. Ohne Schutz klappt danach das richtige Passwort sofort.
     */
    @Test
    void geschuetzt_falschesPasswort_keinFehlversuch_kein429() throws Exception {
        Shop s = mitAbo();
        s.setAdminOrdner("Intern");
        s = shops.save(s);
        String falsch = "{\"bestaetigung\":\"LOESCHEN\",\"passwort\":\"falsch\"}";
        for (int i = 0; i < 11; i++) {
            mockMvc.perform(loeschen(falsch).header("Authorization", inhaber(s)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("KONTO_GESCHUETZT"));
        }
        assertThat(frisch(s).getLoeschungBeantragtAm()).isNull();

        Shop f = frisch(s);
        f.setAdminOrdner(null);
        shops.save(f);
        mockMvc.perform(loeschen(JA).header("Authorization", inhaber(f))).andExpect(status().isOk());
    }

    @Test
    void geschuetzteListe_400_nichtsPassiert() throws Exception {
        Shop s = Shop.create("schutz-" + UUID.randomUUID() + "@test.invalid",
                passwoerter.encode(PASSWORT), "Café Schutz", 3);
        org.springframework.test.util.ReflectionTestUtils.setField(s, "id", "SHOP-KONTOSCHUTZ");
        s.setStripeCustomerId("cus_konto");
        s.setStripeAbo("sub_schutz", "active", "MONAT", Instant.now().plus(Duration.ofDays(30)), false);
        abgelehnt(shops.save(s));
    }
}
