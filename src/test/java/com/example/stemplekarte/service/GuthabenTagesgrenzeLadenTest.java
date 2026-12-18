package com.example.stemplekarte.service;

import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.GuthabenService.Kasse;
import com.example.stemplekarte.service.GuthabenTagesgrenze.Erreicht;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Tagesgrenze fuer neues Guthaben, die der Laden selbst festlegt (seit
 * 18.12.2026; die feste Grenze von 500/1500 Euro wurde am 17.12. entfernt).
 * Haelt fest: leer heisst unbegrenzt wie bisher; Aufladen und verkaufte
 * Gutscheine aller Geraete zaehlen zusammen, Abbuchen nie, Zurueckgenommenes
 * gibt frei; die Grenze greift genau an der Kante, auch wenn viele Kassen
 * gleichzeitig verkaufen; der Berliner Tag setzt zurueck; nur der Inhaber
 * stellt sie ein (nicht Support, Geraete oder Filial-Logins), und jede
 * Aenderung steht im Verlauf.
 */
class GuthabenTagesgrenzeLadenTest extends GuthabenTestBasis {

    private static final String PFAD = "/api/shop/guthaben/ladengrenze";

    @Autowired private MockMvc mvc;
    @Autowired private StaffTokenRepository staff;
    @Autowired private JwtService jwt;

    private Shop laden(String name, Long grenze) {
        Shop s = laden(name);
        karte(s);
        if (grenze != null) guthaben.tagesgrenzeSetzen(s, grenze);
        return shops.findById(s.getId()).orElseThrow();
    }

    private static Kasse an(Shop s, String geraet) { return new Kasse(s, geraet, null, null, false, "G-" + geraet); }

    /** Karte mit diesem Stand, an einem Tag ohne Grenze geholt: zaehlt nicht gegen heute. */
    private CustomerCard kundin(Shop s, long cents) {
        zeit("2027-02-27T10:00:00Z");
        var g = gutscheine.ausstellen(cents, "Kim Muster", key(), an(s, "Vortag"));
        gutscheine.fuerMich(token(g.url()), "de");
        return karteVon(g.id());
    }

    private static void zu(Callable<?> r, long rest) {
        assertThatThrownBy(r::call).isInstanceOfSatisfying(Erreicht.class, e -> {
            assertThat(e.getCode()).isEqualTo("TAGESGRENZE_LADEN");
            assertThat(e.getRestCents()).isEqualTo(rest);
            assertThat(e.getMessage()).contains("Heute gehen noch " + Geld.text(rest));
        });
    }

