package com.example.stemplekarte.service;

import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.GuthabenKonto;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.security.JwtService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collections;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Karte verloren oder kopiert: der Inhaber ersetzt sie. Haelt fest: Geld,
 * Gueltigkeit, Nachricht und Verlauf ziehen um; alter QR-Code und alte Seite
 * sind sofort tot (die Wallet-Karte: GuthabenWalletFlussTest);
 * doppelt geschickt wird einmal ersetzt; und gegen eine Abbuchung im selben
 * Moment geht kein Cent verloren und keiner zweimal weg.
 */
class GuthabenErsatzTest extends GuthabenTestBasis {

    @Autowired private MockMvc mvc;
    @Autowired private GuthabenErsatz ersatz;
    @Autowired private CardEventHub live;
    @Autowired private StaffTokenRepository staff;
    @Autowired private JwtService jwt;
    @Autowired private LadenLoeschung loeschung;

    private int status(String pfad) throws Exception { return mvc.perform(get(pfad)).andReturn().getResponse().getStatus(); }

    @Test
    void geldUndVerlaufZiehenUm_altesIstTot() throws Exception {
        Shop s = laden("Ersetzen");
        karte(s);
        var g = gutscheine.ausstellen(5000, key(), kasse(s));
        var v = gutscheine.verschenken(token(g.url()), "Oma", "Alles Gute");
        gutscheine.einloesen(token(v.geschenkUrl()), "tr");
        CustomerCard alt = karteVon(g.id());
        var ab = abbuchen(s, alt, 1250);
        GuthabenKonto vorher = konten.findById(alt.getId()).orElseThrow();
        String alterCode = qr(alt), alteSeite = kartenseite(alt);

        var e = ersatz.ersetzen(s, alt.getId(), key());

        assertThat(e.customerCardId()).isNotEqualTo(alt.getId());
        assertThat(e.standCents()).isEqualTo(3750);
        assertThat(konten.existsById(alt.getId())).isFalse();
        assertThat(customerCards.existsById(alt.getId())).isFalse();
        CustomerCard neu = customerCards.findById(e.customerCardId()).orElseThrow();
        GuthabenKonto nachher = konten.findById(neu.getId()).orElseThrow();
        assertThat(e.url()).endsWith(kartenseite(neu)).endsWith(nachher.getSeitenCode());
        assertThat(nachher.getZahlCode()).isNotEqualTo(vorher.getZahlCode());
        assertThat(nachher.getSeitenCode()).isNotEqualTo(vorher.getSeitenCode());
        assertThat(neu.getAuthToken()).isNotEqualTo(alt.getAuthToken());
        assertThat(neu.getCustomer().getId()).isEqualTo(alt.getCustomer().getId());
        assertThat(neu.getCard().getId()).isEqualTo(alt.getCard().getId());

        stimmt(neu, 3750);
        assertThat(buchungenVon(neu)).hasSize(2);
        assertThat(buchungenVon(alt)).isEmpty();
        assertThat(guthaben.ansicht(neu.getId(), 5).orElseThrow()).satisfies(a -> {
            assertThat(a.nachricht()).isEqualTo("Alles Gute");
            assertThat(a.gueltigBis()).isEqualTo(vorher.getGueltigBis());
            assertThat(a.buchungen()).hasSize(2);
        });
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(3750);
        // Der Laden findet die Karte weiter ueber ihren Gutschein.
        assertThat(gutscheine.kartenlink(g.id(), s)).isEqualTo(e.url());

        assertThatThrownBy(() -> guthaben.abbuchen(alterCode, 100, key(), kasse(s))).isInstanceOf(NoSuchElementException.class);
        for (String rest : List.of("", "/stand", "/live", "/apple", "/google")) assertThat(status(alteSeite + rest)).isEqualTo(404);
        assertThat(status(kartenseite(neu))).isEqualTo(200);
        // Auch die letzte Buchung von vorher laesst sich noch zuruecknehmen.
        guthaben.storno(qr(neu), ab.letzteBuchung().id(), key(), kasse(s));
        stimmt(neu, 5000);
    }

