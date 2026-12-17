package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.GeschenkAnlass;
import com.example.stemplekarte.model.GutscheinStatus;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.EmailService;
import com.example.stemplekarte.service.GuthabenTestBasis;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feier nach dem Auspacken, durch die echte Filterkette: der Anlass kommt
 * ueber den Knopf "Verschenken", die Geschenkseite liefert die passende Feier
 * aus - als Name im Datenblock, Skript mit Einmal-Schluessel, ohne Fremdes -
 * und das Auspacken davor bleibt, wie es war.
 */
class GeschenkFeierSeitenTest extends GuthabenTestBasis {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired private MockMvc mvc;
    @MockitoBean private EmailService mail;

    private final String ip = UUID.randomUUID().toString();

    private MockHttpServletResponse post(String pfad, Map<String, Object> rumpf) throws Exception {
        MockHttpServletResponse r = mvc.perform(MockMvcRequestBuilders.post(pfad).header("CF-Connecting-IP", ip)
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(rumpf))).andReturn().getResponse();
        r.setCharacterEncoding(StandardCharsets.UTF_8.name());
        return r;
    }

    private MockHttpServletResponse get(String pfad) throws Exception {
        MockHttpServletResponse r = mvc.perform(MockMvcRequestBuilders.get(pfad).header("CF-Connecting-IP", ip))
                .andReturn().getResponse();
        r.setCharacterEncoding(StandardCharsets.UTF_8.name());
        return r;
    }

    private String kassenSeite(Shop s) { return "/g/" + token(gutscheine.ausstellen(2550, "Kim Muster", key(), kasse(s)).url()); }

    /** Verschenkt ueber den Knopf der Seite, gibt den Pfad der Geschenkseite. */
    private String verschenkt(Shop s, String anlass) throws Exception {
        Map<String, Object> rumpf = new LinkedHashMap<>();
        rumpf.put("vonName", "Oma");
        rumpf.put("nachricht", "Alles Gute");
        if (anlass != null) rumpf.put("anlass", anlass);
        MockHttpServletResponse r = post(kassenSeite(s) + "/verschenken", rumpf);
        assertThat(r.getStatus()).isEqualTo(200);
        return "/geschenk/" + token(JSON.readTree(r.getContentAsString()).get("geschenkUrl").asText());
    }

    @Test
    void jederAnlass_dieSeiteLiefertSeineFeier() throws Exception {
        Shop s = laden("Feier");
        karte(s);
        for (GeschenkAnlass a : GeschenkAnlass.values()) {
            MockHttpServletResponse r = get(verschenkt(s, a.name()));
            assertThat(r.getStatus()).isEqualTo(200);
            String html = r.getContentAsString();
            assertThat(daten(html).get("feier").asText()).isEqualTo(a.name().toLowerCase());
            // Das Skript der Feier steckt im einen Skript mit Einmal-Schluessel, nichts wird nachgeladen.
            String skript = skript(html);
            assertThat(skript).contains("function feiere()", "FEIERN[D.feier]");
            assertThat(skript).contains(a.name().toLowerCase() + ": b =>");
            assertThat(html).doesNotContain("<script src", "<link ", "@import", "url(http", "https://cdn");
            assertThat(r.getHeader("Content-Security-Policy")).contains("script-src 'nonce-").doesNotContain("unsafe-eval");
        }
    }

    @Test
    void ohneAnlass_automatischNachDemTag() throws Exception {
        Shop s = laden("Auto");
        karte(s);
        zeit("2026-12-31T20:00:00Z");
        String ohne = verschenkt(s, null);
        String leer = verschenkt(s, "");
        assertThat(daten(get(ohne).getContentAsString()).get("feier").asText()).isEqualTo("silvester");
        assertThat(daten(get(leer).getContentAsString()).get("feier").asText()).isEqualTo("silvester");
        zeit("2027-05-12T09:00:00Z");
        assertThat(daten(get(ohne).getContentAsString()).get("feier").asText()).isEqualTo("konfetti");
    }

    @ParameterizedTest
    @ValueSource(strings = {"FEUERWERK", "liebe", "</script><script>alert(1)</script>", "LIEBE "})
    void unbekannterAnlass_400_gutscheinBleibtOffen(String anlass) throws Exception {
        Shop s = laden("Falsch");
        karte(s);
        String pfad = kassenSeite(s);
        MockHttpServletResponse r = post(pfad + "/verschenken", Map.of("vonName", "Oma", "anlass", anlass));
        assertThat(r.getStatus()).isEqualTo(400);
        assertThat(r.getContentAsString()).doesNotContain("alert", "FEUERWERK", "liebe");
        assertThat(get(pfad).getStatus()).isEqualTo(200);
        assertThat(gutscheinRepo.findAll()).filteredOn(g -> g.getShopId().equals(s.getId()))
                .allMatch(g -> g.getStatus() == GutscheinStatus.OFFEN);
    }

    @Test
    void anlassIstKeinFreierText_kommtNieAlsHtmlZurueck() throws Exception {
        Shop s = laden("Text");
        karte(s);
        String html = get(verschenkt(s, "HALLOWEEN")).getContentAsString();
        // Im Koerper steht kein Anlass, nur im Datenblock als fester Name.
        assertThat(html.substring(html.indexOf("<body"), html.indexOf("<script type=\"application/json\"")))
                .doesNotContain("HALLOWEEN", "halloween");
    }

    @Test
    void feier_stoertNicht_reducedMotion_undNurAufDerGeschenkseite() throws Exception {
        Shop s = laden("Ruhig");
        karte(s);
        String html = get(verschenkt(s, "LIEBE")).getContentAsString();
        String css = html.substring(html.indexOf("<style>"), html.indexOf("</style>"));
        assertThat(css).contains(".feier { position: fixed;", "pointer-events: none;")
                .containsPattern("(?s)@media \\(prefers-reduced-motion: reduce\\) \\{\\s*\\.feier \\{ display: none !important; }");
        // Das Skript fragt selbst noch einmal und endet von selbst.
        assertThat(skript(html)).contains("prefers-reduced-motion: reduce", "buehne.remove()");
        // Auswahl- und Kartenseite bleiben ohne Feier.
        String wahl = get(kassenSeite(s)).getContentAsString();
        assertThat(wahl).doesNotContain("function feiere", ".feier {");
        assertThat(daten(wahl).has("feier")).isFalse();
    }

    @Test
    void auspacken_unveraendert_feierErstDanach() throws Exception {
        Shop s = laden("Papier");
        karte(s);
        String skript = skript(get(verschenkt(s, "DANKE")).getContentAsString());
        // Das Auspacken laeuft wie bisher 1,5 Sekunden; die Feier steht nur in "fertig", nach dem Oeffnen.
        int fertig = skript.indexOf("const fertig = () => {");
        int feier = skript.indexOf("feiere()", fertig);
        assertThat(fertig).isPositive();
        assertThat(feier).isGreaterThan(fertig).isLessThan(skript.indexOf("setTimeout(fertig, 1500)"));
        assertThat(skript).contains("seite.classList.add('geht-auf')", "seite.classList.add('offen')");
    }

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "ar", "tr"})
    void auswahl_achtChips_inDerSprache(String lang) throws Exception {
        Shop s = laden("Chips");
        karte(s);
        String html = get(kassenSeite(s) + "?lang=" + lang).getContentAsString();
        assertThat(Pattern.compile("type=\"radio\" name=\"anlass\"").matcher(html).results().count()).isEqualTo(8);
        assertThat(html).contains("value=\"\" checked");
        for (GeschenkAnlass a : GeschenkAnlass.values()) assertThat(html).contains("value=\"" + a.name() + "\"");
        assertThat(html).doesNotContain("guthaben.occasion", "{{");
        String erwartet = switch (lang) {
            case "de" -> "Automatisch";
            case "en" -> "Automatic";
            case "ar" -> "تلقائي";
            default -> "Otomatik";
        };
        assertThat(html).contains(erwartet);
        // Das Skript schickt nur den gewaehlten Wert aus der Liste mit.
        assertThat(skript(html)).contains("input[name=\"anlass\"]:checked", "anlass, language: D.sprache");
    }

    private static JsonNode daten(String html) throws Exception {
        Matcher m = Pattern.compile("(?s)<script type=\"application/json\" id=\"daten\">(.*?)</script>").matcher(html);
        assertThat(m.find()).isTrue();
        return JSON.readTree(m.group(1));
    }

    private static String skript(String html) {
        Matcher m = Pattern.compile("(?s)<script nonce=\"[^\"]+\">\\s*\\(function \\(\\) \\{(.*?)}\\)\\(\\)\\s*</script>\\s*</body>")
                .matcher(html);
        assertThat(m.find()).isTrue();
        return m.group(1);
    }
}
