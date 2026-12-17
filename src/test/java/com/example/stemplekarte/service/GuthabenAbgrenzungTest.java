package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.security.ApiKeyFilter;
import com.example.stemplekarte.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Die Guthabenkarte gegen den Rest der Anwendung. Haelt fest: kein
 * Stempelweg nimmt sie an und keiner legt sie an (nur ein Gutschein tut
 * das); Seiten, die jede Karte zeigen, stuerzen bei ihr nicht ab; ein Laden
 * mit offenem Kundengeld wird nur von Hand und nur mit genau dem
 * bestaetigten Betrag geloescht; loescht der Kunde sich, bleiben die
 * Buchungen des Ladens ohne ihn stehen.
 */
class GuthabenAbgrenzungTest extends GuthabenTestBasis {

    @Autowired private CustomerService kunden;
    @Autowired private KioskService kiosk;
    @Autowired private PointsService punkte;
    @Autowired private PaketService pakete;
    @Autowired private FilialKorrekturService filialKorrektur;
    @Autowired private KundenService kundenliste;
    @Autowired private LadenLoeschung loeschung;
    @Autowired private LadenLoeschService loeschDienst;
    @Autowired private ApiKeyService apiKeys;
    @Autowired private StaffTokenRepository staff;
    @Autowired private PasswordEncoder passwoerter;
    @Autowired private JwtService jwt;
    @Autowired private MockMvc mvc;

    private String inhaber(Shop s) { return "Bearer " + jwt.generateToken(s.getId(), s.getEmail()); }

    // ── Kein Stempelweg ─────────────────────────────────────────────────

    @Test
    void keinStempelwegNimmtDieGuthabenkarteAn() {
        Shop s = laden("Stempel");
        karte(s);
        CustomerCard cc = kunde(s, 1000);
        jdbc.update("update customers set name = 'Geheimname' where id = ?", cc.getCustomer().getId());
        QrPayload qr = new QrPayload(cc.getCustomer().getId(), cc.getCard().getId());
        // Der Zahlcode und beide alten Formen: keine davon stempelt.
        for (String code : List.of(qr(cc), alteFormen(cc).get(0), alteFormen(cc).get(1))) {
            for (Runnable r : List.<Runnable>of(
                    () -> kunden.processScan(code, s, 1),
                    () -> kunden.resetCard(code, s),
                    () -> kunden.willkommenEinloesen(code, s),
                    () -> punkte.state(code, s),
                    () -> punkte.earn(code, s, 1000, "Kasse"),
                    () -> punkte.redeem(code, s, "RW-X", "Kasse"),
                    () -> punkte.correct(code, s, null, 100L, "Kasse"),
                    () -> punkte.undo(code, s, "PT-X", "Kasse"),
                    () -> filialKorrektur.karte(s, code),
                    () -> pakete.aufladen(code, s, "Kasse"))) {
                assertThatThrownBy(r::run).isInstanceOf(IllegalArgumentException.class)
                        .hasMessageNotContaining("Geheimname").hasMessageNotContaining("10,00");
            }
            assertThatThrownBy(() -> kiosk.stempeln(s, code, Instant.now(), "Tablet", null))
                    .isInstanceOf(KioskService.Ablehnung.class)
                    .hasMessage(com.example.stemplekarte.i18n.Texts.t("de", "kiosk.not_stamp"));
        }
        for (Runnable r : List.<Runnable>of(
                () -> kunden.stempelnPerNfc(qr, s, 1, "NFC", null),
                () -> pakete.aufladen(s, cc.getId()),
                () -> kundenliste.korrigiereStempel(s, cc.getId(), 5),
                () -> kundenliste.korrigierePaket(s, cc.getId(), 5))) {
            assertThatThrownBy(r::run).isInstanceOf(IllegalArgumentException.class);
        }

        assertThat(customerCards.findById(cc.getId()).orElseThrow().getStamps()).isZero();
        stimmt(cc, 1000);
    }

