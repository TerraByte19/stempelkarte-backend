package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.BetreiberHinweis;
import com.example.stemplekarte.model.GeoVorfall;
import com.example.stemplekarte.model.ScannerMessung;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopOrt;
import com.example.stemplekarte.model.Stimme;
import com.example.stemplekarte.repository.BetreiberHinweisRepository;
import com.example.stemplekarte.repository.GeoVorfallRepository;
import com.example.stemplekarte.repository.ScannerMessungRepository;
import com.example.stemplekarte.repository.ShopOrtRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StimmeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Archiv im Admin-Panel: ein archivierter Laden verschwindet aus allen Listen
 * und Zahlen des Admin-Panels (Laeden, Statistik, Zahlungs-Hinweise,
 * Technik, Stimmen, Filial-Anfragen) und steht nur unter /shops/archiviert.
 *
 * Und er wirkt NUR dort: am Laden selbst (aktiv, Zahlung, Abo-Liste der
 * Automatik) aendert sich nichts. Zurueckholen stellt alles wieder her, auch
 * den Ordner - deshalb ein eigenes Feld statt eines Ordners "Archiv".
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:archivtest;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class AdminArchivTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ShopRepository shops;
    @Autowired private BetreiberHinweisRepository hinweise;
    @Autowired private GeoVorfallRepository geo;
    @Autowired private ScannerMessungRepository messungen;
    @Autowired private StimmeRepository stimmen;
    @Autowired private ShopOrtRepository orte;

    private Shop aktiv;
    private Shop alt;

    @BeforeEach
    void aufbau() {
        hinweise.deleteAll();
        geo.deleteAll();
        messungen.deleteAll();
        stimmen.deleteAll();
        // Laeden und Orte bleiben: DataInitializer legt beim Start welche an,
        // an denen Scanner-Tokens haengen. Deshalb unten nur nach IDs gefragt.

        aktiv = Shop.create("aktiv-" + java.util.UUID.randomUUID() + "@archiv.test", "hash", "Café Aktiv", 3);
        aktiv = shops.save(aktiv);
        alt = Shop.create("alt-" + java.util.UUID.randomUUID() + "@archiv.test", "hash", "Bäckerei Alt", 3);
        alt.setAdminOrdner("Intern");
        alt.setPaidUntil(LocalDate.of(2027, 1, 31));
        alt = shops.save(alt);
    }

    private static MockHttpServletRequestBuilder admin(MockHttpServletRequestBuilder r) {
        return r.with(user("admin").roles("ADMIN"));
    }

    private void archiviere(Shop s, boolean ja) throws Exception {
        mockMvc.perform(admin(post("/api/admin/shops/" + s.getId() + "/archiv"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"archiviert\":" + ja + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.archiviert").value(ja));
    }

    @Test
    void archivieren_ausDerListe_insArchiv_undZurueck() throws Exception {
        archiviere(alt, true);

        mockMvc.perform(admin(get("/api/admin/shops")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(aktiv.getId())))
                .andExpect(jsonPath("$[*].id", not(hasItem(alt.getId()))));
        mockMvc.perform(admin(get("/api/admin/shops/archiviert")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(alt.getId()))
                .andExpect(jsonPath("$[0].name").value("Bäckerei Alt"))
                .andExpect(jsonPath("$[0].archiviertAm").isNotEmpty())
                // Der Loeschen-Dialog braucht dieselben Felder wie in der normalen Liste.
                .andExpect(jsonPath("$[0].customerCount").value(0))
                .andExpect(jsonPath("$[0].zahlungStatus").exists());

        archiviere(alt, false);

        mockMvc.perform(admin(get("/api/admin/shops")))
                .andExpect(jsonPath("$[*].id", hasItem(alt.getId())));
        mockMvc.perform(admin(get("/api/admin/shops/archiviert")))
                .andExpect(jsonPath("$[*].id", not(hasItem(alt.getId()))));
        // Der Ordner ueberlebt das Archiv.
        assertThat(shops.findById(alt.getId()).orElseThrow().getAdminOrdner()).isEqualTo("Intern");
    }

    @Test
    void archivieren_aendertAmLadenNichts() throws Exception {
        archiviere(alt, true);

        Shop s = shops.findById(alt.getId()).orElseThrow();
        assertThat(s.isArchiviert()).isTrue();
        assertThat(s.isActive()).isTrue();
        assertThat(s.getPaidUntil()).isEqualTo(LocalDate.of(2027, 1, 31));
        assertThat(s.getTestBis()).isEqualTo(alt.getTestBis());
        // Die Automatik (Zahlungseingang) sieht den Laden weiter.
        mockMvc.perform(admin(get("/api/admin/shops/subscriptions")))
                .andExpect(jsonPath("$[*].id", hasItem(alt.getId())));
    }

    @Test
    void nochmalArchivieren_behaeltDasErsteDatum() throws Exception {
        archiviere(alt, true);
        Instant erstes = shops.findById(alt.getId()).orElseThrow().getArchiviertAm();
        archiviere(alt, true);
        assertThat(shops.findById(alt.getId()).orElseThrow().getArchiviertAm()).isEqualTo(erstes);
    }

    @Test
    void unbekannterLaden_404_undNurMitAdminLogin() throws Exception {
        mockMvc.perform(admin(post("/api/admin/shops/gibts-nicht/archiv"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"archiviert\":true}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/admin/shops/" + alt.getId() + "/archiv")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"archiviert\":true}"))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(get("/api/admin/shops/archiviert"))
                .andExpect(status().is4xxClientError());
        assertThat(shops.findById(alt.getId()).orElseThrow().isArchiviert()).isFalse();
    }

    @Test
    void statistik_zaehltArchivierteNichtMit() throws Exception {
        String vorher = mockMvc.perform(admin(get("/api/admin/stats")))
                .andReturn().getResponse().getContentAsString();
        int gesamt = com.jayway.jsonpath.JsonPath.read(vorher, "$.totalShops");
        int aktive = com.jayway.jsonpath.JsonPath.read(vorher, "$.activeShops");
        archiviere(alt, true);
        mockMvc.perform(admin(get("/api/admin/stats")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalShops").value(gesamt - 1))
                .andExpect(jsonPath("$.activeShops").value(aktive - 1))
                .andExpect(jsonPath("$.perShop[*].shopId", not(hasItem(alt.getId()))));
    }

    @Test
    void zahlungsHinweise_ohneArchivierte_auchBeiUngelesen() throws Exception {
        hinweise.save(BetreiberHinweis.create("FEHLGESCHLAGEN", aktiv.getId(), aktiv.getName(), "A", "Text"));
        BetreiberHinweis weg = hinweise.save(
                BetreiberHinweis.create("FEHLGESCHLAGEN", alt.getId(), alt.getName(), "B", "Text"));
        // Ohne Laden oder zu einem geloeschten Laden: bleibt sichtbar.
        hinweise.save(BetreiberHinweis.create("BEENDET", "SHOP-geloescht", "Weg", "C", "Text"));
        archiviere(alt, true);

        mockMvc.perform(admin(get("/api/admin/hinweise")))
                .andExpect(jsonPath("$.ungelesen").value(2))
                .andExpect(jsonPath("$.hinweise.length()").value(2))
                .andExpect(jsonPath("$.hinweise[*].shopId", not(hasItem(alt.getId()))));

        // "Alle gelesen" betrifft nur, was der Betreiber sieht.
        mockMvc.perform(admin(post("/api/admin/hinweise/gelesen")))
                .andExpect(jsonPath("$.markiert").value(2))
                .andExpect(jsonPath("$.ungelesen").value(0));
        assertThat(hinweise.findById(weg.getId()).orElseThrow().isGelesen()).isFalse();

        archiviere(alt, false);
        mockMvc.perform(admin(get("/api/admin/hinweise")))
                .andExpect(jsonPath("$.ungelesen").value(1))
                .andExpect(jsonPath("$.hinweise.length()").value(3));
    }

    @Test
    void technik_scanner_ohneArchivierte() throws Exception {
        geo.save(GeoVorfall.create(alt.getId(), "C2", "K2", "Kasse", GeoVorfall.Art.WEIT_WEG, 52.5, 13.4, 900L));
        Instant jetzt = Instant.now();
        messungen.save(ScannerMessung.create(alt.getId(), "Kasse", "ios", "iPhone", "zxing", 300, 200, "alt", jetzt)
                .mitLage("hoch", 720, 1280, false));
        archiviere(alt, true);

        // Abgelehnte Scans gibt es nicht mehr. Ein altes Panel bekommt eine leere
        // Liste statt eines Fehlers, auch solange die alten Eintraege noch da sind.
        mockMvc.perform(admin(get("/api/admin/geo-vorfaelle")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(admin(get("/api/admin/scanner-messung")))
                .andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(admin(get("/api/admin/scanner-lage")))
                .andExpect(jsonPath("$.length()").value(0));

        archiviere(alt, false);
        mockMvc.perform(admin(get("/api/admin/scanner-messung")))
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void stimmenUndFilialAnfragen_ohneArchivierte() throws Exception {
        stimmen.save(Stimme.create(alt, "Ein Zitat für die Website, ganz ehrlich.", null, "Berlin", Instant.now()));
        ShopOrt offen = ShopOrt.create(alt, "Filiale Süd", 52.4, 13.4);
        offen.setBestaetigt(false);
        orte.save(offen);

        mockMvc.perform(admin(get("/api/admin/stimmen")))
                .andExpect(jsonPath("$.length()").value(1));
        mockMvc.perform(admin(get("/api/admin/kette/anfragen")))
                .andExpect(jsonPath("$[*].shopId", hasItem(alt.getId())));

        archiviere(alt, true);

        mockMvc.perform(admin(get("/api/admin/stimmen")))
                .andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(admin(get("/api/admin/kette/anfragen")))
                .andExpect(jsonPath("$[*].shopId", not(hasItem(alt.getId()))));
    }

    /**
     * PUT /shops/order schreibt nur sort_order (Review 07.12.). Vorher lud der
     * Endpunkt alle Laeden und schrieb sie ganz zurueck - ein Archivieren
     * zwischen Laden und Speichern ging dabei verloren. Hier: der Laden ist
     * archiviert, das Panel schickt eine alte Liste mit ihm - archiviert bleibt
     * er, und nicht mitgeschickte Laeden behalten ihre Reihenfolge hinten dran.
     */
    @Test
    void reihenfolgeSchreibtNurDieSortierung() throws Exception {
        archiviere(alt, true);
        Instant archiviertAm = shops.findById(alt.getId()).orElseThrow().getArchiviertAm();

        mockMvc.perform(admin(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .put("/api/admin/shops/order"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"shopIds\":[\"" + alt.getId() + "\",\"" + aktiv.getId() + "\",\"gibt-es-nicht\"]}"))
                .andExpect(status().isOk());

        Shop a = shops.findById(alt.getId()).orElseThrow();
        Shop b = shops.findById(aktiv.getId()).orElseThrow();
        assertThat(a.getSortOrder()).isEqualTo(0);
        assertThat(b.getSortOrder()).isEqualTo(1);
        assertThat(a.getArchiviertAm()).isEqualTo(archiviertAm);
        assertThat(a.getAdminOrdner()).isEqualTo("Intern");
        assertThat(a.getPaidUntil()).isEqualTo(LocalDate.of(2027, 1, 31));
        // Alle anderen Laeden stehen dahinter.
        assertThat(shops.findAll()).filteredOn(s -> !s.getId().equals(alt.getId()) && !s.getId().equals(aktiv.getId()))
                .allMatch(s -> s.getSortOrder() >= 2);
    }
}
