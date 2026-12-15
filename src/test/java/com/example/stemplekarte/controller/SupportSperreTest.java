package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.GuthabenTestBasis;
import com.example.stemplekarte.service.QrPayload;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Der Support-Zugang des Betreibers (Rolle SHOP mit Markierung) kommt nicht
 * an Kundengeld: kein Geraete-Token und keine Kennung, mit der sich eine
 * Guthabenkarte oeffnen oder abbuchen laesst. Fuer den Inhaber bleibt jede
 * Antwort, wie sie war. Der Rundgang am Ende ruft JEDE lesende Adresse unter
 * /api/shop auf - eine neue, die etwas verraet, faellt dort auf.
 */
class SupportSperreTest extends GuthabenTestBasis {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired private MockMvc mvc;
    @Autowired private StaffTokenRepository staff;
    @Autowired private JwtService jwt;
    @Autowired @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping adressen;

    private String inhaber(Shop s) { return "Bearer " + jwt.generateToken(s.getId(), s.getEmail()); }

    private String support(Shop s) { return "Bearer " + jwt.generateSupportToken(s.getId()); }

    private String geraet(Shop s) { return staff.save(StaffToken.create(s, "Kasse 1", StaffToken.ROLLE_MITARBEITER)).getToken(); }

    private JsonNode lesen(String pfad, String wer) throws Exception {
        return JSON.readTree(mvc.perform(get(pfad).header("Authorization", wer)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private static MockHttpServletRequestBuilder mitBody(MockHttpServletRequestBuilder r, String wer, String body) {
        return r.header("Authorization", wer).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static JsonNode zeile(JsonNode seite, Card karte) {
        for (JsonNode z : seite.get("items")) if (karte.getId().equals(z.get("cardId").asText())) return z;
        throw new AssertionError("keine Zeile fuer " + karte.getName());
    }

    // ── Geraete ─────────────────────────────────────────────────────────

    @Test
    void geraeteListen_supportOhneToken_inhaberMitToken() throws Exception {
        Shop s = laden("Geräte");
        String token = geraet(s);
        for (String pfad : new String[]{"/api/shop/team", "/api/shop/staff-tokens"}) {
            JsonNode fremd = lesen(pfad, support(s));
            assertThat(fremd.toString()).as(pfad).doesNotContain(token);
            assertThat(fremd).hasSize(1);
            // Leer, nicht null: die Laden-App setzt das Token in Link und QR-Code ein.
            assertThat(fremd.get(0).get("token").isTextual()).isTrue();
            assertThat(fremd.get(0).get("token").asText()).isEmpty();
            assertThat(fremd.get(0).get("tokenVerborgen").asBoolean()).isTrue();
            assertThat(fremd.get(0).get("label").asText()).isEqualTo("Kasse 1");
            assertThat(fremd.get(0).get("rolle").asText()).isEqualTo("MITARBEITER");

            JsonNode eigen = lesen(pfad, inhaber(s));
            assertThat(eigen.get(0).get("token").asText()).isEqualTo(token);
            assertThat(eigen.get(0).get("tokenVerborgen").asBoolean()).isFalse();
        }
    }

    @Test
    void geraetAnlegen_support403_undEsEntstehtKeins() throws Exception {
        Shop s = laden("Anlegen");
        geraet(s);
        for (String pfad : new String[]{"/api/shop/team", "/api/shop/staff-token"}) {
            mvc.perform(mitBody(post(pfad), support(s), "{\"label\":\"Neu\",\"rolle\":\"MITARBEITER\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value(containsString("Support-Zugang")));
        }
        assertThat(staff.findByShop(s)).hasSize(1);
        for (String pfad : new String[]{"/api/shop/team", "/api/shop/staff-token"}) {
            mvc.perform(mitBody(post(pfad), inhaber(s), "{\"label\":\"Neu\",\"rolle\":\"MITARBEITER\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.token").isNotEmpty())
                    .andExpect(jsonPath("$.tokenVerborgen").value(false));
        }
        assertThat(staff.findByShop(s)).hasSize(3);
    }

    /** Die Antwort aufs Umbenennen traegt sonst dasselbe Token; ohne Token (alte App) trifft der Aufruf nichts. */
    @Test
    void geraetAendern_supportSiehtAuchInDerAntwortKeinToken() throws Exception {
        Shop s = laden("Ändern");
        String token = geraet(s);
        geraet(s);
        String antwort = mvc.perform(mitBody(put("/api/shop/team/" + token), support(s), "{\"label\":\"Theke\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tokenVerborgen").value(true))
                .andReturn().getResponse().getContentAsString();
        assertThat(antwort).doesNotContain(token);
        mvc.perform(mitBody(put("/api/shop/team/" + token), inhaber(s), "{\"label\":\"Kasse 1\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.token").value(token));
        mvc.perform(mitBody(put("/api/shop/team/"), support(s), "{\"label\":\"x\"}")).andExpect(status().is4xxClientError());
        mvc.perform(delete("/api/shop/team/").header("Authorization", support(s))).andExpect(status().is4xxClientError());
        assertThat(staff.findByShop(s)).hasSize(2).allMatch(t -> t.getLabel().equals("Kasse 1"));
    }

    // ── Kundenliste ─────────────────────────────────────────────────────

    @Test
    void kundenliste_guthabenkarteOhneKennungen_andereKartenUnveraendert() throws Exception {
        Shop s = laden("Liste");
        Card balance = karte(s);
        CustomerCard geld = kunde(s, 900);
        CustomerCard kaffee = stempelkunde(s);
        for (String abfrage : new String[]{"", "?gruppe=NEU"}) {
            JsonNode seite = lesen("/api/shop/kunden" + abfrage, support(s));
            assertThat(seite.toString()).doesNotContain(geld.getId()).doesNotContain(geld.getCustomer().getId());
            JsonNode g = zeile(seite, balance);
            assertThat(g.get("customerCardId").isNull()).isTrue();
            assertThat(g.get("customerId").isNull()).isTrue();
            assertThat(g.get("idVerborgen").asBoolean()).isTrue();
            assertThat(g.get("standCents").asLong()).isEqualTo(900);
            JsonNode k = zeile(seite, kaffee.getCard());
            assertThat(k.get("customerCardId").asText()).isEqualTo(kaffee.getId());
            assertThat(k.get("customerId").asText()).isEqualTo(kaffee.getCustomer().getId());
            assertThat(k.get("idVerborgen").asBoolean()).isFalse();

            JsonNode eigen = zeile(lesen("/api/shop/kunden" + abfrage, inhaber(s)), balance);
            assertThat(eigen.get("customerCardId").asText()).isEqualTo(geld.getId());
            assertThat(eigen.get("customerId").asText()).isEqualTo(geld.getCustomer().getId());
            assertThat(eigen.get("idVerborgen").asBoolean()).isFalse();
        }
        // Die Suche geht nach dem Namen.
        JsonNode treffer = lesen("/api/shop/kunden?q=stempel", support(s));
        assertThat(treffer.get("items")).hasSize(1);
        assertThat(treffer.get("items").get(0).get("customerId").asText()).isEqualTo(kaffee.getCustomer().getId());
    }

    /**
     * Ein Beschenkter oeffnet die Seite der Stempelkarte mit seiner
     * Kunden-ID und hat danach beide Karten. Seine Stempelkarte darf die
     * gemeinsame Kunden-ID nicht verraten: mit ihr und der cardId ginge die
     * Guthabenkarte auf.
     */
    @Test
    void zweiKarten_dieStempelkarteVerraetDieGuthabenkarteNicht() throws Exception {
        Shop s = laden("Zwei Karten");
        Card balance = karte(s);
        CustomerCard geld = kunde(s, 900);
        Card kaffee = cards.save(Card.create(s, "Kaffee", "x", 10, "Kaffee"));
        String kundenId = geld.getCustomer().getId();
        mvc.perform(get("/karte/" + kundenId + "/" + kaffee.getId())).andExpect(status().isOk());
        CustomerCard stempel = customerCards.findByCustomer_IdAndCard_Id(kundenId, kaffee.getId()).orElseThrow();
        // Darum geht es: mit beiden IDs steht die Karte ohne Anmeldung offen.
        mvc.perform(get("/karte/" + kundenId + "/" + balance.getId())).andExpect(status().isOk());

        JsonNode seite = lesen("/api/shop/kunden", support(s));
        assertThat(seite.get("items")).hasSize(2);
        assertThat(seite.toString()).doesNotContain(kundenId).doesNotContain(geld.getId());
        JsonNode zeile = zeile(seite, kaffee);
        assertThat(zeile.get("customerId").isNull()).isTrue();
        assertThat(zeile.get("idVerborgen").asBoolean()).isTrue();
        // Die Korrektur geht weiter, auch ihre Antwort verraet nichts.
        assertThat(zeile.get("customerCardId").asText()).isEqualTo(stempel.getId());
        String pfad = "/api/shop/kunden/" + stempel.getId() + "/stempel";
        String antwort = mvc.perform(mitBody(put(pfad), support(s), "{\"stamps\":3}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.stamps").value(3)).andExpect(jsonPath("$.idVerborgen").value(true))
                .andReturn().getResponse().getContentAsString();
        assertThat(antwort).doesNotContain(kundenId);
        // Der QR-Inhalt der Stempelkarte fuehrt zur Stempelkarte, nicht zum Guthaben.
        assertThat(QrPayload.parse(QrPayload.KURZ + stempel.getId(), customerCards).cardId()).isEqualTo(kaffee.getId());

        mvc.perform(mitBody(put(pfad), inhaber(s), "{\"stamps\":4}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.customerId").value(kundenId)).andExpect(jsonPath("$.idVerborgen").value(false));
        assertThat(zeile(lesen("/api/shop/kunden", inhaber(s)), kaffee).get("customerId").asText()).isEqualTo(kundenId);
    }

    /** 10er-Karte: Setzen und Aufladen antworten mit derselben Zeile. */
    @Test
    void zehnerkarteAendern_antwortVerraetDieGuthabenkarteNicht() throws Exception {
        Shop s = laden("Zehner");
        karte(s);
        CustomerCard geld = kunde(s, 900);
        Card zehner = cards.save(Card.createPackage(s, "Zehner", "x", 10, "Kaffee"));
        CustomerCard cc = customerCards.save(CustomerCard.create(geld.getCustomer(), zehner));
        String kundenId = geld.getCustomer().getId();
        String pfad = "/api/shop/kunden/" + cc.getId();
        for (boolean alsSupport : new boolean[]{true, false}) {
            String wer = alsSupport ? support(s) : inhaber(s);
            for (MockHttpServletRequestBuilder r : List.of(mitBody(put(pfad + "/paket"), wer, "{\"rest\":4}"),
                    post(pfad + "/aufladen").header("Authorization", wer))) {
                JsonNode a = JSON.readTree(mvc.perform(r).andExpect(status().isOk()).andReturn().getResponse()
                        .getContentAsString());
                assertThat(a.get("customerCardId").asText()).isEqualTo(cc.getId());
                assertThat(a.get("idVerborgen").asBoolean()).isEqualTo(alsSupport);
                assertThat(a.get("customerId").isNull()).isEqualTo(alsSupport);
                if (!alsSupport) assertThat(a.get("customerId").asText()).isEqualTo(kundenId);
            }
        }
    }

    // ── Guthaben-Seite ──────────────────────────────────────────────────

    @Test
    void buchungenUndGutscheine_supportOhneKundenkartenId() throws Exception {
        Shop s = laden("Verlauf");
        karte(s);
        CustomerCard geld = kunde(s, 900);
        for (String pfad : new String[]{"/api/shop/guthaben/buchungen", "/api/shop/guthaben/gutscheine"}) {
            JsonNode fremd = lesen(pfad, support(s));
            assertThat(fremd.toString()).as(pfad).doesNotContain(geld.getId()).doesNotContain(geld.getCustomer().getId());
            assertThat(fremd.get("totalItems").asLong()).isEqualTo(1);
            JsonNode z = fremd.get("items").get(0);
            assertThat(z.has("customerCardId")).isTrue();
            assertThat(z.get("customerCardId").isNull()).isTrue();
            assertThat(z.get("idVerborgen").asBoolean()).isTrue();
            assertThat(z.get("id").asText()).isNotEmpty();

            JsonNode eigen = lesen(pfad, inhaber(s)).get("items").get(0);
            assertThat(eigen.get("customerCardId").asText()).isEqualTo(geld.getId());
            assertThat(eigen.get("idVerborgen").asBoolean()).isFalse();
        }
    }

    // ── Rundgang ────────────────────────────────────────────────────────

    /** Alle GET-Adressen unter /api/shop, so wie der Server sie kennt. */
    private List<String> alleLesendenAdressen(String cardId) {
        TreeSet<String> pfade = new TreeSet<>();
        adressen.getHandlerMethods().keySet().stream()
                .filter(i -> i.getMethodsCondition().getMethods().contains(RequestMethod.GET))
                .forEach(i -> pfade.addAll(i.getPatternValues()));
        return pfade.stream().filter(p -> p.startsWith("/api/shop/"))
                .map(p -> p.replace("{cardId}", cardId)).toList();
    }

    @Test
    void rundgang_keineLesendeAdresseVerraetTokenOderKennung() throws Exception {
        Shop s = laden("Rundgang");
        s.setTarif(Tarif.KETTE);
        s.setApiFreigeschaltet(true);
        shops.save(s);
        Card balance = karte(s);
        CustomerCard geld = kunde(s, 900);
        guthaben.abbuchen(qr(geld), 100, key(), kasse(s));
        Card kaffee = cards.findById(stempelkunde(s).getCard().getId()).orElseThrow();
        CustomerCard zweite = customerCards.save(CustomerCard.create(geld.getCustomer(), kaffee));
        String token = geraet(s);
        mvc.perform(post("/api/scan").header("X-Staff-Token", token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"qrPayload\":\"SK:" + zweite.getId() + "\",\"count\":1}")).andExpect(status().isOk());

        List<String> ok = new ArrayList<>();
        for (Card karte : List.of(balance, kaffee)) {
            for (String pfad : alleLesendenAdressen(karte.getId())) {
                // Bild-Adressen fuer die Wallet: oeffentlich, ihre Kennung gehoert zu keinem Kunden.
                if (pfad.contains("{")) continue;
                var anfrage = get(pfad).header("Authorization", support(s));
                if (pfad.endsWith("/stats/day")) anfrage.param("date", java.time.LocalDate.now().toString());
                MvcResult r = mvc.perform(anfrage).andReturn();
                if (r.getRequest().isAsyncStarted()) r = mvc.perform(asyncDispatch(r)).andReturn();
                MockHttpServletResponse a = r.getResponse();
                String text = new String(a.getContentAsByteArray(), StandardCharsets.ISO_8859_1);
                assertThat(text).as(pfad).doesNotContain(token).doesNotContain(geld.getId())
                        .doesNotContain(geld.getCustomer().getId());
                if (a.getStatus() == 200) ok.add(pfad);
            }
        }
        // Sonst waere der Rundgang gruen, weil jede Adresse ablehnt.
        assertThat(ok).contains("/api/shop/team", "/api/shop/staff-tokens", "/api/shop/kunden", "/api/shop/kunden/export",
                "/api/shop/stats", "/api/shop/stats/summary", "/api/shop/stats/aktivitaet", "/api/shop/stats/day",
                "/api/shop/guthaben/buchungen", "/api/shop/guthaben/gutscheine", "/api/shop/filialen/korrekturen",
                "/api/shop/webhook", "/api/shop/api-keys", "/api/shop/me", "/api/shop/cards");
        // Der ZIP-Export bleibt dem Support ganz zu.
        mvc.perform(get("/api/shop/daten/export").header("Authorization", support(s))).andExpect(status().isConflict());
    }
}