    /**
     * Antwort ging verloren, dann wurde die Karte ersetzt: derselbe Schluessel
     * mit dem neuen Zahlcode ist derselbe Vorgang und bucht nicht zweimal.
     */
    @Test
    void offenerVorgang_nachDemErsetzenMitNeuemCode_einmalGebucht() {
        Shop s = laden("Offener Vorgang");
        karte(s);
        CustomerCard alt = kunde(s, 1000), andere = kunde(s, 1000);
        String auf = key(), ab = key(), offen = key(), alterCode = qr(alt);
        guthaben.aufladen(alterCode, 500, auf, kasse(s));
        guthaben.abbuchen(alterCode, 200, ab, kasse(s));
        CustomerCard neu = customerCards.findById(ersatz.ersetzen(s, alt.getId(), key()).customerCardId()).orElseThrow();

        guthaben.aufladen(qr(neu), 500, auf, kasse(s));
        guthaben.abbuchen(qr(neu), 200, ab, kasse(s));
        stimmt(neu, 1300);
        konflikt(() -> guthaben.abbuchen(qr(andere), 200, ab, kasse(s)));
        // Nie angekommen, mit dem alten Code 404: mit dem neuen Code geht derselbe Schluessel.
        assertThatThrownBy(() -> guthaben.abbuchen(alterCode, 300, offen, kasse(s))).isInstanceOf(NoSuchElementException.class);
        guthaben.abbuchen(qr(neu), 300, offen, kasse(s));
        stimmt(neu, 1000);
        assertThat(guthaben.verlauf(qr(neu), kasse(s)).buchungen()).extracting(b -> b.deltaCents())
                .containsExactly(-300L, -200L, 500L, 1000L);
    }

    @Test
    void offeneSeiteDerAltenKarte_wirdGetrennt() throws Exception {
        Shop s = laden("Offene Seite");
        karte(s);
        CustomerCard alt = kunde(s, 1000);
        var offen = mvc.perform(get(kartenseite(alt) + "/live")).andReturn();
        assertThat(offen.getRequest().isAsyncStarted()).isTrue();
        ersatz.ersetzen(s, alt.getId(), key());
        assertThat(((java.util.Map<?, ?>) ReflectionTestUtils.getField(live, "emitters")).containsKey(alt.getId())).isFalse();
    }