    private MockHttpServletResponse ruf(MockHttpServletRequestBuilder r, String body) throws Exception {
        MockHttpServletResponse a = mvc.perform(r.contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse();
        a.setCharacterEncoding(StandardCharsets.UTF_8.name());
        return a;
    }

    private MockHttpServletResponse inhaber(Shop s, MockHttpServletRequestBuilder r, String body) throws Exception {
        return ruf(r.header("Authorization", "Bearer " + jwt.generateToken(s.getId(), s.getEmail())), body);
    }

    private long grenze(Shop s) {
        Long g = shops.findById(s.getId()).orElseThrow().getGuthabenTagesgrenzeLadenCents();
        return g == null ? -1 : g;
    }

    // ── Leer = unbegrenzt ───────────────────────────────────────────────

    @Test
    void ohneGrenze_unbegrenztWieBisher() {
        Shop s = laden("Ohne Grenze", null);
        CustomerCard cc = kundin(s, 100);
        zeit("2027-03-01T10:00:00Z");
        assertThat(guthaben.uebersicht(s).ladenTagesgrenzeCents()).isNull();
        for (int i = 0; i < 12; i++) gutscheine.ausstellen(25_000, "Kim Muster", key(), an(s, "Kasse " + i));
        guthaben.aufladen(qr(cc), 24_900, key(), an(s, "Kasse"));
        assertThat(guthaben.uebersicht(s).heuteVerkauftCents()).isEqualTo(12 * 25_000 + 24_900);
    }

    @Test
    void grenzeLoeschen_dannWiederUnbegrenzt() {
        Shop s = laden("Loeschen", 1_000L);
        zeit("2027-03-01T10:00:00Z");
        gutscheine.ausstellen(1000, "Kim Muster", key(), an(s, "Kasse"));
        zu(() -> gutscheine.ausstellen(500, "Kim Muster", key(), an(s, "Kasse")), 0);
        assertThat(guthaben.tagesgrenzeSetzen(s, null).ladenTagesgrenzeCents()).isNull();
        gutscheine.ausstellen(25_000, "Kim Muster", key(), an(s, "Kasse"));
        gutscheine.ausstellen(25_000, "Kim Muster", key(), an(s, "Kasse"));
    }

    // ── Die Kante ───────────────────────────────────────────────────────

    @Test
    void genauAnDerKante_aufladenUndGutscheineZusammen_abbuchenNie() {
        Shop s = laden("Kante", 10_000L);
        CustomerCard cc = kundin(s, 2000);
        zeit("2027-03-01T10:00:00Z");
        guthaben.aufladen(qr(cc), 4000, key(), an(s, "Kasse A"));
        String kauf = key();
        gutscheine.ausstellen(5999, "Kim Muster", kauf, an(s, "Kasse B"));
        // Abbuchen ist nie begrenzt und gibt auch nichts frei.
        guthaben.abbuchen(qr(cc), 5000, key(), an(s, "Kasse A"));
        zu(() -> guthaben.aufladen(qr(cc), 2, key(), an(s, "Kasse A")), 1);
        zu(() -> gutscheine.ausstellen(500, "Kim Muster", key(), an(s, "Kasse C")), 1);
        guthaben.aufladen(qr(cc), 1, key(), an(s, "Kasse C"));
        assertThat(guthaben.uebersicht(s).heuteVerkauftCents()).isEqualTo(10_000);
        zu(() -> guthaben.aufladen(qr(cc), 1, key(), an(s, "Kasse A")), 0);
        // Derselbe Vorgang noch einmal ist kein neuer Verkauf.
        var nochmal = gutscheine.ausstellen(5999, "Kim Muster", kauf, an(s, "Kasse B"));
        assertThat(nochmal.betragCents()).isEqualTo(5999);
        stimmt(cc, 2000 + 4000 - 5000 + 1);
        // Einloesen zaehlt nicht noch einmal.
        gutscheine.fuerMich(token(nochmal.url()), "de");
        assertThat(stand(karteVon(nochmal.id()))).isEqualTo(5999);
        assertThat(guthaben.uebersicht(s).heuteVerkauftCents()).isEqualTo(10_000);
    }

    @Test
    void zurueckgenommenGibtFrei_aufladungUndGutschein() {
        Shop s = laden("Storno", 10_000L);
        CustomerCard cc = kundin(s, 2000);
        zeit("2027-03-01T10:00:00Z");
        Kasse k = an(s, "Kasse");
        var auf = guthaben.aufladen(qr(cc), 6000, key(), k);
        var g = gutscheine.ausstellen(4000, "Kim Muster", key(), k);
        zu(() -> gutscheine.ausstellen(100, "Kim Muster", key(), k), 0);
        guthaben.storno(qr(cc), auf.letzteBuchung().id(), key(), k);
        assertThat(guthaben.uebersicht(s).heuteVerkauftCents()).isEqualTo(4000);
        gutscheine.stornierenLaden(g.id(), s);
        assertThat(guthaben.uebersicht(s).heuteVerkauftCents()).isZero();
        gutscheine.ausstellen(10_000, "Kim Muster", key(), k);
    }

    /** Senken unter das schon Verkaufte: ab sofort geht nichts mehr, Verkauftes bleibt. */
    @Test
    void giltSofort_auchUnterDemSchonVerkauften() {
        Shop s = laden("Sofort", null);
        zeit("2027-03-01T10:00:00Z");
        gutscheine.ausstellen(8000, "Kim Muster", key(), an(s, "Kasse"));
        guthaben.tagesgrenzeSetzen(s, 5000L);
        zu(() -> gutscheine.ausstellen(100, "Kim Muster", key(), an(s, "Kasse")), 0);
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(8000);
    }

    // ── Wettlauf ────────────────────────────────────────────────────────

    @Test
    void gleichzeitigAnVielenKassen_nieDarueber() throws Exception {
        for (int runde = 0; runde < 4; runde++) {
            Shop s = laden("Gleichzeitig", 5_000L);
            CustomerCard a = kundin(s, 500), b = kundin(s, 500);
            zeit("2027-03-01T10:00:00Z");
            List<Callable<?>> auf = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                Kasse k = an(s, "Kasse " + i);
                auf.add(() -> gutscheine.ausstellen(1000, "Kim Muster", key(), k));
                auf.add(() -> guthaben.aufladen(qr(a), 1000, key(), k));
                auf.add(() -> guthaben.aufladen(qr(b), 1000, key(), k));
            }
            List<Object> e = gleichzeitig(auf);
            assertThat(fehler(e)).as("Runde %s", runde).isEqualTo(4);
            e.stream().filter(Exception.class::isInstance).forEach(x -> assertThat(x).isInstanceOf(Erreicht.class));
            assertThat(guthaben.uebersicht(s).heuteVerkauftCents()).isEqualTo(5_000);
        }
    }