    @Test
    void schnittstelleStempeltUndBuchtNicht() throws Exception {
        Shop s = laden("API");
        s.setApiFreigeschaltet(true);
        shops.save(s);
        karte(s);
        CustomerCard cc = kunde(s, 1000);
        String key = apiKeys.anlegen(s.getId(), "Kasse").key();
        String ids = "\"customerId\":\"" + cc.getCustomer().getId() + "\",\"cardId\":\"" + cc.getCard().getId() + "\"";
        mvc.perform(post("/api/v1/stamps").header(ApiKeyFilter.HEADER, key).contentType(MediaType.APPLICATION_JSON)
                .content("{" + ids + "}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/points").header(ApiKeyFilter.HEADER, key).contentType(MediaType.APPLICATION_JSON)
                .content("{" + ids + ",\"amountCents\":500}")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/customers/" + cc.getCustomer().getId()).header(ApiKeyFilter.HEADER, key))
                .andExpect(status().isOk());
        stimmt(cc, 1000);
    }

    @Test
    void niemandKannSichFuerDieGuthabenkarteAnmelden() throws Exception {
        Shop s = laden("Anmelden");
        s.updateAnmeldungOhneMail(true);
        shops.save(s);
        Card card = karte(s);
        CustomerCard anderer = stempelkunde(s);
        long vorher = customers.count();
        for (Runnable r : List.<Runnable>of(
                () -> kunden.registerOhneMail(card.getId(), "de"),
                () -> kunden.registerForCardBestaetigt("Neu", "neu-" + key() + "@test.de", card.getId(), false, null, null, "de"))) {
            assertThatThrownBy(r::run).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> kunden.getOrCreateCustomerCard(anderer.getCustomer().getId(), card.getId()))
                .isInstanceOf(java.util.NoSuchElementException.class);
        assertThat(customers.count()).isEqualTo(vorher);
        // Ein erfundener QR-Code mit echter Karten-ID legt auch nichts an.
        String erfunden = "{\"cid\":\"" + anderer.getCustomer().getId() + "\",\"cardId\":\"" + card.getId() + "\"}";
        assertThatThrownBy(() -> guthaben.aufladen(erfunden, 100, key(), kasse(s)))
                .isInstanceOfAny(IllegalArgumentException.class, java.util.NoSuchElementException.class);
        assertThat(guthaben.uebersicht(s).karten()).isZero();
        mvc.perform(post("/api/shop/cards/" + card.getId() + "/nfc/neu").header("Authorization", inhaber(s)))
                .andExpect(status().is4xxClientError());
    }

    /** Die Listen des Ladens zeigen sie wie jede Karte (Inhalt: andere Tests). */
    @Test
    void listenDesLadens_zeigenSieMitStand() throws Exception {
        Shop s = laden("Anzeigen");
        karte(s);
        CustomerCard cc = kunde(s, 1234);
        for (String pfad : new String[]{"/api/shop/cards", "/api/shop/kunden", "/api/shop/me"}) {
            mvc.perform(get(pfad).header("Authorization", inhaber(s))).andExpect(status().isOk());
        }
        assertThat(kundenliste.suche(s, "", 0, 20).items()).singleElement()
                .satisfies(k -> assertThat(k.standCents()).isEqualTo(1234));
    }

    // ── Loeschen ────────────────────────────────────────────────────────

    @Test
    void ladenMitOffenemGuthaben_nurMitGenauBestaetigtemBetrag() throws Exception {
        Shop s = laden("Weg");
        karte(s);
        CustomerCard cc = kunde(s, 1500);
        gutscheine.ausstellen(500, "Kim Muster", key(), kasse(s));
        assertThatThrownBy(() -> loeschung.loesche(s.getId())).isInstanceOf(GuthabenOffen.class);
        assertThatThrownBy(() -> loeschung.loesche(s.getId(), 1500L)).isInstanceOf(GuthabenOffen.class);
        String admin = "Bearer " + jwt.generateAdminToken();
        mvc.perform(delete("/api/admin/shops/" + s.getId()).header("Authorization", admin))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("GUTHABEN_OFFEN"))
                .andExpect(jsonPath("$.offenCents").value(2000));
        stimmt(cc, 1500);
        assertThat(shops.existsById(s.getId())).isTrue();

        mvc.perform(delete("/api/admin/shops/" + s.getId()).param("guthabenCents", "2000").header("Authorization", admin))
                .andExpect(status().isOk());
        assertThat(shops.existsById(s.getId())).isFalse();
        assertThat(guthaben.offenCents(s.getId())).isZero();
        for (String tabelle : new String[]{"guthaben_konten", "guthaben_buchungen", "gutscheine"}) {
            assertThat(jdbc.queryForObject("select count(*) from " + tabelle + " where shop_id = ?", Long.class, s.getId()))
                    .as(tabelle).isZero();
        }
    }

