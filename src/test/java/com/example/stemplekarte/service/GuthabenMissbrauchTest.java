package com.example.stemplekarte.service;

import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.GutscheinStatus;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.repository.WebhookEreignisRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.GuthabenService.Kasse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Gegenproben zum Angriffstest: was ein Mitarbeiter mit einem Geraet nicht
 * darf und was der Inhaber davon sieht. Haelt fest: einen verschenkten
 * Gutschein stellt nur der Inhaber neu aus, auch nicht ueber den alten
 * Vorgangs-Schluessel; jeder neue Code und jeder Kartenlink steht mit Geraet
 * und Zeitpunkt im Verlauf; und nichts davon nennt einen Code oder den Text
 * des Kunden.
 */
class GuthabenMissbrauchTest extends GuthabenTestBasis {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired private MockMvc mvc;
    @Autowired private StaffTokenRepository staff;
    @Autowired private JwtService jwt;
    @Autowired private WebhookEreignisRepository webhooks;
    @Autowired private GuthabenErsatz ersatz;
    @Autowired private GuthabenVerlauf verlauf;

    private String geraet(Shop s, String name) { return staff.save(StaffToken.create(s, name, StaffToken.ROLLE_MITARBEITER)).getToken(); }

    private MockHttpServletResponse ruf(MockHttpServletRequestBuilder r) throws Exception {
        MockHttpServletResponse a = mvc.perform(r.contentType(MediaType.APPLICATION_JSON)).andReturn().getResponse();
        a.setCharacterEncoding(StandardCharsets.UTF_8.name());
        return a;
    }

    private JsonNode inhaber(Shop s, String pfad) throws Exception {
        return JSON.readTree(ruf(get("/api/shop/guthaben" + pfad).header("Authorization",
                "Bearer " + jwt.generateToken(s.getId(), s.getEmail()))).getContentAsString());
    }

    private static void nurInhaber(Runnable r) { assertThatThrownBy(r::run).isInstanceOf(NurInhaber.class); }

    @Test
    void verschenkterGutschein_amGeraetNichtNeuAuszustellen_geschenkBleibtHeil() throws Exception {
        Shop s = laden("Diebstahl");
        karte(s);
        String kasse = geraet(s, "Kasse 1"), vorgang = key();
        String verkauf = "{\"amountCents\":10000,\"name\":\"Kim Muster\",\"idempotencyKey\":\"" + vorgang + "\"}";
        JsonNode g = JSON.readTree(ruf(post("/api/guthaben/gutscheine").header("X-Staff-Token", kasse).content(verkauf)).getContentAsString());
        String id = g.get("id").asText();
        var v = gutscheine.verschenken(token(g.get("url").asText()), "Oma", "Alles Gute");

        MockHttpServletResponse a = ruf(post("/api/guthaben/gutscheine/" + id + "/neuer-code").header("X-Staff-Token", kasse));
        assertThat(a.getStatus()).isEqualTo(409);
        assertThat(a.getContentAsString()).contains("\"code\":\"NUR_INHABER\"", "Inhaber im Dashboard").doesNotContain("/g/");
        assertThat(ruf(post("/api/guthaben/gutscheine").header("X-Staff-Token", kasse).content(verkauf)).getStatus()).isEqualTo(409);
        gutscheine.sperren(token(v.verwaltungsUrl()));
        nurInhaber(() -> gutscheine.neuerCode(id, kasse(s)));
        assertThat(verlauf.seite(s, 0).items()).isEmpty();

        var link = gutscheine.neuerLink(token(v.verwaltungsUrl()));
        gutscheine.einloesen(token(link.geschenkUrl()), null);
        stimmt(karteVon(id), 10000);
    }

    /** Wieder OFFEN heisst nicht wieder frei: der Gutschein gehoert weiter dem, der ihn verschenkt hat. */
    @Test
    void vomInhaberNeuAusgestellt_amGeraetTrotzdemZu() {
        Shop s = laden("Zurueck am Tresen");
        karte(s);
        String vorgang = key();
        var g = gutscheine.ausstellen(2500, "Kim Muster", vorgang, kasse(s));
        gutscheine.verschenken(token(g.url()), "Oma", null);
        var neu = gutscheine.neuerCodeLaden(g.id(), s);
        nurInhaber(() -> gutscheine.neuerCode(g.id(), kasse(s)));
        nurInhaber(() -> gutscheine.ausstellen(2500, "Kim Muster", vorgang, kasse(s)));
        gutscheine.fuerMich(token(neu.url()), null);
        stimmt(karteVon(g.id()), 2500);
    }

