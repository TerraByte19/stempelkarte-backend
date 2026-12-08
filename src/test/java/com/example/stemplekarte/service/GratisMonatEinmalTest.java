package com.example.stemplekarte.service;

import com.example.stemplekarte.controller.AdminController;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Den Gratis-Monat gibt es nur einmal je Laden (Inhaber 04.12.2026).
 * Vorher bekam jeder neu angelegte Laden 30 Tage - auch einer, der seinen
 * Testmonat schon hatte, geloescht und mit derselben E-Mail neu angelegt
 * wurde. Erkannt wird "derselbe Laden" an der E-Mail (normiert, gehasht);
 * der Merker ueberlebt das Loeschen. Der Admin kann per Testphase
 * trotzdem Tage geben.
 */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:gratismonattest;DB_CLOSE_DELAY=-1",
        "stempelkarte.gratis-monat-schluessel=test-geheimnis"})
@AutoConfigureMockMvc
class GratisMonatEinmalTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ShopRepository shops;
    @Autowired private ShopService shopService;
    @MockitoBean private EmailService mail;
    @Autowired private com.example.stemplekarte.repository.GratisMonatRepository merker;
    @Autowired private GratisMonatAufraeumen aufraeumen;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired private com.example.stemplekarte.security.JwtService jwt;

    private final ObjectMapper json = new ObjectMapper();

    private static MockHttpServletRequestBuilder admin(MockHttpServletRequestBuilder r) {
        return r.with(user("admin").roles("ADMIN"));
    }

    private JsonNode anlegen(String email) throws Exception {
        String antwort = mockMvc.perform(admin(post("/api/admin/shops/create"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"geheim123\",\"name\":\"Café Test\","
                                + "\"maxTokens\":3}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(antwort);
    }

    private void loeschen(String shopId) throws Exception {
        mockMvc.perform(admin(delete("/api/admin/shops/" + shopId))).andExpect(status().isOk());
    }

    /** GET /api/shop/me als dieser Laden (Dashboard). */
    private JsonNode me(String shopId) throws Exception {
        Shop s = shops.findById(shopId).orElseThrow();
        String antwort = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/shop/me").header("Authorization", "Bearer " + jwt.generateToken(s.getId(), s.getEmail())))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(antwort);
    }

    private static String email() {
        return "gratis-" + UUID.randomUUID().toString().substring(0, 8) + "@test.invalid";
    }

    @Test
    void ersterLaden_bekommtDreissigTage() throws Exception {
        Instant vorher = Instant.now();
        JsonNode a = anlegen(email());
        assertThat(a.path("gratisMonat").asBoolean()).isTrue();
        assertThat(a.has("hinweis")).isFalse();
        Shop s = shops.findById(a.path("id").asText()).orElseThrow();
        assertThat(s.getTestBis()).isAfter(vorher.plus(Duration.ofDays(29)));
    }

    @Test
    void geloeschtUndNeuAngelegt_keinZweiterGratisMonat_schonfristWieNachDemTest() throws Exception {
        String email = email();
        JsonNode erster = anlegen(email);
        loeschen(erster.path("id").asText());

        // Gross geschrieben und mit +Zusatz: trotzdem dieselbe Adresse.
        String andersGeschrieben = email.replace("@", "+neu@").toUpperCase();
        Instant vorher = Instant.now();
        JsonNode zweiter = anlegen(andersGeschrieben);

        assertThat(zweiter.path("gratisMonat").asBoolean()).isFalse();
        assertThat(zweiter.path("hinweis").asText()).isEqualTo(AdminController.OHNE_GRATIS_MONAT);
        Shop s = shops.findById(zweiter.path("id").asText()).orElseThrow();
        // Testphase sofort vorbei: 7 Tage Schonfrist, dann gesperrt.
        assertThat(s.getTestBis()).isBetween(vorher.minusSeconds(1), Instant.now());
        Instant jetzt = Instant.now();
        assertThat(TarifPruefung.inSchonfrist(s, jetzt)).isTrue();
        assertThat(TarifPruefung.testVorbei(s, jetzt)).isFalse();
        assertThat(TarifPruefung.testVorbei(s, jetzt.plus(Duration.ofDays(7)).plusSeconds(1))).isTrue();
        // Keine Mail "Dein Gratis-Monat ist seit heute vorbei" - es gab ja keinen.
        assertThat(s.getTestMailStufe()).isEqualTo(TestphaseErinnerungService.STUFE_VORBEI);
        // Bezahlseite: sofort abbuchen, kein Gratis-Zeitraum bei Stripe.
        Instant start = ZahlungService.ersteAbbuchung(s);
        assertThat(start == null || !start.isAfter(Instant.now())).isTrue();
    }

    @Test
    void ladenVonVorDemMerker_geloescht_neuAngelegt_keinGratisMonat() throws Exception {
        String email = email();
        // Bestandsladen: direkt gespeichert, nie ueber anlegen() gelaufen.
        Shop alt = shops.save(Shop.create(email, "hash", "Alter Laden", 3));
        loeschen(alt.getId());
        assertThat(anlegen(email).path("gratisMonat").asBoolean()).isFalse();
    }

    @Test
    void adminGibtTrotzdemTage_ueberDieTestphase() throws Exception {
        String email = email();
        loeschen(anlegen(email).path("id").asText());
        String id = anlegen(email).path("id").asText();
        assertThat(shops.findById(id).orElseThrow().hatteGratisMonat()).isFalse();

        mockMvc.perform(admin(post("/api/admin/shops/" + id + "/test"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"tage\":30}"))
                .andExpect(status().isOk());
        Shop s = shops.findById(id).orElseThrow();
        assertThat(s.testTageUebrig(Instant.now())).isEqualTo(30);
        assertThat(TarifPruefung.inSchonfrist(s, Instant.now())).isFalse();
        assertThat(s.getTestMailStufe()).isZero();
        // Vom Admin geschenkte Tage sind ein Gratis-Zeitraum: danach passt "Gratis-Monat vorbei".
        assertThat(s.hatteGratisMonat()).isTrue();
        assertThat(me(id).path("gratisMonat").asBoolean(false)).isTrue();
    }

    // ── Dashboard: hatte der Laden einen Gratis-Monat? ──────────────────

    @Test
    void me_mitGratisMonat_meldetIhn() throws Exception {
        String id = anlegen(email()).path("id").asText();
        assertThat(shops.findById(id).orElseThrow().hatteGratisMonat()).isTrue();
        JsonNode m = me(id);
        assertThat(m.path("gratisMonat").isBoolean()).isTrue();
        assertThat(m.path("gratisMonat").asBoolean()).isTrue();
        assertThat(m.path("testTage").asInt()).isEqualTo(30);
    }

    /**
     * Fehler: ein Laden ohne Gratis-Monat sah "Dein Gratis-Monat ist vorbei".
     * Das Dashboard braucht dafuer die Angabe, ob es einen gab.
     */
    @Test
    void me_ohneGratisMonat_meldetFalse() throws Exception {
        String email = email();
        loeschen(anlegen(email).path("id").asText());
        String id = anlegen(email).path("id").asText();
        assertThat(shops.findById(id).orElseThrow().hatteGratisMonat()).isFalse();
        JsonNode m = me(id);
        assertThat(m.path("gratisMonat").isBoolean()).isTrue();
        assertThat(m.path("gratisMonat").asBoolean()).isFalse();
        // Die Schonfrist laeuft wie bisher: Testphase vorbei, noch nicht gesperrt.
        assertThat(m.path("testTage").asInt()).isZero();
        assertThat(m.path("testVorbei").asBoolean()).isFalse();
    }

    /**
     * Sonderpreis 0 Euro: dauerhaft frei, nie gesperrt. Ein Hinweis zur
     * Testphase ("noch X Tage gratis", "Gratis-Monat vorbei, ab morgen
     * gesperrt") waere falsch - das Dashboard bekommt keine Testphase.
     */
    @Test
    void me_sonderpreisNullEuro_keineTestphase() throws Exception {
        String id = anlegen(email()).path("id").asText();
        Shop s = shops.findById(id).orElseThrow();
        s.setFesterPreisCent(0);
        shops.save(s);
        JsonNode m = me(id);
        assertThat(m.path("testTage").isNumber()).isFalse();
        assertThat(m.path("testVorbei").asBoolean()).isFalse();
    }

    /** Wie /me: im Admin-Panel kein "Test vorbei" fuer einen Laden mit 0 Euro. */
    @Test
    void adminListe_sonderpreisNullEuro_keineTestphase() throws Exception {
        String id = anlegen(email()).path("id").asText();
        Shop s = shops.findById(id).orElseThrow();
        s.setFesterPreisCent(0);
        shops.save(s);
        String antwort = mockMvc.perform(admin(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/admin/shops")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode zeile = null;
        for (JsonNode z : json.readTree(antwort)) if (id.equals(z.path("id").asText())) zeile = z;
        assertThat(zeile).isNotNull();
        assertThat(zeile.path("testTage").isNumber()).isFalse();
        assertThat(zeile.path("inSchonfrist").asBoolean()).isFalse();
    }

    @Test
    void andereEmail_bekommtDenGratisMonat() throws Exception {
        loeschen(anlegen(email()).path("id").asText());
        assertThat(anlegen(email()).path("gratisMonat").asBoolean()).isTrue();
    }

    @Test
    void schluessel_normiert() {
        String a = ShopService.gratisMonatSchluessel(" Laden@Test.de ", "geheim");
        assertThat(ShopService.gratisMonatSchluessel("laden+zwei@test.de", "geheim")).isEqualTo(a);
        assertThat(ShopService.gratisMonatSchluessel("laden2@test.de", "geheim")).isNotEqualTo(a);
        assertThat(a).hasSize(64).doesNotContain("laden");
    }

    /**
     * Review: ein reiner SHA-256 der E-Mail laesst sich mit einer Adressliste
     * zurueckrechnen. Mit Schluessel (HMAC) nicht; anderer Schluessel =
     * anderer Merker. Ohne Schluessel bleibt es beim SHA-256.
     */
    @Test
    void schluessel_hmacMitGeheimnis_ohneGeheimnisSha256() throws Exception {
        String mitA = ShopService.gratisMonatSchluessel("laden@test.de", "geheim-a");
        String mitB = ShopService.gratisMonatSchluessel("laden@test.de", "geheim-b");
        String ohne = ShopService.gratisMonatSchluessel("laden@test.de", "");
        String sha = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest("laden@test.de".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertThat(mitA).isNotEqualTo(mitB).isNotEqualTo(sha).hasSize(64);
        assertThat(ohne).isEqualTo(sha);
        assertThat(ShopService.gratisMonatSchluessel("laden@test.de", null)).isEqualTo(sha);
    }

    // ── Aufbewahrung: Merker nach 2 Jahren weg (Inhaber 05.12.2026) ─────

    private String merkerVon(String email) {
        return ShopService.gratisMonatSchluessel(email, "test-geheimnis");
    }

    private void zuruckdatieren(String email, int tage) {
        jdbc.update("update gratis_monate set angelegt_am = ? where id = ?",
                java.sql.Timestamp.from(Instant.now().minus(Duration.ofDays(tage))), merkerVon(email));
    }

    @Test
    void aufraeumen_loeschtNachZweiJahren_danachWiederGratisMonat() throws Exception {
        String email = email();
        loeschen(anlegen(email).path("id").asText());
        assertThat(merker.findById(merkerVon(email))).isPresent();

        assertThat(aufraeumen.tage()).isEqualTo(730);
        aufraeumen.lauf(Instant.now().plus(Duration.ofDays(729)));
        assertThat(merker.findById(merkerVon(email))).isPresent();

        aufraeumen.lauf(Instant.now().plus(Duration.ofDays(731)));
        assertThat(merker.findById(merkerVon(email))).isEmpty();
        assertThat(anlegen(email).path("gratisMonat").asBoolean()).isTrue();
    }

    @Test
    void aufraeumen_nurAlte_jungeBleiben() {
        String alt = email();
        String jung = email();
        merker.save(com.example.stemplekarte.model.GratisMonat.create(merkerVon(alt), "SHOP-ALT"));
        merker.save(com.example.stemplekarte.model.GratisMonat.create(merkerVon(jung), "SHOP-JUNG"));
        zuruckdatieren(alt, 731);
        zuruckdatieren(jung, 729);

        assertThat(aufraeumen.lauf(Instant.now())).isGreaterThanOrEqualTo(1);
        assertThat(merker.findById(merkerVon(alt))).isEmpty();
        assertThat(merker.findById(merkerVon(jung))).isPresent();
    }

    @Test
    void erneutGeschrieben_zweiJahreLaufenNeu() throws Exception {
        // Loeschen des Ladens schreibt den Merker erneut.
        String email = email();
        String id = anlegen(email).path("id").asText();
        zuruckdatieren(email, 700);
        loeschen(id);
        aufraeumen.lauf(Instant.now().plus(Duration.ofDays(100)));
        assertThat(merker.findById(merkerVon(email))).isPresent();

        // Erneuter Anlageversuch (ohne Gratis-Monat) schreibt ihn auch neu; der erste Laden bleibt vermerkt.
        String andere = email();
        String erster = anlegen(andere).path("id").asText();
        loeschen(erster);
        zuruckdatieren(andere, 700);
        anlegen(andere);
        aufraeumen.lauf(Instant.now().plus(Duration.ofDays(100)));
        assertThat(merker.findById(merkerVon(andere))).get()
                .satisfies(g -> assertThat(g.getShopId()).isEqualTo(erster))
                .satisfies(g -> assertThat(g.getAngelegtAm()).isAfter(Instant.now().minus(Duration.ofMinutes(5))));
    }

    @Test
    void aufbewahrung_perEigenschaft_unsinnGibtStandard() {
        assertThat(new GratisMonatAufraeumen(merker, 30).tage()).isEqualTo(30);
        assertThat(new GratisMonatAufraeumen(merker, 0).tage()).isEqualTo(730);
        String email = email();
        merker.save(com.example.stemplekarte.model.GratisMonat.create(merkerVon(email), "SHOP-X"));
        zuruckdatieren(email, 31);
        new GratisMonatAufraeumen(merker, 30).lauf(Instant.now());
        assertThat(merker.findById(merkerVon(email))).isEmpty();
    }
}