    @Test
    void inhaberLoeschtKonto_mussDenBetragBestaetigen() throws Exception {
        Shop s = Shop.create("konto-" + key() + "@test.invalid", passwoerter.encode("richtig-geheim-1"), "Konto", 3);
        s.setGuthabenAktiv(true);
        shops.save(s);
        karte(s);
        CustomerCard cc = kunde(s, 1500);
        String ohne = "{\"bestaetigung\":\"LOESCHEN\",\"passwort\":\"richtig-geheim-1\"}";
        mvc.perform(post("/api/shop/konto/loeschen").header("Authorization", inhaber(s))
                        .contentType(MediaType.APPLICATION_JSON).content(ohne))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.offenCents").value(1500));
        assertThat(shops.findById(s.getId()).orElseThrow().getLoeschungBeantragtAm()).isNull();
        mvc.perform(post("/api/shop/konto/loeschen").header("Authorization", inhaber(s))
                        .contentType(MediaType.APPLICATION_JSON).content(ohne.replace("}", ",\"guthabenCents\":1500}")))
                .andExpect(status().isOk());
        Shop danach = shops.findById(s.getId()).orElseThrow();
        assertThat(danach.getLoeschungBeantragtAm()).isNotNull();
        // Kein neues Geld mehr, aber der Kunde kommt an seins.
        assertThatThrownBy(() -> aufladen(danach, cc, 100)).isInstanceOf(TarifPruefung.TestVorbei.class);
        abbuchen(danach, cc, 100);
        // Endgueltig loescht die Nacht ihn trotzdem nicht.
        assertThat(loeschDienst.automatikSchutz(danach)).contains("offenes Guthaben");
        assertThat(loeschung.loeschenWennFaellig(s.getId(), Instant.now().plusSeconds(60), loeschDienst::automatikSchutz)).isNull();
        assertThat(shops.existsById(s.getId())).isTrue();
    }

    /** Ein versehentlich verkaufter Gutschein haelt den Laden nicht mehr fest. */
    @Test
    void nurStornierteGutscheine_ladenLaesstSichLoeschen() {
        Shop s = laden("Storniert");
        karte(s);
        var g = gutscheine.ausstellen(500, "Kim Muster", key(), kasse(s));
        assertThat(loeschDienst.automatikSchutz(s)).contains("offenes Guthaben");
        gutscheine.stornierenLaden(g.id(), s);
        assertThat(loeschDienst.automatikSchutz(s)).isNull();
        loeschung.loesche(s.getId());
        assertThat(shops.existsById(s.getId())).isFalse();
    }

    @Test
    void kundeLoeschtSich_kontoWeg_buchungenBleibenOhneIhn() {
        Shop s = laden("Vergessen");
        karte(s);
        CustomerCard cc = kunde(s, 1500), bleibt = kunde(s, 700);
        abbuchen(s, cc, 200);
        String kunde = cc.getCustomer().getId(), code = qr(cc);
        kunden.deleteCustomerData(kunde);
        assertThat(konten.existsById(cc.getId())).isFalse();
        assertThat(customers.existsById(kunde)).isFalse();
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(700);
        assertThat(guthaben.buchungen(s, 0).totalItems()).isEqualTo(3);
        String zeilen = jdbc.queryForList("select * from guthaben_buchungen where shop_id = ?", s.getId()).toString();
        assertThat(zeilen).doesNotContain(kunde);
        assertThatThrownBy(() -> guthaben.abbuchen(code, 100, key(), kasse(s))).isInstanceOf(java.util.NoSuchElementException.class);
        stimmt(bleibt, 700);
    }