    /** Grenze aendern und verkaufen im selben Moment: der Verkauf sieht entweder die alte oder die neue. */
    @Test
    void grenzeAendernWaehrendVerkauf_keinVerkaufMitHalberGrenze() throws Exception {
        for (int runde = 0; runde < 4; runde++) {
            Shop s = laden("Aendern", 10_000L);
            zeit("2027-03-01T10:00:00Z");
            List<Callable<?>> auf = new ArrayList<>();
            auf.add(() -> guthaben.tagesgrenzeSetzen(s, 2_000L));
            for (int i = 0; i < 6; i++) {
                Kasse k = an(s, "Kasse " + i);
                auf.add(() -> gutscheine.ausstellen(1000, "Kim Muster", key(), k));
            }
            gleichzeitig(auf);
            long verkauft = guthaben.uebersicht(s).heuteVerkauftCents();
            assertThat(verkauft).isBetween(2_000L, 6_000L);
            assertThat(grenze(s)).isEqualTo(2_000);
            zu(() -> gutscheine.ausstellen(100, "Kim Muster", key(), an(s, "Danach")), 0);
        }
    }

    // ── Tageswechsel ────────────────────────────────────────────────────

    /** Mitternacht in Berlin, nicht in UTC. */
    @Test
    void neuerTagInBerlin_setztZurueck() {
        Shop s = laden("Mitternacht", 5_000L);
        Kasse k = an(s, "Kasse");
        zeit("2027-01-15T22:59:00Z");
        gutscheine.ausstellen(5000, "Kim Muster", key(), k);
        zu(() -> gutscheine.ausstellen(500, "Kim Muster", key(), k), 0);
        zeit("2027-01-15T23:01:00Z");
        assertThat(guthaben.uebersicht(s).heuteVerkauftCents()).isZero();
        gutscheine.ausstellen(5000, "Kim Muster", key(), k);
        zu(() -> gutscheine.ausstellen(100, "Kim Muster", key(), k), 0);
    }

    // ── Einstellen ──────────────────────────────────────────────────────

    @Test
    void inhaberStelltEin_verlaufUndUebersicht() throws Exception {
        Shop s = laden("Einstellen", null);
        MockHttpServletResponse a = inhaber(s, put(PFAD), "{\"cents\":30000}");
        assertThat(a.getStatus()).isEqualTo(200);
        assertThat(a.getContentAsString()).contains("\"ladenTagesgrenzeCents\":30000", "\"heuteVerkauftCents\":0");
        // Felder der alten Grenze nicht: ein altes Dashboard zeigte sonst seinen Abschnitt je Geraet.
        assertThat(a.getContentAsString()).doesNotContain("\"tagesgrenzeCents\"", "\"tagesgrenzeLadenCents\"");
        assertThat(grenze(s)).isEqualTo(30_000);
        // Derselbe Wert noch einmal ist keine Aenderung.
        inhaber(s, put(PFAD), "{\"cents\":30000}");
        assertThat(inhaber(s, put(PFAD), "{\"cents\":null}").getContentAsString()).contains("\"ladenTagesgrenzeCents\":null");
        assertThat(grenze(s)).isEqualTo(-1);

        String verlauf = inhaber(s, get("/api/shop/guthaben/verlauf"), "").getContentAsString();
        assertThat(verlauf).contains("\"totalItems\":2", "\"art\":\"GRENZE_LADEN\"", "\"von\":\"Dashboard\"",
                "\"vorherCents\":null,\"nachherCents\":30000", "\"vorherCents\":30000,\"nachherCents\":null");
    }

