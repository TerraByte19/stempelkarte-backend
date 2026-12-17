package com.example.stemplekarte.security;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.service.AnzeigeStempelMeldung;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Rolle ANZEIGE durch die ECHTE Filterkette: das Scan-Display kommt an seine
 * vier GET-Pfade, an alles andere kommt es nicht heran - auch nicht an die
 * Staff-Pfade, die ein Mitarbeiter-Zugang oeffnet. Umgekehrt oeffnet ein
 * Mitarbeiter-Zugang die Anzeige-Pfade nicht.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:anzeigezugangtest;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class AnzeigeZugangTest {

    private static final String QR = "{\"qrPayload\":\"{\\\"cid\\\":\\\"CUST-X\\\",\\\"cardId\\\":\\\"CARD-X\\\"}\"";

    @Autowired private MockMvc mvc;
    @Autowired private ShopRepository shops;
    @Autowired private StaffTokenRepository tokens;
    @Autowired private CardRepository cardRepo;
    @Autowired private AnzeigeStempelMeldung meldung;

    private String anzeige;
    private String mitarbeiter;
    private Shop shop;

    @BeforeEach
    void aufbau() {
        shop = shops.save(Shop.create(UUID.randomUUID() + "@laden.test", "HASH", "Anzeige-Laden", 5));
        anzeige = tokens.save(StaffToken.create(shop, "Display", "ANZEIGE")).getToken();
        mitarbeiter = tokens.save(StaffToken.create(shop, "Kasse")).getToken();
    }

    @Test
    void anzeige_einstellungenSagenDieRolle() throws Exception {
        mvc.perform(get("/api/scan/einstellungen").header("X-Staff-Token", anzeige))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rolle").value("ANZEIGE"))
                .andExpect(jsonPath("$.kiosk").value(false));
    }

    @Test
    void anzeige_kommtAnDieAnzeigePfade() throws Exception {
        int st = mvc.perform(get("/api/anzeige/karten").header("X-Staff-Token", anzeige))
                .andReturn().getResponse().getStatus();
        assertThat(st).isNotIn(401, 403);
    }

    @Test
    void anzeige_kartenMitDesign_ohneSonstigeDaten() throws Exception {
        Card k = Card.create(shop, "Kaffeekarte", "", 10, "1 Kaffee gratis");
        k.updateColors("#5B3A29", "#FFFFFF", null);
        k.setLogoUrl("https://bilder.test/logo.png");
        cardRepo.save(k);

        mvc.perform(get("/api/anzeige/karten").header("X-Staff-Token", anzeige))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(k.getId()))
                .andExpect(jsonPath("$[0].name").value("Kaffeekarte"))
                .andExpect(jsonPath("$[0].farbe").value("#5B3A29"))
                .andExpect(jsonPath("$[0].textFarbe").value("#FFFFFF"))
                .andExpect(jsonPath("$[0].logoUrl").value("https://bilder.test/logo.png"))
                .andExpect(jsonPath("$[0].kuerzel").value("A"))
                .andExpect(jsonPath("$[0].ladenName").value("Anzeige-Laden"))
                .andExpect(jsonPath("$[0].stempel").value(10))
                .andExpect(jsonPath("$[0].praemie").value("1 Kaffee gratis"))
                .andExpect(jsonPath("$[0].nfcToken").doesNotExist())
                .andExpect(jsonPath("$[0].shop").doesNotExist());
    }

    @Test
    void mitarbeiter_kommtNichtAnDieAnzeigePfade() throws Exception {
        mvc.perform(get("/api/anzeige/karten").header("X-Staff-Token", mitarbeiter))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/anzeige/code").param("cardId", "CARD-X").header("X-Staff-Token", mitarbeiter))
                .andExpect(status().isForbidden());
    }

    @Test
    void stempel_nurDasEigeneDisplaySiehtDenLetztenScan() throws Exception {
        meldung.merken(shop.getId(), StaffToken.kennung(anzeige), "CARD-Z", 5, 8, false, Instant.now());

        mvc.perform(get("/api/anzeige/stempel").param("karte", "CARD-Z").header("X-Staff-Token", anzeige))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stempel").value(5))
                .andExpect(jsonPath("$.von").value(8))
                .andExpect(jsonPath("$.voll").value(false))
                .andExpect(jsonPath("$.nr").isNumber())
                .andExpect(jsonPath("$.alterMs").isNumber())
                .andExpect(jsonPath("$.customerId").doesNotExist())
                .andExpect(jsonPath("$.name").doesNotExist());

        // Zweites Display desselben Ladens und Display eines anderen Ladens: nichts.
        String zweites = tokens.save(StaffToken.create(shop, "Display 2", "ANZEIGE")).getToken();
        Shop anderer = shops.save(Shop.create(UUID.randomUUID() + "@laden.test", "HASH", "Anderer Laden", 5));
        String fremdes = tokens.save(StaffToken.create(anderer, "Display", "ANZEIGE")).getToken();
        mvc.perform(get("/api/anzeige/stempel").param("karte", "CARD-Z").header("X-Staff-Token", zweites))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/anzeige/stempel").param("karte", "CARD-Z").header("X-Staff-Token", fremdes))
                .andExpect(status().isNoContent());
    }

    @Test
    void stempel_andereRollenKommenNichtRan() throws Exception {
        String tablet = tokens.save(StaffToken.create(shop, "Tablet", "KIOSK")).getToken();
        for (String t : new String[]{mitarbeiter, tablet}) {
            mvc.perform(get("/api/anzeige/stempel").param("karte", "CARD-Z").header("X-Staff-Token", t))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/anzeige/stempel").param("karte", "CARD-Z")).andExpect(status().isForbidden());
    }

    @Test
    void ohneToken_keineAnzeigePfade() throws Exception {
        mvc.perform(get("/api/anzeige/karten")).andExpect(status().isForbidden());
    }

    @Test
    void anzeige_darfNichtStempeln() throws Exception {
        mvc.perform(post("/api/scan").header("X-Staff-Token", anzeige)
                        .contentType(MediaType.APPLICATION_JSON).content(QR + ",\"count\":1}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void anzeige_darfKeinenQrAufloesen() throws Exception {
        mvc.perform(post("/api/scan/state").header("X-Staff-Token", anzeige)
                        .contentType(MediaType.APPLICATION_JSON).content(QR + "}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void anzeige_darfNichtEinloesenAufladenOderZuruecksetzen() throws Exception {
        mvc.perform(post("/api/points/redeem").header("X-Staff-Token", anzeige)
                        .contentType(MediaType.APPLICATION_JSON).content(QR + ",\"rewardId\":\"RW-X\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/scan/willkommen").header("X-Staff-Token", anzeige)
                        .contentType(MediaType.APPLICATION_JSON).content(QR + "}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/scan/aufladen").header("X-Staff-Token", anzeige)
                        .contentType(MediaType.APPLICATION_JSON).content(QR + "}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/scan/reset").header("X-Staff-Token", anzeige)
                        .contentType(MediaType.APPLICATION_JSON).content(QR + "}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void anzeige_darfKeinePunkteBuchen() throws Exception {
        mvc.perform(post("/api/points/earn").header("X-Staff-Token", anzeige)
                        .contentType(MediaType.APPLICATION_JSON).content(QR + ",\"amountCents\":1000}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void anzeige_darfKeineMessungMelden() throws Exception {
        mvc.perform(post("/api/scan/messung").header("X-Staff-Token", anzeige)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    /** Gegenprobe: dieselben Anfragen mit Mitarbeiter-Zugang kommen am Token vorbei. */
    @Test
    void gegenprobe_mitarbeiterIstAngemeldet() throws Exception {
        for (String pfad : new String[]{"/api/scan/state", "/api/scan/willkommen", "/api/scan/aufladen"}) {
            int st = mvc.perform(post(pfad).header("X-Staff-Token", mitarbeiter)
                            .contentType(MediaType.APPLICATION_JSON).content(QR + "}"))
                    .andReturn().getResponse().getStatus();
            assertThat(st).as(pfad).isNotEqualTo(401);
        }
    }

    @Test
    void selbstScanAdresseIstOeffentlich() throws Exception {
        int st = mvc.perform(get("/s/irgendwas")).andReturn().getResponse().getStatus();
        assertThat(st).isNotEqualTo(403);
    }

    @Test
    void selbstScan_kleinUndGrossErreichbar() throws Exception {
        // Kurzer Code: die Adresse steht ganz in Grossbuchstaben (/S/...).
        for (String pfad : new String[]{"/s/ABCDEFGHIJKLMNOPQRSTUVWXYZ234", "/S/ABCDEFGHIJKLMNOPQRSTUVWXYZ234"}) {
            mvc.perform(get(pfad))
                    .andExpect(status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                            .content().contentTypeCompatibleWith(MediaType.TEXT_HTML));
        }
    }
}
