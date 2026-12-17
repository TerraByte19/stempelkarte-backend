package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.GuthabenTestBasis;
import com.example.stemplekarte.service.StandortPflicht;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Guthaben entsteht nur im Laden (GuthabenStandort), eine Tagesgrenze gibt es
 * nicht mehr. Durch die echte Filterkette, wie der Scanner es aufruft.
 */
class GuthabenStandortTest extends GuthabenTestBasis {

    /** Der Laden. */
    private static final String HIER = ",\"lat\":52.5200,\"lon\":13.4050";
    /** Rund 60 m weiter: noch im Laden. */
    private static final String NEBENAN = ",\"lat\":52.5205,\"lon\":13.4053";
    /** Koeln, rund 480 km. */
    private static final String WEIT = ",\"lat\":50.9380,\"lon\":6.9600";

    @Autowired private MockMvc mvc;
    @Autowired private StaffTokenRepository staff;
    @Autowired private JwtService jwt;

    private Shop laden;
    private String geraet;
    private CustomerCard cc;

    @BeforeEach
    void laden() {
        laden = laden("Im Laden");
        laden.setGeoBefreit(false);
        laden.updateLockScreen(null, 52.5200, 13.4050);
        laden = shops.save(laden);
        karte(laden);
        cc = kunde(laden, 1000);
        geraet = staff.save(StaffToken.create(laden, "Kasse", StaffToken.ROLLE_MITARBEITER)).getToken();
    }

    private ResultActions aufladen(CustomerCard k, long cents, String key, String ort) throws Exception {
        return ruf("/aufladen", "\"qrPayload\":\"" + qr(k) + "\",\"amountCents\":" + cents
                + ",\"idempotencyKey\":\"" + key + "\"" + ort);
    }

    private ResultActions verkaufen(long cents, String key, String ort) throws Exception {
        return ruf("/gutscheine", "\"amountCents\":" + cents + ",\"name\":\"Kim Muster\",\"idempotencyKey\":\"" + key
                + "\"" + ort);
    }

    private ResultActions ruf(String pfad, String felder) throws Exception {
        return mvc.perform(post("/api/guthaben" + pfad).header("X-Staff-Token", geraet)
                .contentType(MediaType.APPLICATION_JSON).content("{" + felder + "}"));
    }

    private long gutscheineVomLaden() {
        return gutscheinRepo.findAll().stream().filter(g -> g.getShopId().equals(laden.getId())).count();
    }

    @Test
    void weitWeg_wederAufladenNochVerkaufen() throws Exception {
        long vorher = gutscheineVomLaden();
        aufladen(cc, 500, key(), WEIT).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ZU_WEIT_WEG"))
                .andExpect(jsonPath("$.entfernungMeter").value(org.hamcrest.Matchers.greaterThan(400_000)));
        verkaufen(500, key(), WEIT).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ZU_WEIT_WEG"));
        stimmt(cc, 1000);
        assertThat(gutscheineVomLaden()).isEqualTo(vorher);
    }

    @Test
    void imLaden_aufladenUndVerkaufenGehen() throws Exception {
        aufladen(cc, 500, key(), NEBENAN).andExpect(status().isOk()).andExpect(jsonPath("$.standCents").value(1500))
                .andExpect(jsonPath("$.tagesRestCents").doesNotExist());
        verkaufen(500, key(), HIER).andExpect(status().isOk());
        stimmt(cc, 1500);
    }

    @Test
    void ohneStandort_abgelehnt() throws Exception {
        long vorher = gutscheineVomLaden();
        aufladen(cc, 500, key(), "").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("KEIN_STANDORT"));
        verkaufen(500, key(), "").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("KEIN_STANDORT"));
        stimmt(cc, 1000);
        assertThat(gutscheineVomLaden()).isEqualTo(vorher);
    }

    /** Demo- und Test-Konten: vom Admin befreit, wie beim Stempeln. */
    @Test
    void geoBefreit_ohneStandortOk() throws Exception {
        laden.setGeoBefreit(true);
        shops.save(laden);
        aufladen(cc, 500, key(), "").andExpect(status().isOk());
        verkaufen(500, key(), WEIT).andExpect(status().isOk());
        stimmt(cc, 1500);
    }

    @Test
    void ladenOhneStandort_gesperrtMitKlaremCode() throws Exception {
        Shop ohne = laden("Ohne Ort");
        karte(ohne);
        CustomerCard k = kunde(ohne, 1000);
        ohne.setGeoBefreit(false);
        shops.save(ohne);
        geraet = staff.save(StaffToken.create(ohne, "Kasse", StaffToken.ROLLE_MITARBEITER)).getToken();
        aufladen(k, 500, key(), HIER).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("KEIN_LADENSTANDORT"))
                .andExpect(jsonPath("$.error").value(StandortPflicht.sperrText()));
        verkaufen(500, key(), HIER).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("KEIN_LADENSTANDORT"));
        stimmt(k, 1000);
    }

    /** Nachsehen braucht keinen Ort, Abbuchen im Laden wie bisher. */
    @Test
    void nachsehenOhneStandort_abbuchenImLaden() throws Exception {
        ruf("/stand", "\"qrPayload\":\"" + qr(cc) + "\"").andExpect(status().isOk())
                .andExpect(jsonPath("$.standCents").value(1000));
        ruf("/abbuchen", "\"qrPayload\":\"" + qr(cc) + "\",\"amountCents\":300,\"idempotencyKey\":\"" + key() + "\""
                + HIER).andExpect(status().isOk());
        stimmt(cc, 700);
    }

    /** Abgelehnt heisst nichts gebucht: derselbe Schluessel geht danach im Laden, und nur einmal. */
    @Test
    void abgelehnt_derselbeSchluesselSpaeterImLaden_einmalGebucht() throws Exception {
        String key = key();
        aufladen(cc, 500, key, WEIT).andExpect(status().isForbidden());
        aufladen(cc, 500, key, HIER).andExpect(status().isOk()).andExpect(jsonPath("$.standCents").value(1500));
        aufladen(cc, 500, key, HIER).andExpect(status().isOk()).andExpect(jsonPath("$.standCents").value(1500));
        stimmt(cc, 1500);
    }

    /** Frueher war bei 500 Euro je Geraet und 1500 Euro je Laden am Tag Schluss. */
    @Test
    void keineTagesgrenze_5000EuroAnEinemTagAmSelbenGeraet() throws Exception {
        for (int i = 0; i < 20; i++) verkaufen(25_000, key(), HIER).andExpect(status().isOk());
        for (int i = 0; i < 3; i++) {
            CustomerCard k = kunde(laden, 100);
            aufladen(k, 24_900, key(), HIER).andExpect(status().isOk()).andExpect(jsonPath("$.standCents").value(25_000));
        }
    }

    /** Altes Dashboard: klare Absage statt 404, gespeichert wird nichts. */
    @Test
    void alterEndpunktDerTagesgrenze_410() throws Exception {
        mvc.perform(put("/api/shop/guthaben/tagesgrenze")
                        .header("Authorization", "Bearer " + jwt.generateToken(laden.getId(), laden.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"cents\":5000}"))
                .andExpect(status().isGone()).andExpect(jsonPath("$.code").value("TAGESGRENZE_ENTFALLEN"));
    }
}
