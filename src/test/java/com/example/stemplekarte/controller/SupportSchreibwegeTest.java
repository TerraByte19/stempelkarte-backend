package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.FilialZugang;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopOrt;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.ShopOrtRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.security.NichtImSupport;
import com.example.stemplekarte.service.ApiKeyService;
import com.example.stemplekarte.service.FilialZugangService;
import com.example.stemplekarte.service.GuthabenTestBasis;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * Jede schreibende Adresse unter /api/shop steht hier: erlaubt oder gesperrt
 * fuer den Support-Zugang des Betreibers. Kommt eine neue dazu, wird der Test
 * rot, bis jemand entschieden hat. Gesperrt ist, was Kundengeld erreichbar
 * macht (Geraete-Token, Filial-Passwoerter, Webhook, API-Schluessel, Codes)
 * oder was nur der Laden selbst erklaeren darf (AGB, Vertrag, Konto).
 */
class SupportSchreibwegeTest extends GuthabenTestBasis {

    private static final Set<String> GESPERRT = Set.of(
            "POST /api/shop/agb",
            "PUT /api/shop/me/vertragsangaben",
            "PUT /api/shop/me/einrichtung/karte",
            "POST /api/shop/me/einrichtung/fertig",
            "POST /api/shop/konto/loeschen",
            "POST /api/shop/team",
            "POST /api/shop/team/abmelden",
            "POST /api/shop/staff-token",
            "POST /api/shop/filial-zugaenge",
            "POST /api/shop/filial-zugaenge/filiale",
            "PUT /api/shop/filial-zugaenge/{id}/passwort",
            "PUT /api/shop/webhook",
            "DELETE /api/shop/webhook",
            "POST /api/shop/webhook/test",
            "POST /api/shop/api-keys",
            "POST /api/shop/guthaben/gutscheine/{id}/neuer-code",
            "POST /api/shop/guthaben/gutscheine/{id}/storno",
            "POST /api/shop/guthaben/gutscheine/{id}/kartenlink",
            "PUT /api/shop/guthaben/tagesgrenze",
            "PUT /api/shop/guthaben/ladengrenze",
            "POST /api/shop/guthaben/karten/{customerCardId}/ersetzen");

    private static final Set<String> ERLAUBT = Set.of(
            // Sperren und Entfernen oeffnet nichts.
            "DELETE /api/shop/api-keys/{id}",
            "PUT /api/shop/filial-zugaenge/{id}/sperre",
            "DELETE /api/shop/filial-zugaenge/{id}",
            // Braucht das Token in der Adresse, und das sieht der Support nicht.
            "PUT /api/shop/team/{token}",
            "DELETE /api/shop/team/{token}",
            // Laden, Standorte, Einrichtung
            "PUT /api/shop/me",
            "PUT /api/shop/me/kiosk",
            "PUT /api/shop/me/geburtstag",
            "PUT /api/shop/me/anmeldefelder",
            "PUT /api/shop/me/anmeldung-ohne-mail",
            "PUT /api/shop/me/google-review",
            "PUT /api/shop/me/bewertungs-erinnerung",
            "PUT /api/shop/me/name-color",
            "PUT /api/shop/me/winback",
            "PUT /api/shop/me/lockscreen",
            "PUT /api/shop/stats/exclude-sunday",
            "PUT /api/shop/me/einrichtung/adresse",
            "POST /api/shop/me/orte",
            "PUT /api/shop/me/orte/{id}",
            "POST /api/shop/me/orte/vorschau",
            "POST /api/shop/me/orte/sammel",
            "PUT /api/shop/me/orte/haupt",
            "DELETE /api/shop/me/orte/{id}",
            "PUT /api/shop/stimme",
            "DELETE /api/shop/stimme",
            // Karten und Aussehen
            "POST /api/shop/cards",
            "POST /api/shop/cards/member",
            "POST /api/shop/cards/balance",
            "POST /api/shop/cards/package",
            "POST /api/shop/cards/points",
            "DELETE /api/shop/cards/{cardId}",
            "PUT /api/shop/cards/{cardId}/paket",
            "PUT /api/shop/cards/{cardId}/willkommen",
            "POST /api/shop/cards/{cardId}/nfc/neu",
            "POST /api/shop/cards/{cardId}/rewards",
            "DELETE /api/shop/cards/{cardId}/rewards/{rewardId}",
            "PUT /api/shop/cards/{cardId}/filialen",
            "PUT /api/shop/cards/{cardId}/stufen",
            "PUT /api/shop/cards/{cardId}/scan-nachrichten",
            "POST /api/shop/cards/{cardId}/nfc-tags",
            "DELETE /api/shop/cards/{cardId}/nfc-tags/einzel-link",
            "PUT /api/shop/cards/{cardId}/nfc-tags/{id}/sperre",
            "DELETE /api/shop/cards/{cardId}/nfc-tags/{id}",
            "PUT /api/shop/cards/{cardId}/design",
            "PUT /api/shop/cards/{cardId}/info",
            "POST /api/shop/cards/{cardId}/logo",
            "POST /api/shop/cards/{cardId}/hero",
            "POST /api/shop/cards/{cardId}/strip",
            "POST /api/shop/cards/{cardId}/welcome-image",
            "POST /api/shop/cards/{cardId}/stamp-icon",
            "POST /api/shop/cards/{cardId}/stamp-icons",
            "PUT /api/shop/cards/{cardId}/stamp-icons",
            "POST /api/shop/cards/{cardId}/wallet-vorschau/apple",
            "POST /api/shop/cards/{cardId}/wallet-vorschau/google",
            "PUT /api/shop/design",
            "POST /api/shop/stamp-icon",
            "POST /api/shop/logo",
            "POST /api/shop/hero",
            // Kunden: Stempel und 10er-Karte, kein Guthaben
            "PUT /api/shop/kunden/gruppen",
            "PUT /api/shop/kunden/{customerCardId}/stempel",
            "PUT /api/shop/kunden/{customerCardId}/paket",
            "POST /api/shop/kunden/{customerCardId}/aufladen",
            // Nachrichten: bewusst offen
            "POST /api/shop/newsletter",
            "POST /api/shop/newsletter/test",
            "POST /api/shop/newsletter/image",
            "POST /api/shop/kampagnen",
            "DELETE /api/shop/kampagnen/{id}",
            "POST /api/shop/automationen",
            "PUT /api/shop/automationen/{id}",
            "DELETE /api/shop/automationen/{id}",
            "PUT /api/shop/auto-nachrichten/{typ}",
            "PUT /api/shop/tagesangebot",
            "DELETE /api/shop/tagesangebot",
            // Abo des Ladens bei Stampit
            "POST /api/shop/zahlung/checkout",
            "POST /api/shop/zahlung/portal");

