package com.example.stemplekarte.security;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopPayment;
import com.example.stemplekarte.repository.ShopPaymentRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.service.AboService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Abo verlaengern: Datumsregel, doppelte Referenz, und der Zugang mit dem
 * API-Schluessel durch die ECHTE Filterkette.
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:abotest;DB_CLOSE_DELAY=-1",
        "stempelkarte.admin-api-key=" + AboVerlaengerungTest.KEY
})
@AutoConfigureMockMvc
class AboVerlaengerungTest {

    static final String KEY = "test-schluessel-nur-fuer-diesen-test-0123456789";

    @Autowired private MockMvc mockMvc;
    @Autowired private AboService abo;
    @Autowired private ShopRepository shops;
    @Autowired private ShopPaymentRepository payments;

    private Shop laden() {
        return shops.save(Shop.create("abo-" + UUID.randomUUID() + "@test.invalid", "hash", "Abo-Test", 3));
    }

    private Shop ladenBezahltBis(LocalDate bis) {
        Shop s = laden();
        s.setPaidUntil(bis);
        return shops.save(s);
    }

    private static String ref() {
        return "PLB-" + UUID.randomUUID();
    }

    private LocalDate bezahltBis(Shop s) {
        return shops.findById(s.getId()).orElseThrow().getPaidUntil();
    }

    private static String body(int months, String reference, String amount) {
        return "{\"months\":" + months + ",\"paymentReference\":\"" + reference + "\",\"amount\":" + amount + "}";
    }

    private MockHttpServletRequestBuilder extend(String shopId, String json) {
        return post("/api/admin/shops/" + shopId + "/extend")
                .contentType(MediaType.APPLICATION_JSON).content(json);
    }

    // ── Datumsregel ─────────────────────────────────────────────────────

    @Test
    void neuerLaden_hatKeinDatum() {
        assertThat(bezahltBis(laden())).isNull();
    }