    @Test
    void einstellen_nurGanzeCentImRahmen_feldPflicht() throws Exception {
        Shop s = laden("Pruefen", 20_000L);
        for (String falsch : List.of("{}", "{\"cents\":99}", "{\"cents\":10000001}", "{\"cents\":-1}",
                "{\"cents\":7000.5}", "{\"cents\":\"7000\"}", "{\"cents\":1e4}", "{\"ladenCents\":5000}")) {
            assertThat(inhaber(s, put(PFAD), falsch).getStatus()).as(falsch).isEqualTo(400);
        }
        assertThat(grenze(s)).isEqualTo(20_000);
        assertThat(inhaber(s, put(PFAD), "{\"cents\":100}").getStatus()).isEqualTo(200);
        assertThat(inhaber(s, put(PFAD), "{\"cents\":10000000}").getStatus()).isEqualTo(200);
        assertThat(grenze(s)).isEqualTo(10_000_000);
    }

    /** Support nur lesen (409, nicht 403), Geraete und Filial-Logins gar nicht. */
    @Test
    void nurDerInhaber() throws Exception {
        Shop s = laden("Nur Inhaber", 20_000L);
        MockHttpServletResponse support = ruf(put(PFAD).header("Authorization", "Bearer " + jwt.generateSupportToken(s.getId(), 0)),
                "{\"cents\":null}");
        assertThat(support.getStatus()).isEqualTo(409);
        for (String rolle : List.of(StaffToken.ROLLE_MITARBEITER, StaffToken.ROLLE_AUSHILFE, StaffToken.ROLLE_KIOSK)) {
            String token = staff.save(StaffToken.create(s, "Geraet " + rolle, rolle)).getToken();
            assertThat(ruf(put(PFAD).header("X-Staff-Token", token), "{\"cents\":null}").getStatus()).as(rolle).isIn(401, 403);
        }
        assertThat(ruf(put(PFAD).with(user("filiale").roles("FILIALE")), "{\"cents\":null}").getStatus()).isEqualTo(403);
        assertThat(ruf(put(PFAD), "{\"cents\":null}").getStatus()).isIn(401, 403);
        assertThat(grenze(s)).isEqualTo(20_000);
    }

    /** Ein frueher geladener Laden, der irgendwo gespeichert wird, schreibt die Grenze nicht zurueck. */
    @Test
    void alterStandDesLadens_ueberschreibtDieGrenzeNicht() {
        Shop s = laden("Alter Stand", null);
        Shop alt = shops.findById(s.getId()).orElseThrow();
        guthaben.tagesgrenzeSetzen(s, 4_000L);
        alt.setGuthabenAktiv(true);
        shops.save(alt);
        assertThat(grenze(s)).isEqualTo(4_000);
    }

    // ── Am Scanner ──────────────────────────────────────────────────────

    @Test
    void scanner_409MitCodeUndRest_meldetNichtAb() throws Exception {
        Shop s = laden("Scanner", 5_000L);
        String t = staff.save(StaffToken.create(s, "Kasse", StaffToken.ROLLE_MITARBEITER)).getToken();
        gutscheine.ausstellen(4000, "Kim Muster", key(), an(s, "Andere Kasse"));
        MockHttpServletResponse a = ruf(post("/api/guthaben/gutscheine").header("X-Staff-Token", t),
                "{\"amountCents\":2000,\"name\":\"Kim Muster\",\"idempotencyKey\":\"" + key() + "\"}");
        assertThat(a.getStatus()).isEqualTo(409);
        assertThat(a.getContentAsString()).contains("\"code\":\"TAGESGRENZE_LADEN\"", "\"restCents\":1000",
                "\"grenzeCents\":5000", "Heute gehen noch 10,00 €");
    }
}