    @Autowired private MockMvc mvc;
    @Autowired private JwtService jwt;
    @Autowired private ShopOrtRepository orte;
    @Autowired private FilialZugangService filialen;
    @Autowired private ApiKeyService schluessel;
    @Autowired @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping adressen;

    private String inhaber(Shop s) { return "Bearer " + jwt.generateToken(s.getId(), s.getEmail()); }

    private String support(Shop s) { return "Bearer " + jwt.generateSupportToken(s.getId()); }

    /** Adresse -> traegt sie die Markierung? Ohne Methoden-Angabe nimmt Spring alles an: zaehlt auch. */
    private TreeMap<String, Boolean> schreibende() {
        TreeMap<String, Boolean> out = new TreeMap<>();
        adressen.getHandlerMethods().forEach((info, weg) -> {
            Set<RequestMethod> arten = info.getMethodsCondition().getMethods();
            if (arten.isEmpty()) arten = Set.of(RequestMethod.POST, RequestMethod.PUT, RequestMethod.DELETE, RequestMethod.PATCH);
            for (RequestMethod art : arten) {
                if (art == RequestMethod.GET || art == RequestMethod.HEAD || art == RequestMethod.OPTIONS) continue;
                for (String pfad : info.getPatternValues()) {
                    if (pfad.startsWith("/api/shop/") || pfad.equals("/api/shop")) {
                        out.put(art + " " + pfad, weg.hasMethodAnnotation(NichtImSupport.class));
                    }
                }
            }
        });
        return out;
    }

