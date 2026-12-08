package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.FilialZugang;
import com.example.stemplekarte.model.LadenMitteilung;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopOrt;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.FilialZugangRepository;
import com.example.stemplekarte.repository.LadenMitteilungRepository;
import com.example.stemplekarte.repository.ShopOrtRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Mitteilungen des Betreibers an die Laeden (Wartungs-Ankuendigung, AGB)
 * durch die ECHTE Filterkette: nur der Admin schreibt und loescht, der
 * Laden liest nur, was an alle oder an ihn geht und gerade im Zeitraum
 * liegt. Ein gesperrter Laden sieht sie weiterhin. Der Text kommt
 * unveraendert zurueck - escaped wird beim Anzeigen (React setzt Text).
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ladenmitteilung;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class LadenMitteilungTest {

    private static final String ADMIN = "/api/admin/mitteilungen";
    private static final String LADEN = "/api/shop/mitteilungen";
    private static final String FILIALE = "/api/filiale/mitteilungen";

    @Autowired private MockMvc mockMvc;
    @Autowired private LadenMitteilungRepository mitteilungen;
    @Autowired private ShopRepository shops;
    @Autowired private JwtService jwt;
    @Autowired private ShopOrtRepository orte;
    @Autowired private FilialZugangRepository zugaenge;

    @BeforeEach
    void leeren() {
        mitteilungen.deleteAll();
    }

    private Shop laden(String name) {
        return shops.save(Shop.create("mitteilung-" + UUID.randomUUID() + "@test.invalid", "hash", name, 3));
    }

    private String token(Shop s) {
        return "Bearer " + jwt.generateToken(s.getId(), s.getEmail());
    }

    /** Echtes Filial-Login: Kette mit einer Filiale und einem Unterkonto daran. */
    private String filialToken(Shop kette) {
        ShopOrt ort = orte.save(ShopOrt.create(kette, "Mitte", 52.5, 13.4));
        FilialZugang z = zugaenge.save(FilialZugang.create(kette,
                "mitteilung-" + UUID.randomUUID().toString().substring(0, 8), "hash", ort.getId()));
        return "Bearer " + jwt.generateFilialToken(z.getId(), kette.getId(), z.getTokenVersion());
    }

    private Shop kette(String name) {
        Shop s = Shop.create("kette-" + UUID.randomUUID() + "@test.invalid", "hash", name, 3);
        s.setTarif(Tarif.KETTE);
        return shops.save(s);
    }

    private static MockHttpServletRequestBuilder admin(MockHttpServletRequestBuilder r) {
        return r.with(user("admin").roles("ADMIN"));
    }

    private static String json(String text, String art, Instant von, Instant bis, String shopId) {
        return "{\"text\":" + (text == null ? "null" : "\"" + text.replace("\"", "\\\"") + "\"")
                + ",\"art\":" + (art == null ? "null" : "\"" + art + "\"")
                + ",\"von\":" + (von == null ? "null" : "\"" + von + "\"")
                + ",\"bis\":" + (bis == null ? "null" : "\"" + bis + "\"")
                + ",\"shopId\":" + (shopId == null ? "null" : "\"" + shopId + "\"") + "}";
    }

    private String anlegen(String text, String art, Instant von, Instant bis, String shopId) throws Exception {
        String antwort = mockMvc.perform(admin(post(ADMIN)).contentType(MediaType.APPLICATION_JSON)
                        .content(json(text, art, von, bis, shopId)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(antwort, "$.id");
    }

    private static Instant in(Duration d) {
        return Instant.now().plus(d);
    }

    @Test
    void anAlle_jederLadenSiehtSie() throws Exception {
        Shop a = laden("A");
        Shop b = laden("B");
        String id = anlegen("Wartung am 10.12. von 22 bis 23 Uhr", "WARTUNG", null, in(Duration.ofDays(2)), null);

        for (Shop s : new Shop[]{a, b}) {
            mockMvc.perform(get(LADEN).header("Authorization", token(s)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.mitteilungen.length()").value(1))
                    .andExpect(jsonPath("$.mitteilungen[0].id").value(id))
                    .andExpect(jsonPath("$.mitteilungen[0].art").value("WARTUNG"))
                    .andExpect(jsonPath("$.mitteilungen[0].text").value("Wartung am 10.12. von 22 bis 23 Uhr"))
                    // Wem sie gilt, geht den Laden nichts an.
                    .andExpect(jsonPath("$.mitteilungen[0].shopId").doesNotExist());
        }
    }

    @Test
    void anEinenLaden_dieAnderenSehenSieNicht() throws Exception {
        Shop a = laden("Gemeint");
        Shop b = laden("Andere");
        String id = anlegen("Nur für dich", null, null, in(Duration.ofDays(1)), a.getId());

        mockMvc.perform(get(LADEN).header("Authorization", token(a)))
                .andExpect(jsonPath("$.mitteilungen[0].id").value(id))
                .andExpect(jsonPath("$.mitteilungen[0].art").value("INFO"));
        mockMvc.perform(get(LADEN).header("Authorization", token(b)))
                .andExpect(jsonPath("$.mitteilungen.length()").value(0));
        mockMvc.perform(admin(get(ADMIN)))
                .andExpect(jsonPath("$.mitteilungen[0].shopId").value(a.getId()))
                .andExpect(jsonPath("$.mitteilungen[0].shopName").value("Gemeint"))
                .andExpect(jsonPath("$.mitteilungen[0].aktiv").value(true));
    }

    @Test
    void nurImZeitraum() throws Exception {
        Shop a = laden("Zeit");
        String spaeter = anlegen("Kommt erst noch", "INFO", in(Duration.ofDays(1)), in(Duration.ofDays(2)), null);
        // Schon abgelaufene lassen sich gar nicht erst anlegen; direkt speichern.
        LadenMitteilung vorbei = mitteilungen.save(LadenMitteilung.create(LadenMitteilung.Art.INFO, "Vorbei",
                Instant.now().minus(Duration.ofDays(3)), Instant.now().minus(Duration.ofDays(1)), null, null));
        String jetzt = anlegen("Jetzt", "INFO", null, in(Duration.ofHours(1)), null);

        mockMvc.perform(get(LADEN).header("Authorization", token(a)))
                .andExpect(jsonPath("$.mitteilungen.length()").value(1))
                .andExpect(jsonPath("$.mitteilungen[0].id").value(jetzt))
                .andExpect(jsonPath("$.mitteilungen[*].id", not(hasItem(spaeter))))
                .andExpect(jsonPath("$.mitteilungen[*].id", not(hasItem(vorbei.getId()))));
        // Im Admin stehen alle drei, mit aktiv = jetzt sichtbar.
        mockMvc.perform(admin(get(ADMIN)))
                .andExpect(jsonPath("$.mitteilungen.length()").value(3))
                .andExpect(jsonPath("$.textMax").value(LadenMitteilung.TEXT_MAX));
    }

    @Test
    void loeschen_verschwindetSofort() throws Exception {
        Shop a = laden("Löschen");
        String id = anlegen("Weg damit", "INFO", null, in(Duration.ofDays(1)), null);
        mockMvc.perform(admin(delete(ADMIN + "/" + id))).andExpect(status().isOk());
        mockMvc.perform(get(LADEN).header("Authorization", token(a)))
                .andExpect(jsonPath("$.mitteilungen.length()").value(0));
        mockMvc.perform(admin(delete(ADMIN + "/" + id))).andExpect(status().isNotFound());
    }

    @Test
    void textKommtUnveraendertZurueck_auchMitHtml() throws Exception {
        Shop a = laden("Html");
        String boese = "<img src=x onerror=alert(1)> & <b>fett</b>";
        anlegen(boese, "INFO", null, in(Duration.ofDays(1)), null);
        mockMvc.perform(get(LADEN).header("Authorization", token(a)))
                .andExpect(jsonPath("$.mitteilungen[0].text").value(boese));
    }

    @Test
    void ungueltigeEingaben_400_unbekannterLaden_404() throws Exception {
        Instant morgen = in(Duration.ofDays(1));
        String[] falsch = {
                json("   ", "INFO", null, morgen, null),                              // leer
                json("x".repeat(LadenMitteilung.TEXT_MAX + 1), "INFO", null, morgen, null),
                json("Text", "QUATSCH", null, morgen, null),                         // unbekannte Art
                json("Text", "INFO", null, null, null),                              // ohne Ende
                json("Text", "INFO", morgen, morgen.minusSeconds(60), null),          // Ende vor Beginn
                json("Text", "INFO", Instant.now().minus(Duration.ofDays(2)),
                        Instant.now().minus(Duration.ofDays(1)), null),               // schon vorbei
        };
        for (String body : falsch) {
            mockMvc.perform(admin(post(ADMIN)).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").exists());
        }
        mockMvc.perform(admin(post(ADMIN)).contentType(MediaType.APPLICATION_JSON)
                        .content(json("Text", "INFO", null, morgen, "SHOP-GIBTSNICHT")))
                .andExpect(status().isNotFound());
        assertThat(mitteilungen.count()).isZero();
    }

    @Test
    void nurDerAdminSchreibt() throws Exception {
        Shop a = laden("Kein Admin");
        String body = json("Ich bin ein Laden", "INFO", null, in(Duration.ofDays(1)), null);
        mockMvc.perform(post(ADMIN).header("Authorization", token(a))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        for (String rolle : new String[]{"SHOP", "FILIALE", "STAFF", "API"}) {
            mockMvc.perform(post(ADMIN).with(user("x").roles(rolle))
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
            mockMvc.perform(get(ADMIN).with(user("x").roles(rolle))).andExpect(status().isForbidden());
        }
        mockMvc.perform(post(ADMIN).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());

        String id = anlegen("Echt", "INFO", null, in(Duration.ofDays(1)), null);
        mockMvc.perform(delete(ADMIN + "/" + id).header("Authorization", token(a))).andExpect(status().isForbidden());
        assertThat(mitteilungen.count()).isEqualTo(1);
    }

    @Test
    void aboSchluessel_kommtNichtAnDieMitteilungen() throws Exception {
        // Der API-Schluessel der Abo-Automatik (Rolle ABO) oeffnet nur
        // "Abo verlaengern" und die Abo-Liste - nicht den Rest des Admin-Bereichs.
        String body = json("Vom Abo-Skript", "INFO", null, in(Duration.ofDays(1)), null);
        mockMvc.perform(post(ADMIN).with(user("abo").roles("ABO"))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mockMvc.perform(get(ADMIN).with(user("abo").roles("ABO"))).andExpect(status().isForbidden());
        mockMvc.perform(delete(ADMIN + "/LM-x").with(user("abo").roles("ABO"))).andExpect(status().isForbidden());
        assertThat(mitteilungen.count()).isZero();
    }

    @Test
    void kaputteZeitangabe_400() throws Exception {
        for (String bis : new String[]{"\"morgen\"", "\"2026-12-10T22:00\"", "\"2026-13-40T99:00:00Z\"", "12"}) {
            mockMvc.perform(admin(post(ADMIN)).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"text\":\"Text\",\"art\":\"INFO\",\"bis\":" + bis + "}"))
                    .andExpect(status().isBadRequest());
        }
        assertThat(mitteilungen.count()).isZero();
    }

    @Test
    void lesenNurMitLadenLogin() throws Exception {
        mockMvc.perform(get(LADEN)).andExpect(status().isForbidden());
        mockMvc.perform(get(LADEN).with(user("g").roles("STAFF"))).andExpect(status().isForbidden());
    }

    @Test
    void gesperrterLaden_siehtSieTrotzdem() throws Exception {
        Shop s = laden("Gesperrt");
        s.setTestBis(Instant.now().minus(Duration.ofDays(60)));
        s = shops.save(s);
        anlegen("Wartung heute Nacht", "WARTUNG", null, in(Duration.ofDays(1)), null);
        mockMvc.perform(get(LADEN).header("Authorization", token(s)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mitteilungen.length()").value(1));
    }

    @Test
    void filiale_siehtGlobaleUndDieIhresLadens_nichtDieEinesFremden() throws Exception {
        Shop eigene = kette("Eigene Kette");
        Shop fremde = laden("Fremder Laden");
        String alle = anlegen("Wartung für alle", "WARTUNG", null, in(Duration.ofDays(2)), null);
        String meine = anlegen("Nur für die Kette", "INFO", null, in(Duration.ofDays(1)), eigene.getId());
        String fremd = anlegen("Nur für den Fremden", "INFO", null, in(Duration.ofDays(1)), fremde.getId());

        mockMvc.perform(get(FILIALE).header("Authorization", filialToken(eigene)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mitteilungen.length()").value(2))
                .andExpect(jsonPath("$.mitteilungen[*].id", hasItem(alle)))
                .andExpect(jsonPath("$.mitteilungen[*].id", hasItem(meine)))
                .andExpect(jsonPath("$.mitteilungen[*].id", not(hasItem(fremd))))
                // Wem sie gilt, geht auch die Filiale nichts an.
                .andExpect(jsonPath("$.mitteilungen[0].shopId").doesNotExist())
                .andExpect(jsonPath("$.mitteilungen[0].shopName").doesNotExist())
                .andExpect(jsonPath("$.mitteilungen[0].text").exists())
                .andExpect(jsonPath("$.mitteilungen[0].sichtbarBis").exists());
    }

    @Test
    void filiale_gesperrterLaden_siehtSieTrotzdem() throws Exception {
        Shop k = kette("Gesperrte Kette");
        k.setTestBis(Instant.now().minus(Duration.ofDays(60)));
        k = shops.save(k);
        anlegen("Wartung heute Nacht", "WARTUNG", null, in(Duration.ofDays(1)), null);
        mockMvc.perform(get(FILIALE).header("Authorization", filialToken(k)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mitteilungen.length()").value(1));
    }

    @Test
    void filialMitteilungen_nurMitFilialLogin() throws Exception {
        anlegen("Wartung", "WARTUNG", null, in(Duration.ofDays(1)), null);
        // Ohne Login.
        mockMvc.perform(get(FILIALE)).andExpect(status().isForbidden());
        // Der Inhaber hat seinen eigenen Endpunkt; /api/filiale/** ist laut
        // SecurityConfig nur ROLE_FILIALE (siehe UnterkontoAbschottungTest).
        mockMvc.perform(get(FILIALE).header("Authorization", token(laden("Inhaber"))))
                .andExpect(status().isForbidden());
        for (String rolle : new String[]{"SHOP", "STAFF", "API", "ABO", "ADMIN"}) {
            mockMvc.perform(get(FILIALE).with(user("x").roles(rolle))).andExpect(status().isForbidden());
        }
        // Umgekehrt kommt das Filial-Login nicht an den Laden-Endpunkt.
        mockMvc.perform(get(LADEN).header("Authorization", filialToken(kette("Kette"))))
                .andExpect(status().isForbidden());
    }
}