    /**
     * Offener Gutschein: neuer Code nur am Geraet, das ihn verkauft hat, und
     * nur 30 Minuten lang. Sonst koennte ein anderes Geraet oder ein spaeterer
     * Griff zum Scanner den alten Code toeten und den bezahlten Gutschein an
     * sich ziehen. Der Verkauf mit demselben Vorgangs-Schluessel noch einmal
     * ist auch ein neuer Code und folgt derselben Regel.
     */
    @Test
    void offenerGutschein_nurVerkaufsgeraet_nur30Minuten_auchUeberDenVorgangsSchluessel() {
        Shop s = laden("Frist");
        karte(s);
        String vorgang = key();
        Kasse andere = new Kasse(s, "Kasse 2", null, null, false, "GERAET-KASSE2");
        Kasse umbenannt = new Kasse(s, "Theke neu", null, null, false, kasse(s).geraet());
        zeit("2027-01-10T10:00:00Z");
        var g = gutscheine.ausstellen(2500, "Kim Muster", vorgang, kasse(s));
        zeit("2027-01-10T10:05:00Z");
        nurInhaber(() -> gutscheine.neuerCode(g.id(), andere));
        nurInhaber(() -> gutscheine.ausstellen(2500, "Kim Muster", vorgang, andere));
        assertThatThrownBy(() -> gutscheine.neuerCode(g.id(), andere)).hasMessage(GutscheinService.NUR_VERKAUFSGERAET);
        gutscheine.neuerCode(g.id(), umbenannt);
        gutscheine.ausstellen(2500, "Kim Muster", vorgang, kasse(s));
        zeit("2027-01-10T10:30:00Z");
        gutscheine.neuerCode(g.id(), kasse(s));
        zeit("2027-01-10T10:30:01Z");
        nurInhaber(() -> gutscheine.neuerCode(g.id(), kasse(s)));
        nurInhaber(() -> gutscheine.ausstellen(2500, "Kim Muster", vorgang, kasse(s)));
        assertThat(gutscheine.neuerCodeLaden(g.id(), s).id()).isEqualTo(g.id());
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(2500);
        assertThat(gutscheinRepo.findAll().stream().filter(x -> x.getShopId().equals(s.getId()))).hasSize(1);
    }

    /** Alte Gutscheine ohne gespeichertes Geraet: am Scanner nie, nur der Inhaber. */
    @Test
    void gutscheinOhneGeraet_nurInhaber() {
        Shop s = laden("Ohne Geraet");
        karte(s);
        var g = gutscheine.ausstellen(2500, "Kim Muster", key(), kasse(s));
        jdbc.update("update gutscheine set geraet = null where id = ?", g.id());
        nurInhaber(() -> gutscheine.neuerCode(g.id(), kasse(s)));
        assertThat(gutscheine.neuerCodeLaden(g.id(), s).id()).isEqualTo(g.id());
    }

    /** Ueber HTTP: anderes Geraet 409 NUR_INHABER, dasselbe Geraet mit neuem Schluessel darf. */
    @Test
    void neuerCode_ueberHttp_nurVerkaufsgeraet_auchMitNeuemSchluessel() throws Exception {
        Shop s = laden("Zwei Kassen");
        karte(s);
        StaffToken eins = staff.save(StaffToken.create(s, "Kasse 1", StaffToken.ROLLE_MITARBEITER));
        String zwei = geraet(s, "Kasse 2"), vorgang = key();
        String verkauf = "{\"amountCents\":2500,\"name\":\"Kim Muster\",\"idempotencyKey\":\"" + vorgang + "\"}";
        String id = JSON.readTree(ruf(post("/api/guthaben/gutscheine").header("X-Staff-Token", eins.getToken())
                .content(verkauf)).getContentAsString()).get("id").asText();

        for (MockHttpServletResponse a : java.util.List.of(
                ruf(post("/api/guthaben/gutscheine/" + id + "/neuer-code").header("X-Staff-Token", zwei)),
                ruf(post("/api/guthaben/gutscheine").header("X-Staff-Token", zwei).content(verkauf)))) {
            assertThat(a.getStatus()).isEqualTo(409);
            assertThat(a.getContentAsString()).contains("\"code\":\"NUR_INHABER\"", "Inhaber im Dashboard").doesNotContain("/g/");
        }
        String neu = staff.save(eins.mitNeuemSchluessel()).getToken();
        staff.delete(eins);
        MockHttpServletResponse ok = ruf(post("/api/guthaben/gutscheine/" + id + "/neuer-code").header("X-Staff-Token", neu));
        assertThat(ok.getStatus()).isEqualTo(200);
        assertThat(ok.getContentAsString()).contains("/g/");
    }