    /** Der Admin loescht einen Kunden: wie beim Laden nur mit genau dem offenen Betrag, und sonst gar nichts. */
    @Test
    void adminLoeschtKundenMitGuthaben_nurMitGenauBestaetigtemBetrag() throws Exception {
        Shop s = laden("Kunde loeschen");
        karte(s);
        CustomerCard cc = kunde(s, 1500), ohne = stempelkunde(s);
        String pfad = "/api/admin/customers/" + cc.getCustomer().getId(), admin = "Bearer " + jwt.generateAdminToken();
        for (String falsch : new String[]{"", "?guthabenCents=0", "?guthabenCents=1499", "?guthabenCents=1501"}) {
            mvc.perform(delete(pfad + falsch).header("Authorization", admin)).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("GUTHABEN_OFFEN")).andExpect(jsonPath("$.offenCents").value(1500));
        }
        stimmt(cc, 1500);
        mvc.perform(delete(pfad + "?guthabenCents=1500").header("Authorization", admin)).andExpect(status().isOk());
        assertThat(customers.existsById(cc.getCustomer().getId())).isFalse();
        assertThat(konten.existsById(cc.getId())).isFalse();
        // Ohne Guthaben wie bisher, ohne Rueckfrage.
        mvc.perform(delete("/api/admin/customers/" + ohne.getCustomer().getId()).header("Authorization", admin))
                .andExpect(status().isOk());
        assertThat(customers.existsById(ohne.getCustomer().getId())).isFalse();
    }

    /** Waehrend der Admin loescht, laedt jemand auf: entweder zaehlt der Betrag davor, oder es wird neu gefragt. */
    @Test
    void adminLoeschtKunden_gegenAufladen() throws Exception {
        Shop s = laden("Kunde Wettlauf");
        karte(s);
        for (int i = 0; i < 8; i++) {
            CustomerCard cc = kunde(s, 500);
            String kunde = cc.getCustomer().getId(), code = qr(cc);
            List<java.util.concurrent.Callable<?>> auf = List.of(() -> {
                kunden.deleteCustomerData(kunde, 500L);
                return "weg";
            }, () -> guthaben.aufladen(code, 700, key(), kasse(s)));
            List<Object> e = gleichzeitig(auf);
            assertThat(fehler(e)).as(e.toString()).isEqualTo(1);
            if (customers.existsById(kunde)) {
                assertThat(e.get(0)).isInstanceOf(GuthabenOffen.class);
                stimmt(cc, 1200);
            } else {
                assertThat(e.get(1)).isInstanceOf(java.util.NoSuchElementException.class);
                assertThat(konten.existsById(cc.getId())).isFalse();
            }
        }
    }

    // ── Export ──────────────────────────────────────────────────────────

    @Test
    void export_buchungenUndGutscheine_ohneGeheimesUndPrivates() throws Exception {
        Shop s = laden("Export");
        karte(s);
        var g = gutscheine.ausstellen(2500, "Kim Muster", key(), kasse(s));
        var v = gutscheine.verschenken(token(g.url()), "Oma Geheim", "Streng privat");
        gutscheine.einloesen(token(v.geschenkUrl()), null);
        CustomerCard cc = karteVon(g.id());
        abbuchen(s, cc, 1250);
        gutscheine.stornierenLaden(gutscheine.ausstellen(700, "Kim Muster", key(), kasse(s)).id(), s);
        Map<String, String> zip = new LinkedHashMap<>();
        byte[] bytes = mvc.perform(get("/api/shop/daten/export").header("Authorization", inhaber(s)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                zip.put(e.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        assertThat(zip.get("guthaben_konten.csv")).contains(";12,5;");
        assertThat(zip.get("guthaben_buchungen.csv")).contains(";GUTSCHEIN;25;25;").contains(";ABBUCHUNG;-12,5;12,5;");
        assertThat(zip.get("gutscheine.csv")).contains(";25;EINGELOEST;").contains(";7;STORNIERT;").contains(";Dashboard");
        String alles = String.join("\n", zip.values());
        assertThat(alles).doesNotContain("Oma Geheim").doesNotContain("Streng privat")
                .doesNotContain(cc.getId()).doesNotContain(g.id())
                .doesNotContain(gutscheinRepo.findById(g.id()).orElseThrow().getVerwaltungsHash());
    }
}