    private MockHttpServletResponse ruf(String adresse, String wer, String body) throws Exception {
        String[] t = adresse.split(" ", 2);
        return mvc.perform(request(HttpMethod.valueOf(t[0]), t[1].replaceAll("\\{[^}]+}", "gibtsnicht"))
                .header("Authorization", wer).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
    }

    @Test
    void jedeSchreibendeAdresse_istEntschieden() {
        TreeSet<String> entschieden = new TreeSet<>(GESPERRT);
        entschieden.addAll(ERLAUBT);
        assertThat(GESPERRT).doesNotContainAnyElementsOf(ERLAUBT);
        TreeMap<String, Boolean> da = schreibende();
        assertThat(da.keySet()).as("neue Adresse? In ERLAUBT eintragen oder mit @NichtImSupport sperren")
                .containsExactlyElementsOf(entschieden);
        da.forEach((adresse, markiert) -> assertThat(markiert).as(adresse).isEqualTo(GESPERRT.contains(adresse)));
    }

    /** Auch mit leerer Anfrage: die Sperre kommt vor jeder Pruefung der Eingaben. */
    @Test
    void gesperrt_support409MitText_inhaberKommtDurch() throws Exception {
        Shop s = laden("Schreibwege");
        for (String adresse : GESPERRT) {
            MockHttpServletResponse a = ruf(adresse, support(s), "{}");
            assertThat(a.getStatus()).as(adresse).isEqualTo(409);
            assertThat(a.getContentAsString(StandardCharsets.UTF_8)).as(adresse).contains("Support-Zugang");
            assertThat(ruf(adresse, inhaber(s), "{}").getContentAsString(StandardCharsets.UTF_8)).as(adresse)
                    .doesNotContain("Support-Zugang");
        }
    }

    @Test
    void erlaubt_keineSupportSperreUndKeinAbmelden() throws Exception {
        Shop s = laden("Erlaubt");
        for (String adresse : ERLAUBT) {
            MockHttpServletResponse a = ruf(adresse, support(s), "{}");
            assertThat(a.getStatus()).as(adresse).isNotIn(401, 403);
            assertThat(a.getContentAsString(StandardCharsets.UTF_8)).as(adresse).doesNotContain("Support-Zugang");
        }
    }

    /** Der Weg aus dem Angriffstest: Login anlegen oder Passwort setzen, als Filiale ein Geraete-Token holen. */
    @Test
    void filialLogin_supportSetztKeinPasswort() throws Exception {
        Shop s = laden("Filiale");
        s.setTarif(Tarif.KETTE);
        s = shops.save(s);
        ShopOrt ort = orte.save(ShopOrt.create(s, "Nord", 48, 9));
        FilialZugang z = filialen.anlegen(s, "nord-" + s.getId().toLowerCase(), "altesPasswort1", ort.getId());
        String body = "{\"benutzername\":\"neu-" + s.getId().toLowerCase() + "\",\"passwort\":\"neuesPasswort1\",\"ortId\":\"" + ort.getId() + "\"}";
        assertThat(ruf("POST /api/shop/filial-zugaenge", support(s), body).getStatus()).isEqualTo(409);
        assertThat(ruf("PUT /api/shop/filial-zugaenge/" + z.getId() + "/passwort", support(s), body).getStatus()).isEqualTo(409);
        assertThat(filialen.liste(s)).hasSize(1);
        assertThat(filialen.login(z.getBenutzername(), "altesPasswort1").token()).isNotEmpty();
        assertThat(ruf("PUT /api/shop/filial-zugaenge/" + z.getId() + "/passwort", inhaber(s), body).getStatus()).isEqualTo(200);
        assertThat(ruf("POST /api/shop/filial-zugaenge", inhaber(s), body).getStatus()).isEqualTo(200);
        assertThat(filialen.liste(s)).hasSize(2);
    }

    @Test
    void webhookUndSchluessel_supportSiehtDenStandOhneGeheimnisse() throws Exception {
        Shop s = laden("Webhook");
        s.setTarif(Tarif.KETTE);
        s.setApiFreigeschaltet(true);
        s.webhookSetzen("https://hooks.test.invalid/geheimer/pfad?key=abc", "unterschrift-geheim");
        s = shops.save(s);
        String key = schluessel.anlegen(s.getId(), "Kasse").key();

        String fremd = mvc.perform(get("/api/shop/webhook").header("Authorization", support(s))).andReturn()
                .getResponse().getContentAsString();
        assertThat(fremd).contains("hooks.test.invalid").contains("\"aktiv\":true")
                .doesNotContain("geheimer").doesNotContain("abc").doesNotContain("unterschrift-geheim");
        assertThat(mvc.perform(get("/api/shop/webhook").header("Authorization", inhaber(s))).andReturn().getResponse()
                .getContentAsString()).contains("https://hooks.test.invalid/geheimer/pfad?key=abc");
        assertThat(mvc.perform(get("/api/shop/api-keys").header("Authorization", support(s))).andReturn().getResponse()
                .getContentAsString()).contains("Kasse").doesNotContain(key);

        assertThat(ruf("PUT /api/shop/webhook", support(s), "{\"url\":\"https://fremd.test.invalid/x\"}").getStatus()).isEqualTo(409);
        assertThat(ruf("DELETE /api/shop/webhook", support(s), "{}").getStatus()).isEqualTo(409);
        assertThat(ruf("POST /api/shop/api-keys", support(s), "{\"label\":\"x\"}").getStatus()).isEqualTo(409);
        assertThat(shops.findById(s.getId()).orElseThrow().getWebhookUrl()).isEqualTo("https://hooks.test.invalid/geheimer/pfad?key=abc");
        assertThat(schluessel.liste(s)).hasSize(1);
    }

    /** Diagnose im Admin-Bereich: dieselbe Regel wie in der Kundenliste. */
    @Test
    void debugDupes_zeigtKeineKennungenVonGuthabenkarten() throws Exception {
        Shop s = laden("Dupes " + key());
        karte(s);
        CustomerCard geld = kunde(s, 900);
        guthaben.abbuchen(qr(geld), 100, key(), kasse(s));
        Card kaffee = cards.findById(stempelkunde(s).getCard().getId()).orElseThrow();
        CustomerCard zweite = customerCards.save(CustomerCard.create(geld.getCustomer(), kaffee));
        CustomerCard andere = customerCards.findByCard(kaffee).stream()
                .filter(c -> !c.getId().equals(zweite.getId())).findFirst().orElseThrow();
        MockHttpServletResponse a = mvc.perform(get("/api/admin/debug/dupes").param("shop", s.getName())
                .header("Authorization", "Bearer " + jwt.generateAdminToken())).andReturn().getResponse();
        assertThat(a.getStatus()).isEqualTo(200);
        assertThat(a.getContentAsString()).contains("\"matchedShops\":1").contains("\"error\":null")
                .doesNotContain(geld.getId()).doesNotContain(geld.getCustomer().getId())
                .contains(zweite.getId()).contains(andere.getId()).contains(andere.getCustomer().getId());
    }
}