    @Test
    void neuerCode_stehtMitGeraetImVerlauf_undVerschenktAmBleibt() throws Exception {
        Shop s = laden("Verlauf");
        s.setApiFreigeschaltet(true);
        s.webhookSetzen("https://hook.test.invalid/x", "geheim");
        s = shops.save(s);
        Shop laden = s;
        karte(s);
        String vorgang = key();
        var g = gutscheine.ausstellen(2500, "Kim Muster", vorgang, kasse(s));
        var zwei = gutscheine.neuerCode(g.id(), kasse(s));
        var drei = gutscheine.ausstellen(2500, "Kim Muster", vorgang, kasse(s));
        var v = gutscheine.verschenken(token(drei.url()), "Geheime Oma", "Streng privat");
        gutscheine.sperren(token(v.verwaltungsUrl()));
        var vier = gutscheine.neuerCodeLaden(g.id(), s);

        assertThat(gutscheinRepo.findById(g.id()).orElseThrow()).satisfies(z -> {
            assertThat(z.getStatus()).isEqualTo(GutscheinStatus.OFFEN);
            assertThat(z.getVerschenktAm()).isNotNull();
            assertThat(z.getGesperrtAm()).isNotNull();
            assertThat(z.getVonName()).isNull();
            assertThat(z.getNachricht()).isNull();
        });
        gutscheine.fuerMich(token(vier.url()), null);
        JsonNode zeile = inhaber(s, "/gutscheine").at("/items/0"), neu = zeile.get("neuausstellungen");
        assertThat(zeile.get("status").asText()).isEqualTo("EINGELOEST");
        assertThat(zeile.get("verschenktAm").isNull()).isFalse();
        assertThat(neu).hasSize(3);
        assertThat(neu.at("/0/von").asText()).isEqualTo("Kasse 1");
        assertThat(neu.at("/0/statusVorher").asText()).isEqualTo("OFFEN");
        assertThat(neu.at("/2/von").asText()).isEqualTo("Dashboard");
        assertThat(neu.at("/2/statusVorher").asText()).isEqualTo("GESPERRT");
        assertThat(neu.at("/2/verschenktAm").isNull()).isFalse();

        JsonNode liste = inhaber(s, "/verlauf");
        assertThat(liste.get("totalItems").asInt()).isEqualTo(3);
        assertThat(liste.at("/items/0/art").asText()).isEqualTo("NEUER_CODE");
        assertThat(liste.at("/items/0/betragCents").asLong()).isEqualTo(2500);
        assertThat(inhaber(laden("Fremd"), "/verlauf").get("totalItems").asInt()).isZero();

        var meldungen = webhooks.findTop20ByShopIdOrderByErstelltAmDesc(laden.getId()).stream()
                .filter(w -> w.getTyp().equals("voucher.reissued")).toList();
        assertThat(meldungen).hasSize(3);
        String alles = liste + "" + zeile + meldungen.stream().map(w -> w.getPayload()).toList()
                + jdbc.queryForList("select * from guthaben_ereignisse where shop_id = ?", s.getId());
        assertThat(alles).contains("previousStatus").doesNotContain("Geheime Oma", "Streng privat", "/g/", "/geschenk/",
                token(g.url()), token(zwei.url()), token(drei.url()), token(vier.url()), token(v.geschenkUrl()),
                token(v.verwaltungsUrl()));
    }

    @Test
    void kartenlink_nurMitZahlcode_jederAufrufImVerlauf() throws Exception {
        Shop s = laden("Kartenlink");
        karte(s);
        CustomerCard cc = kunde(s, 1234);
        for (String alt : alteFormen(cc)) {
            assertThatThrownBy(() -> guthaben.kartenlink(alt, kasse(s))).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(verlauf.seite(s, 0).items()).isEmpty();
        assertThat(guthaben.kartenlink(qr(cc), kasse(s))).endsWith(kartenseite(cc));
        assertThat(verlauf.seite(s, 0).items()).singleElement().satisfies(z -> {
            assertThat(z.art()).isEqualTo("KARTENLINK");
            assertThat(z.von()).isEqualTo("Kasse 1");
            assertThat(z.customerCardId()).isEqualTo(cc.getId());
            assertThat(z.betragCents()).isEqualTo(1234);
        });
        String codes = jdbc.queryForList("select * from guthaben_ereignisse where shop_id = ?", s.getId()).toString();
        assertThat(codes).doesNotContain(token(kartenseite(cc)), qr(cc).substring(3));

        // Im Support ohne Kennung, und nach dem Ersetzen zeigt der Eintrag auf die neue Karte.
        JsonNode support = JSON.readTree(ruf(get("/api/shop/guthaben/verlauf").header("Authorization",
                "Bearer " + jwt.generateSupportToken(s.getId(), 0))).getContentAsString()).at("/items/0");
        assertThat(support.get("customerCardId").isNull()).isTrue();
        assertThat(support.get("idVerborgen").asBoolean()).isTrue();
        String neu = ersatz.ersetzen(s, cc.getId(), key()).customerCardId();
        assertThat(verlauf.seite(s, 0).items().get(0).customerCardId()).isEqualTo(neu);
    }
}