    @Test
    void ersteZahlung_giltBisMonatsende() {
        Shop s = laden();
        LocalDate heute = LocalDate.of(2026, 12, 1);
        var e = abo.verlaengern(s.getId(), 1, ref(), new BigDecimal("30.00"), ShopPayment.QUELLE_AUTOMATIK, heute);
        assertThat(e.vorher()).isNull();
        assertThat(e.nachher()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(bezahltBis(s)).isEqualTo(LocalDate.of(2026, 12, 31));
    }

    @Test
    void fruehBezahlt_verliertKeineTage() {
        Shop s = ladenBezahltBis(LocalDate.of(2026, 12, 31));
        var e = abo.verlaengern(s.getId(), 1, ref(), null, ShopPayment.QUELLE_ADMIN, LocalDate.of(2026, 12, 20));
        assertThat(e.vorher()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(bezahltBis(s)).isEqualTo(LocalDate.of(2027, 1, 31));
    }

    @Test
    void puenktlichBezahlt_amMonatsersten() {
        Shop s = ladenBezahltBis(LocalDate.of(2026, 11, 30));
        abo.verlaengern(s.getId(), 1, ref(), null, ShopPayment.QUELLE_ADMIN, LocalDate.of(2026, 12, 1));
        assertThat(bezahltBis(s)).isEqualTo(LocalDate.of(2026, 12, 31));
    }

    @Test
    void zuSpaetBezahlt_giltFuerDenLaufendenMonat() {
        Shop s = ladenBezahltBis(LocalDate.of(2026, 10, 31));
        abo.verlaengern(s.getId(), 1, ref(), null, ShopPayment.QUELLE_ADMIN, LocalDate.of(2026, 12, 20));
        assertThat(bezahltBis(s)).isEqualTo(LocalDate.of(2026, 12, 31));
    }

    @Test
    void februar_endetAmRichtigenTag_undRutschtNicht() {
        Shop s = ladenBezahltBis(LocalDate.of(2027, 1, 31));
        abo.verlaengern(s.getId(), 1, ref(), null, ShopPayment.QUELLE_ADMIN, LocalDate.of(2027, 1, 30));
        assertThat(bezahltBis(s)).isEqualTo(LocalDate.of(2027, 2, 28));
        abo.verlaengern(s.getId(), 1, ref(), null, ShopPayment.QUELLE_ADMIN, LocalDate.of(2027, 2, 27));
        assertThat(bezahltBis(s)).isEqualTo(LocalDate.of(2027, 3, 31));
    }

    @Test
    void mehrereMonate() {
        Shop s = ladenBezahltBis(LocalDate.of(2026, 12, 31));
        abo.verlaengern(s.getId(), 12, ref(), null, ShopPayment.QUELLE_ADMIN, LocalDate.of(2026, 12, 1));
        assertThat(bezahltBis(s)).isEqualTo(LocalDate.of(2027, 12, 31));
    }

    @Test
    void zahlung_beendetDieTestphase() {
        Shop s = laden();
        s.setTestBis(Instant.now().plus(5, ChronoUnit.DAYS));
        shops.save(s);
        var e = abo.verlaengern(s.getId(), 1, ref(), null, ShopPayment.QUELLE_ADMIN);
        assertThat(e.testphaseBeendet()).isTrue();
        assertThat(shops.findById(s.getId()).orElseThrow().getTestBis()).isNull();
    }

    // ── Doppelte Referenz ───────────────────────────────────────────────

    @Test
    void doppelteReferenz_aendertNichts() {
        Shop s = laden();
        String ref = ref();
        LocalDate heute = LocalDate.of(2026, 12, 1);
        abo.verlaengern(s.getId(), 1, ref, new BigDecimal("30"), ShopPayment.QUELLE_AUTOMATIK, heute);
        long vorher = payments.count();

        var zweite = abo.verlaengern(s.getId(), 3, ref, new BigDecimal("99"), ShopPayment.QUELLE_AUTOMATIK,
                heute.plusDays(10));

        assertThat(zweite.bereitsGebucht()).isTrue();
        assertThat(zweite.nachher()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(bezahltBis(s)).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(payments.count()).isEqualTo(vorher);
    }

    @Test
    void referenzEinesAnderenLadens_wirdAbgelehnt() {
        Shop a = laden();
        Shop b = laden();
        String ref = ref();
        abo.verlaengern(a.getId(), 1, ref, null, ShopPayment.QUELLE_ADMIN);
        assertThatThrownBy(() -> abo.verlaengern(b.getId(), 1, ref, null, ShopPayment.QUELLE_ADMIN))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409");
        assertThat(bezahltBis(b)).isNull();
    }

    // ── Zugang ──────────────────────────────────────────────────────────

    @Test
    void ohneSchluessel_401() throws Exception {
        Shop s = laden();
        mockMvc.perform(extend(s.getId(), body(1, ref(), "30.00"))).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/shops/subscriptions")).andExpect(status().isUnauthorized());
        assertThat(bezahltBis(s)).isNull();
    }

    @Test
    void falscherSchluessel_401() throws Exception {
        Shop s = laden();
        mockMvc.perform(extend(s.getId(), body(1, ref(), "30.00")).header("X-Admin-Api-Key", KEY + "x"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/shops/subscriptions").header("X-Admin-Api-Key", "falsch"))
                .andExpect(status().isUnauthorized());
        assertThat(bezahltBis(s)).isNull();
    }

    @Test
    void richtigerSchluessel_verlaengert_undZweiterAufrufAendertNichts() throws Exception {
        Shop s = laden();
        String ref = ref();
        String erwartet = java.time.YearMonth.from(AboService.heute()).atEndOfMonth().toString();

        mockMvc.perform(extend(s.getId(), body(1, ref, "30.00")).header("X-Admin-Api-Key", KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(s.getId()))
                .andExpect(jsonPath("$.paidUntilAlt").doesNotExist())
                .andExpect(jsonPath("$.paidUntilNeu").value(erwartet))
                .andExpect(jsonPath("$.bereitsGebucht").value(false))
                .andExpect(jsonPath("$.status").value("BEZAHLT"));

        mockMvc.perform(extend(s.getId(), body(1, ref, "30.00")).header("X-Admin-Api-Key", KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paidUntilNeu").value(erwartet))
                .andExpect(jsonPath("$.bereitsGebucht").value(true));

        assertThat(bezahltBis(s)).isEqualTo(java.time.YearMonth.from(AboService.heute()).atEndOfMonth());
        ShopPayment p = payments.findByReference(ref).orElseThrow();
        assertThat(p.getQuelle()).isEqualTo(ShopPayment.QUELLE_AUTOMATIK);
        assertThat(p.getAmount()).isEqualByComparingTo("30.00");
    }

    @Test
    void unbekannterLaden_404() throws Exception {
        mockMvc.perform(extend("SHOP-GIBTSNICHT", body(1, ref(), "30.00")).header("X-Admin-Api-Key", KEY))
                .andExpect(status().isNotFound());
    }

    @Test
    void ungueltigeEingaben_400() throws Exception {
        Shop s = laden();
        String lang = "x".repeat(101);
        String[] kaputt = {
                body(0, ref(), "30.00"),
                body(13, ref(), "30.00"),
                body(1, ref(), "-1"),
                body(1, ref(), "30.001"),
                body(1, lang, "30.00"),
                body(1, " ", "30.00"),
                "{\"paymentReference\":\"" + ref() + "\"}",
                "{\"months\":\"viele\",\"paymentReference\":\"" + ref() + "\"}",
        };
        for (String json : kaputt) {
            int status = mockMvc.perform(extend(s.getId(), json).header("X-Admin-Api-Key", KEY))
                    .andReturn().getResponse().getStatus();
            assertThat(status).as(json).isEqualTo(400);
        }
        assertThat(bezahltBis(s)).isNull();
    }

    @Test
    void liste_zeigtAlleLaeden_auchOhneDatum() throws Exception {
        Shop ohne = laden();
        Shop ueberfaellig = ladenBezahltBis(AboService.heute().minusDays(5));

        mockMvc.perform(get("/api/admin/shops/subscriptions").header("X-Admin-Api-Key", KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='" + ohne.getId() + "')].status").value("OHNE"))
                .andExpect(jsonPath("$[?(@.id=='" + ohne.getId() + "')].email").value(ohne.getEmail()))
                .andExpect(jsonPath("$[?(@.id=='" + ueberfaellig.getId() + "')].status").value("UEBERFAELLIG"))
                .andExpect(jsonPath("$[?(@.id=='" + ueberfaellig.getId() + "')].ueberfaelligTage").value(5));
    }

    @Test
    void schluessel_oeffnetSonstNichtsImAdminBereich() throws Exception {
        Shop s = laden();
        String[] andere = {"/api/admin/shops", "/api/admin/stats", "/api/admin/zugriffe"};
        for (String pfad : andere) {
            int status = mockMvc.perform(get(pfad).header("X-Admin-Api-Key", KEY)).andReturn().getResponse().getStatus();
            assertThat(status).as(pfad).isIn(401, 403);
        }
        int sperren = mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/toggle").header("X-Admin-Api-Key", KEY))
                .andReturn().getResponse().getStatus();
        assertThat(sperren).isIn(401, 403);
        assertThat(shops.findById(s.getId()).orElseThrow().isActive()).isTrue();
    }

    @Test
    void adminLogin_darfVerlaengern_ohneBetrag() throws Exception {
        Shop s = laden();
        String ref = ref();
        mockMvc.perform(extend(s.getId(), "{\"months\":1,\"paymentReference\":\"" + ref + "\"}")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bereitsGebucht").value(false));
        assertThat(payments.findByReference(ref).orElseThrow().getQuelle()).isEqualTo(ShopPayment.QUELLE_ADMIN);
    }

    @Test
    void laden_undFiliale_duerfenNicht() throws Exception {
        Shop s = laden();
        for (String rolle : new String[]{"SHOP", "FILIALE", "API", "STAFF"}) {
            mockMvc.perform(extend(s.getId(), body(1, ref(), "30.00")).with(user("x").roles(rolle)))
                    .andExpect(status().isForbidden());
        }
        assertThat(bezahltBis(s)).isNull();
    }
}
