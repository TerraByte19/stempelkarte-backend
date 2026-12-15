package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopOrt;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.ShopOrtRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Admin-Panel: je Laden steht, ob, wann und welcher AGB-Fassung er zugestimmt
 * hat (auch im Archiv). Nur der Admin sieht die Liste.
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:adminagb;DB_CLOSE_DELAY=-1",
        "stempelkarte.google.service-account-path=",
        "stempelkarte.agb.pflicht=true",
        "stempelkarte.agb.version=2027-07",
        "stempelkarte.avv.version=2027-07-avv"
})
@AutoConfigureMockMvc
class AdminAgbStandTest {

    private static final Instant WANN = Instant.parse("2027-01-05T10:00:00Z");

    @Autowired private MockMvc mockMvc;
    @Autowired private ShopRepository shops;
    @Autowired private ShopOrtRepository orte;
    @Autowired private JwtService jwt;

    private Shop laden(String fassung) {
        Shop s = Shop.create("agb-" + UUID.randomUUID() + "@test.invalid", "hash", "AGB-Test", 3);
        if (fassung != null) s.agbAkzeptieren(fassung, s.getEmail(), WANN);
        return shops.save(s);
    }

    /** Feld aus dem AGB-Stand genau dieses Ladens in der Liste. */
    private static String feld(Shop s, String name) {
        return "$[?(@.id=='" + s.getId() + "')].agb." + name;
    }

    @Test
    void liste_zeigtZugestimmt_alteFassung_undNochNicht() throws Exception {
        Shop aktuell = laden("2027-07");
        Shop alt = laden("2027-01");
        Shop offen = laden(null);

        mockMvc.perform(get("/api/admin/shops").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath(feld(aktuell, "akzeptiert"), contains(true)))
                .andExpect(jsonPath(feld(aktuell, "akzeptierteVersion"), contains("2027-07")))
                .andExpect(jsonPath(feld(aktuell, "akzeptiertAm"), contains("2027-01-05T10:00:00Z")))
                .andExpect(jsonPath(feld(alt, "akzeptiert"), contains(false)))
                .andExpect(jsonPath(feld(alt, "akzeptierteVersion"), contains("2027-01")))
                .andExpect(jsonPath(feld(alt, "version"), contains("2027-07")))
                .andExpect(jsonPath(feld(offen, "pflicht"), contains(true)))
                .andExpect(jsonPath(feld(offen, "akzeptiert"), contains(false)))
                .andExpect(jsonPath(feld(offen, "akzeptierteVersion"), contains(nullValue())))
                .andExpect(jsonPath(feld(offen, "akzeptiertAm"), contains(nullValue())));
    }

    @Test
    void archivierterLaden_zeigtDenStandImArchiv() throws Exception {
        Shop s = laden("2027-07");
        mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/archiv").with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"archiviert\":true}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/admin/shops/archiviert").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath(feld(s, "akzeptierteVersion"), contains("2027-07")));
    }

    /** Filialen sind Orte am selben Laden: eine Zeile, eine Zustimmung (Hauptkonto). */
    @Test
    void kette_hatEineZustimmungAmHauptkonto() throws Exception {
        Shop kette = laden(null);
        kette.setTarif(Tarif.KETTE);
        kette = shops.save(kette);
        orte.save(ShopOrt.createOhneStandort(kette, "Filiale Nord"));
        orte.save(ShopOrt.createOhneStandort(kette, "Filiale Sued"));

        mockMvc.perform(post("/api/shop/agb")
                        .header("Authorization", "Bearer " + jwt.generateToken(kette.getId(), kette.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":\"2027-07\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/admin/shops").with(user("admin").roles("ADMIN")))
                .andExpect(jsonPath("$[?(@.id=='" + kette.getId() + "')]", hasSize(1)))
                .andExpect(jsonPath(feld(kette, "akzeptiert"), contains(true)));
    }

    @Test
    void nurDerAdmin_siehtDieListe() throws Exception {
        Shop s = laden("2027-07");
        String inhaber = "Bearer " + jwt.generateToken(s.getId(), s.getEmail());
        String support = "Bearer " + jwt.generateSupportToken(s.getId());
        for (String pfad : new String[]{"/api/admin/shops", "/api/admin/shops/archiviert"}) {
            mockMvc.perform(get(pfad)).andExpect(status().isForbidden());
            mockMvc.perform(get(pfad).header("Authorization", inhaber)).andExpect(status().isForbidden());
            mockMvc.perform(get(pfad).header("Authorization", support)).andExpect(status().isForbidden());
            for (String rolle : new String[]{"SHOP", "FILIALE", "STAFF", "API", "ABO"}) {
                mockMvc.perform(get(pfad).with(user("x").roles(rolle))).andExpect(status().isForbidden());
            }
        }
        // Oeffentlich steht nur Schalter und Fassung, nie die Zustimmung eines Ladens.
        mockMvc.perform(get("/api/public/agb"))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("akzeptiert"))));
    }
}