    @Test
    void doppeltGeschickt_einmalErsetzt_sonst409() {
        Shop s = laden("Doppelt");
        karte(s);
        CustomerCard alt = kunde(s, 1000), andere = kunde(s, 500);
        String k = key();
        var eins = ersatz.ersetzen(s, alt.getId(), k);
        assertThat(ersatz.ersetzen(s, alt.getId(), k)).isEqualTo(eins);
        konflikt(() -> ersatz.ersetzen(s, alt.getId(), key()));
        konflikt(() -> ersatz.ersetzen(s, andere.getId(), k));
        // Die neue Karte laesst sich wieder ersetzen; danach gibt es die Antwort von damals nicht mehr.
        var zwei = ersatz.ersetzen(s, eins.customerCardId(), key());
        assertThat(zwei.standCents()).isEqualTo(1000);
        konflikt(() -> ersatz.ersetzen(s, alt.getId(), k));
        stimmt(andere, 500);
        assertThat(jdbc.queryForObject("select count(*) from guthaben_ersetzungen where shop_id = ?", Long.class, s.getId()))
                .isEqualTo(2);
        for (String ohne : new String[]{null, "", "  "}) {
            assertThatThrownBy(() -> ersatz.ersetzen(s, andere.getId(), ohne)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    private static void konflikt(Callable<?> r) {
        assertThatThrownBy(r::call).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
    }

    @Test
    void nurDerInhaber_nurSeineGuthabenkarten() throws Exception {
        Shop s = laden("Inhaber"), fremd = laden("Fremd");
        karte(s);
        karte(fremd);
        CustomerCard cc = kunde(s, 1000), stempel = stempelkunde(s);
        for (String id : List.of(cc.getId(), "CC-GIBTSNICHT")) {
            assertThatThrownBy(() -> ersatz.ersetzen(fremd, id, key())).isInstanceOf(NoSuchElementException.class);
        }
        assertThatThrownBy(() -> ersatz.ersetzen(s, stempel.getId(), key())).isInstanceOf(NoSuchElementException.class);

        String pfad = "/api/shop/guthaben/karten/" + cc.getId() + "/ersetzen";
        String body = "{\"idempotencyKey\":\"" + key() + "\"}";
        for (String rolle : List.of(StaffToken.ROLLE_MITARBEITER, StaffToken.ROLLE_AUSHILFE, StaffToken.ROLLE_KIOSK)) {
            String g = staff.save(StaffToken.create(s, "G", rolle)).getToken();
            assertThat(mvc.perform(post(pfad).header("X-Staff-Token", g).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andReturn().getResponse().getStatus()).as(rolle).isIn(401, 403);
        }
        assertThat(mvc.perform(post(pfad).header("Authorization", "Bearer " + jwt.generateSupportToken(s.getId(), 0))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse().getStatus()).isEqualTo(409);
        assertThat(customerCards.existsById(cc.getId())).isTrue();

        MockHttpServletResponse ok = mvc.perform(post(pfad).header("Authorization", "Bearer " + jwt.generateToken(s.getId(), s.getEmail()))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
        assertThat(ok.getStatus()).isEqualTo(200);
        assertThat(ok.getHeader("Cache-Control")).contains("no-store");
        JsonNode j = new ObjectMapper().readTree(ok.getContentAsString());
        assertThat(j.fieldNames()).toIterable().containsExactly("url", "customerCardId", "standCents");
        assertThat(j.get("url").asText()).startsWith("http").contains("/g/karte/");
    }

    @Test
    void auchMitAusgeschaltetemVerkauf_undNachAblauf() {
        Shop s = laden("Ausgeschaltet");
        karte(s);
        CustomerCard cc = kunde(s, 1000);
        s.setGuthabenAktiv(false);
        Shop aus = shops.save(s);
        zeit((java.time.LocalDate.now().getYear() + 4) + "-01-05T10:00:00Z");
        assertThat(ersatz.ersetzen(aus, cc.getId(), key()).standCents()).isEqualTo(1000);
    }

    // ── Gleichzeitig ────────────────────────────────────────────────────

    @Test
    void gegenAbbuchen_keinCentVerlorenUndKeinerDoppelt() throws Exception {
        int vorher = 0, nachher = 0;
        for (int i = 0; i < 12; i++) {
            Shop s = laden("Wettlauf " + i);
            karte(s);
            CustomerCard cc = kunde(s, 1000);
            String code = qr(cc);
            int warten = i;
            List<Callable<?>> auf = List.of(() -> {
                Thread.sleep(warten);
                return ersatz.ersetzen(s, cc.getId(), key());
            }, () -> guthaben.abbuchen(code, 400, key(), kasse(s)));
            List<Object> e = gleichzeitig(auf);
            assertThat(e.get(0)).isInstanceOf(GuthabenErsatz.Ersetzt.class);
            String neu = ((GuthabenErsatz.Ersetzt) e.get(0)).customerCardId();
            boolean abgebucht = !(e.get(1) instanceof Exception);
            if (!abgebucht) assertThat(e.get(1)).isInstanceOf(NoSuchElementException.class);
            stimmt(customerCards.findById(neu).orElseThrow(), abgebucht ? 600 : 1000);
            if (abgebucht) vorher++;
            else nachher++;
        }
        assertThat(vorher + nachher).isEqualTo(12);
    }

    @Test
    void zweimalGleichzeitig_eineNeueKarte() throws Exception {
        Shop s = laden("Zweimal");
        karte(s);
        CustomerCard verschieden = kunde(s, 1000), gleich = kunde(s, 700);
        List<Object> e = gleichzeitig(Collections.nCopies(4, () -> ersatz.ersetzen(s, verschieden.getId(), key())));
        assertThat(fehler(e)).isEqualTo(3);
        e.stream().filter(Exception.class::isInstance).forEach(x -> konflikt(() -> { throw (Exception) x; }));
        String k = key();
        List<Object> f = gleichzeitig(Collections.nCopies(4, () -> ersatz.ersetzen(s, gleich.getId(), k)));
        assertThat(f.stream().distinct().toList()).singleElement().isInstanceOf(GuthabenErsatz.Ersetzt.class);
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(1700);
        assertThat(konten.countByShopId(s.getId())).isEqualTo(2);
    }

    /** Der Kunde wiederholt das Einloesen, weil die Antwort verloren ging: nach dem Ersetzen hilft ihm das nicht mehr. */
    @Test
    void einloesenWiederholen_gibtDieNeueAdresseNichtHeraus() {
        Shop s = laden("Wiederholung");
        karte(s);
        var g = gutscheine.ausstellen(1000, key(), kasse(s));
        String schluessel = java.util.UUID.randomUUID() + "" + java.util.UUID.randomUUID();
        var w = new GutscheinService.Wiederholung(schluessel.substring(0, 43), 1);
        var erste = gutscheine.fuerMich(token(g.url()), "de", w);
        assertThat(gutscheine.fuerMich(token(g.url()), "de", new GutscheinService.Wiederholung(w.schluessel(), 2))).isEqualTo(erste);
        ersatz.ersetzen(s, karteVon(g.id()).getId(), key());
        assertThatThrownBy(() -> gutscheine.fuerMich(token(g.url()), "de", new GutscheinService.Wiederholung(w.schluessel(), 3)))
                .isInstanceOf(GutscheinService.Vorbei.class);
    }

    @Test
    void ladenLoeschen_nimmtDasProtokollMit() {
        Shop s = laden("Loeschen");
        karte(s);
        CustomerCard cc = kunde(s, 1000);
        ersatz.ersetzen(s, cc.getId(), key());
        loeschung.loesche(s.getId(), 1000L);
        assertThat(jdbc.queryForObject("select count(*) from guthaben_ersetzungen where shop_id = ?", Long.class, s.getId())).isZero();
    }
}
