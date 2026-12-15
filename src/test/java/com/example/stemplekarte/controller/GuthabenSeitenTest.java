package com.example.stemplekarte.controller;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.GutscheinStatus;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.EmailService;
import com.example.stemplekarte.service.GuthabenTestBasis;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

/**
 * Die Seiten der Guthabenkarte durch die echte Filterkette. Wer die Adresse
 * hat, hat das Geld, und Name und Nachricht schreibt ein Fremder. Haelt fest:
 * Fremdtext wird nirgends zu HTML oder Skript, Ansehen aendert nichts, die
 * Link-Vorschau verraet nichts, und jeder Fehler ist eine Seite in der
 * Sprache des Kunden.
 */
@ExtendWith(OutputCaptureExtension.class)
class GuthabenSeitenTest extends GuthabenTestBasis {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String[] SPRACHEN = {"de", "en", "ar", "tr"};

    private static final String BOESE_NAME = "\"><script>alert(1)</script>";
    private static final String BOESE_NACHRICHT = "</script><script>alert(2)</script>\n<img src=x onerror=alert(3)> "
            + "'\"><svg onload=alert(4)> {{nonce}} {{t:pack}} {{#versch}} {0} $1 \\u003c </textarea></title><!-- "
            + "\u2028 javascript:alert(5) &lt;b&gt;";

    @Autowired private MockMvc mvc;
    @MockitoBean private EmailService mail;

    // Jeder Test kommt von einer eigenen Adresse, sonst zaehlte die Drossel ueber alle Tests hinweg.
    private final String ip = UUID.randomUUID().toString();

    private MockHttpServletResponse hole(HttpMethod art, String pfad) throws Exception {
        MockHttpServletResponse r = mvc.perform(MockMvcRequestBuilders.request(art, pfad)
                .header("CF-Connecting-IP", ip)).andReturn().getResponse();
        r.setCharacterEncoding(StandardCharsets.UTF_8.name());
        return r;
    }

    private String seite(String pfad, int status) throws Exception {
        MockHttpServletResponse r = hole(HttpMethod.GET, pfad);
        assertThat(r.getStatus()).as(pfad.replaceAll("[A-Za-z0-9_-]{43}", "...")).isEqualTo(status);
        return r.getContentAsString();
    }

    /** Ein verschenkter Gutschein mit seinen drei Adressen. */
    private record Geschenk(String id, String kasse, String verwalten, String geschenk) {}

    private Geschenk geschenk(Shop s, String name, String nachricht) {
        var g = gutscheine.ausstellen(2550, key(), kasse(s));
        var v = gutscheine.verschenken(token(g.url()), name, nachricht);
        return new Geschenk(g.id(), "/g/" + token(g.url()), "/g/verwalten/" + token(v.verwaltungsUrl()),
                "/geschenk/" + token(v.geschenkUrl()));
    }

    private String offen(Shop s) { return "/g/" + token(gutscheine.ausstellen(2550, key(), kasse(s)).url()); }

    private static String kartenseite(CustomerCard cc) {
        return "/karte/" + cc.getCustomer().getId() + "/" + cc.getCard().getId();
    }

    /** Alle Seiten, auf denen Name und Nachricht stehen koennten. */
    private Map<String, String> seitenMit(Shop s, String name, String nachricht) {
        Map<String, String> out = new LinkedHashMap<>();
        Geschenk offen = geschenk(s, name, nachricht), zu = geschenk(s, name, nachricht), weg = geschenk(s, name, nachricht);
        gutscheine.sperren(token(zu.verwalten()));
        gutscheine.einloesen(token(weg.geschenk()), null);
        out.put("geschenk", offen.geschenk());
        out.put("verwalten", offen.verwalten());
        out.put("verwalten gesperrt", zu.verwalten());
        out.put("verwalten abgeholt", weg.verwalten());
        out.put("geschenk gesperrt", zu.geschenk());
        out.put("geschenk verwendet", weg.geschenk());
        out.put("kasse verwendet", offen.kasse());
        out.put("karte", kartenseite(karteVon(weg.id())));
        return out;
    }

    // ── Fremdtext ───────────────────────────────────────────────────────

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "ar", "tr"})
    void fremdtext_wirdNirgendsZuHtmlOderSkript(String lang) throws Exception {
        Shop s = laden("Café <b onclick=x>\"Nord\"</b> </script>");
        karte(s);
        Map<String, String> boese = seitenMit(s, BOESE_NAME, BOESE_NACHRICHT);
        Map<String, String> brav = seitenMit(s, "Oma", "Alles Gute");
        for (String art : boese.keySet()) {
            int status = art.startsWith("verwalten") || art.equals("geschenk") || art.equals("karte") ? 200 : 410;
            String html = seite(boese.get(art) + "?lang=" + lang, status);
            assertThat(html).as(art).doesNotContain("<script>alert", "<img src=x", "<svg onload", "<b onclick",
                    "</textarea></title>");
            // Dieselben Tags wie mit harmlosem Text: kein einziges "<" kommt aus Name oder Nachricht.
            assertThat(zahl(html, "<")).as(art).isEqualTo(zahl(seite(brav.get(art) + "?lang=" + lang, status), "<"));
            assertThat(zahl(html, "<script")).as(art).isEqualTo(zahl(html, "</script>"));
        }
        // Was da steht, steht als Text da, Platzhalter eingeschlossen.
        assertThat(seite(boese.get("geschenk") + "?lang=" + lang, 200))
                .contains("&lt;script&gt;alert(2)&lt;/script&gt;", "{{nonce}} {{t:pack}} {{#versch}} {0} $1",
                        "&amp;lt;b&amp;gt;", "&quot;&gt;&lt;script&gt;alert(1)");
        // Name des Ladens auf der Auswahlseite und in der Vorschau
        assertThat(seite(offen(s), 200)).doesNotContain("<b onclick")
                .contains("<meta property=\"og:site_name\" content=\"Café &lt;b onclick=x&gt;&quot;Nord&quot;");
    }

    @Test
    void datenblock_istGueltigesJson_undKannSichNichtSelbstSchliessen() throws Exception {
        String json = GuthabenSeiten.alsJson(Map.of("x", "</script><!--&\u2028"));
        assertThat(json).doesNotContain("<", ">", "&", "\u2028");
        assertThat(JSON.readTree(json).get("x").asText()).isEqualTo("</script><!--&\u2028");
        Shop s = laden("Daten");
        karte(s);
        JsonNode d = daten(seite(offen(s) + "?lang=ar", 200));
        assertThat(d.get("sprache").asText()).isEqualTo("ar");
        assertThat(daten(seite(offen(s), 200)).get("sprache").isNull()).isTrue();
    }

    @Test
    void fuelle_liestEingesetztesNichtNochEinmal() {
        assertThat(GuthabenSeiten.fuelle("de", "{{a}}-{{b}}", Map.of("a", "{{b}}$1\\", "b", "x")))
                .isEqualTo("{{b}}$1\\-x");
    }

    /** Der Laden steht gross auf der Seite: vor fremden Worten steht, dass sie von einem Menschen sind. */
    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "ar", "tr"})
    void vorspann_vorJederNachricht(String lang) throws Exception {
        Shop s = laden("Vorspann");
        karte(s);
        String[] mitName = Texts.t(lang, "guthaben.from").split("\\{0}", -1);
        Map<String, String> p = seitenMit(s, "Oma", "Alles Gute"), ohne = seitenMit(s, null, "Alles Gute");
        for (String art : List.of("geschenk", "verwalten", "karte")) {
            assertThat(seite(p.get(art) + "?lang=" + lang, 200)).as(art).containsSubsequence("<div class=\"vorspann\">"
                    + mitName[0] + "<bdi class=\"worte\">Oma</bdi>" + mitName[1] + "</div>", "Alles Gute</div>");
            assertThat(seite(ohne.get(art) + "?lang=" + lang, 200)).as(art).containsSubsequence("<div class=\"vorspann\">"
                    + Texts.t(lang, "guthaben.personal") + "</div>", "Alles Gute</div>");
        }
        // Nur ein Name, keine Nachricht: kein Vorspann vor nichts.
        assertThat(seite(geschenk(s, "Oma", null).verwalten() + "?lang=" + lang, 200)).doesNotContain("class=\"vorspann\"")
                .contains(Texts.t(lang, "guthaben.gift_from").replace("{0}", "<bdi class=\"worte\">Oma</bdi>"));
        for (String key : List.of("pass.balance_gift_label", "pass.balance_gift_from_label")) {
            assertThat(Texts.t(lang, key)).startsWith(
                    Map.of("de", "PERSÖNLICHE NACHRICHT", "en", "PERSONAL MESSAGE", "ar", "رسالة شخصية", "tr", "KİŞİSEL MESAJ").get(lang));
        }
    }

    /** Nur Seiten, die einen Geschenk-Link annehmen, bekommen die Adresse, mit der er anfangen muss. */
    @Test
    void erlaubteAdresse_istDieDerEchtenLinks_auchAufEigenerKundenadresse() throws Exception {
        Shop s = laden("Adresse");
        karte(s);
        try {
            for (String eigene : new String[]{null, "https://karte.beispiel.test"}) {
                com.example.stemplekarte.config.KundenLink.setze(eigene);
                var g = gutscheine.ausstellen(2550, key(), kasse(s));
                var v = gutscheine.verschenken(token(g.url()), "Oma", null);
                for (String pfad : List.of("/g/verwalten/" + token(v.verwaltungsUrl()), "/g/" + token(g.url()), offen(s))) {
                    JsonNode d = daten(hole(HttpMethod.GET, pfad).getContentAsString());
                    assertThat(v.geschenkUrl()).isEqualTo(d.get("basis").asText() + "/geschenk/" + token(v.geschenkUrl()));
                    if (eigene != null) assertThat(d.get("basis").asText()).isEqualTo(eigene);
                }
            }
        } finally {
            com.example.stemplekarte.config.KundenLink.setze(null);
        }
        assertThat(daten(seite("/g/gibtsnicht", 404)).get("basis").isNull()).isTrue();
    }

    @Test
    void nameGehtNicht_400MitCode_gutscheinBleibtOffen() throws Exception {
        Shop s = laden("Name");
        karte(s);
        String pfad = offen(s);
        for (String name : List.of("S.t.a.m.p.i.t", "!!!")) {
            MockHttpServletResponse r = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                    .post(pfad + "/verschenken").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content(JSON.writeValueAsString(Map.of("vonName", name, "nachricht", "Hi")))).andReturn().getResponse();
            assertThat(r.getStatus()).isEqualTo(400);
            assertThat(JSON.readTree(r.getContentAsString()).get("code").asText()).isEqualTo("NAME");
        }
        // Halbes Emoji, wie es JavaScript verschickt.
        assertThat(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(pfad + "/verschenken")
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content("{\"nachricht\":\"a\\ud83d\"}"))
                .andReturn().getResponse().getStatus()).isEqualTo(400);
        seite(pfad, 200);
    }

    // ── Sprachen ────────────────────────────────────────────────────────

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "ar", "tr"})
    void alleSeiten_inDerSprache_ohneFehlendenText(String lang) throws Exception {
        Shop s = laden("Kaffeehaus");
        karte(s);
        List<String> pfade = new ArrayList<>(seitenMit(s, "Oma", "Alles Gute").values());
        pfade.add(offen(s));
        pfade.add("/g/gibtsnicht");
        pfade.add("/geschenk/gibtsnicht");
        pfade.add("/g/verwalten/gibtsnicht");
        pfade.add("/karte-neu/" + karte(laden("Anderer")).getId());
        for (String p : pfade) {
            String html = hole(HttpMethod.GET, p + "?lang=" + lang).getContentAsString();
            assertThat(html).contains("<html" + Texts.htmlAttrs(lang) + ">")
                    .doesNotContain("guthaben.", "{{", "—");
            // {0} steht nur in den Texten, die das Skript selbst fuellt.
            assertThat(html.replaceAll("(?s)<script.*?</script>", "")).doesNotContain("{0}", "{1}");
        }
    }

    @Test
    void ohneWahl_deutsch_undKarteInDerSpracheDesKunden() throws Exception {
        Shop s = laden("Sprache");
        karte(s);
        Geschenk g = geschenk(s, "Oma", "Hi");
        assertThat(seite(g.geschenk(), 200)).contains("lang=\"de\"", "Pack mich in dein Wallet");
        gutscheine.einloesen(token(g.geschenk()), "tr");
        assertThat(seite(kartenseite(karteVon(g.id())), 200)).contains("lang=\"tr\"", "Apple Wallet'a ekle".replace("'", "&#39;"));
    }

    // ── Ansehen aendert nichts ──────────────────────────────────────────

    @Test
    void ansehen_aendertNichts() throws Exception {
        Shop s = laden("Ansehen");
        karte(s);
        String offen = offen(s);
        Geschenk g = geschenk(s, "Oma", "Hi");
        CustomerCard cc = kunde(s, 1000);
        List<String> tabellen = List.of("gutscheine", "guthaben_konten", "guthaben_buchungen", "customer_cards", "customers");
        List<List<Map<String, Object>>> vorher = new ArrayList<>();
        for (String t : tabellen) vorher.add(jdbc.queryForList("select * from " + t + " order by 1"));
        for (String p : List.of(offen, g.kasse(), g.verwalten(), g.geschenk(), kartenseite(cc),
                "/api/customer/" + cc.getCustomer().getId() + "/card/" + cc.getCard().getId() + "/balance")) {
            for (HttpMethod m : List.of(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.GET)) hole(m, p);
        }
        for (int i = 0; i < tabellen.size(); i++) {
            assertThat(jdbc.queryForList("select * from " + tabellen.get(i) + " order by 1").toString())
                    .as(tabellen.get(i)).isEqualTo(vorher.get(i).toString());
        }
        assertThat(gutscheinRepo.findById(g.id()).orElseThrow().getStatus()).isEqualTo(GutscheinStatus.VERSCHENKT);
        // Und die Knoepfe gehen danach noch.
        gutscheine.einloesen(token(g.geschenk()), null);
        stimmt(karteVon(g.id()), 2550);
    }

    // ── Kopfzeilen und Vorschau ─────────────────────────────────────────

    @Test
    void jedeAntwort_ohneSpeichern_ohneReferrer_ohneSuchmaschine() throws Exception {
        Shop s = laden("Kopf");
        karte(s);
        List<String> pfade = new ArrayList<>(seitenMit(s, "Oma", "Hi").values());
        pfade.add(offen(s));
        pfade.add("/geschenk/gibtsnicht");
        for (String p : pfade) {
            MockHttpServletResponse r = hole(HttpMethod.GET, p);
            String html = r.getContentAsString();
            assertThat(r.getHeader("Cache-Control")).isEqualTo("no-store");
            assertThat(r.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
            assertThat(r.getHeader("X-Robots-Tag")).contains("noindex");
            assertThat(r.getContentType()).startsWith("text/html");
            assertThat(html).contains("<meta name=\"robots\" content=\"noindex, nofollow\">",
                    "<meta name=\"referrer\" content=\"no-referrer\">");
            // Nur Skripte mit dem Einmal-Schluessel laufen, also darf es keine anderen geben.
            String csp = r.getHeader("Content-Security-Policy");
            Matcher m = Pattern.compile("script-src 'nonce-([A-Za-z0-9_-]{22})'").matcher(csp);
            assertThat(m.find()).isTrue();
            assertThat(csp).contains("default-src 'none'", "frame-ancestors 'none'");
            assertThat(html.replace("<script nonce=\"" + m.group(1) + "\">", "")
                    .replace("<script type=\"application/json\" id=\"daten\">", "")).doesNotContain("<script");
            assertThat(html).doesNotContainPattern("<[a-z][^>]* on[a-z]+=");
            assertThat(hole(HttpMethod.GET, p).getHeader("Content-Security-Policy")).isNotEqualTo(csp);
            // Nichts von fremden Servern: keine Schrift, kein Skript, kein Stil.
            assertThat(html).doesNotContain("<link", "@import", "@font-face", " src=\"http:");
        }
    }

    @Test
    void vorschau_ohneBetragNameUndNachricht() throws Exception {
        Shop s = laden("Vorschau");
        karte(s);
        for (Map.Entry<String, String> e : seitenMit(s, "Geheimname", "Geheimnachricht").entrySet()) {
            for (String lang : SPRACHEN) {
                String html = hole(HttpMethod.GET, e.getValue() + "?lang=" + lang).getContentAsString();
                String kopf = html.substring(0, html.indexOf("<style>"));
                assertThat(kopf).as(e.getKey()).contains("og:title", "og:description", "Vorschau")
                        .doesNotContain("Geheim", "25,50", "25.50", "€");
            }
        }
    }

    // ── Inhalt der Seiten ───────────────────────────────────────────────

    @Test
    void auswahl_sicherheitsblockMitAllenVierSaetzen_direktNachDenKnoepfen() throws Exception {
        Shop s = laden("Auswahl");
        karte(s);
        String html = seite(offen(s), 200);
        assertThat(html).contains("25,50 €", "maxlength=\"40\"", "maxlength=\"300\"").containsSubsequence(
                "id=\"fuer-mich\"", "id=\"verschenken\"", "Bitte kurz lesen",
                "Dieser QR-Code geht nur einmal. Danach ist er für alle anderen wertlos.",
                "Der Geschenk-Link geht auch nur einmal.", "Falsche Person?", "wie auf Bargeld");
    }

    @Test
    void geschenk_zeigtAllesAuchOhneSkript_mitArabischemNamenSauber() throws Exception {
        Shop s = laden("Café Nord");
        karte(s);
        String html = seite(geschenk(s, "سارة", "كل عام وأنت بخير").geschenk(), 200);
        String rumpf = html.substring(html.indexOf("<main"));
        assertThat(rumpf).contains("كل عام وأنت بخير", "<bdi class=\"worte\">سارة</bdi>", "25,50 €", "Café Nord",
                "Pack mich in dein Wallet", "<noscript>");
        // Das Papier deckt nur zu, wenn das Skript laeuft: die Klasse "zu" setzt erst das Skript.
        assertThat(html).contains("<html" + Texts.htmlAttrs("de") + ">");
        // Ohne Worte bleibt eine Ueberschrift.
        assertThat(seite(geschenk(s, null, null).geschenk(), 200))
                .contains("<h1 id=\"anfang\" tabindex=\"-1\">Ein Geschenk für dich</h1>");
        assertThat(seite(geschenk(s, "Oma", null).geschenk(), 200))
                .contains("Ein Geschenk von <bdi class=\"worte\">Oma</bdi></h1>");
    }

    @Test
    void verwalten_jederZustandBietetNurWasGeht() throws Exception {
        Shop s = laden("Verwalten");
        karte(s);
        Map<String, String> p = seitenMit(s, "Oma", "Hi");
        assertThat(seite(p.get("verwalten"), 200)).contains("Dein Geschenk ist eingepackt", "id=\"sperren-ja\"",
                "id=\"neu-ja\"", "id=\"selbst-ja\"", "Noch nicht abgeholt");
        assertThat(seite(p.get("verwalten gesperrt"), 200)).contains("Der Link ist gesperrt", "id=\"neu-direkt\"",
                "id=\"selbst-ja\"").doesNotContain("id=\"sperren-ja\"", "id=\"mit-link\"");
        assertThat(seite(p.get("verwalten abgeholt"), 200)).contains("Dein Geschenk wurde abgeholt")
                .doesNotContain("id=\"sperren-ja\"", "id=\"neu-ja\"", "id=\"selbst-ja\"", "Alles Gute");
    }

    @Test
    void kartenseite_standBuchungenUndWallet() throws Exception {
        Shop s = laden("Karte");
        karte(s);
        Geschenk g = geschenk(s, "Oma", "Kauf dir was Schönes");
        gutscheine.einloesen(token(g.geschenk()), null);
        CustomerCard cc = karteVon(g.id());
        abbuchen(s, cc, 450);
        String html = seite(kartenseite(cc), 200);
        assertThat(html).contains("21,00 €", "+25,50 €", "-4,50 €", "Bezahlt", "Kauf dir was Schönes", "id='inapp'",
                "/api/customer/" + cc.getCustomer().getId() + "/card/" + cc.getCard().getId() + "/apple-pass");
        // "#neu" in der Adresse blendet den Hinweis ein. Hiesse ein Element so, spraenge der Browser dorthin.
        assertThat(html).contains("id=\"willkommen\"").doesNotContain("id=\"neu\"");
        // Datum und Uhrzeit drehen sich auf der arabischen Seite sonst um.
        assertThat(html).containsPattern("<span class=\"wann\"><bdi dir=\"ltr\">\\d\\d\\.\\d\\d\\.\\d{4}, \\d\\d:\\d\\d</bdi>");
        MockHttpServletResponse r = hole(HttpMethod.GET, "/api/customer/" + cc.getCustomer().getId() + "/card/"
                + cc.getCard().getId() + "/balance");
        assertThat(r.getHeader("Cache-Control")).contains("no-store");
        JsonNode j = JSON.readTree(r.getContentAsString());
        assertThat(j.get("standCents").asLong()).isEqualTo(2100);
        assertThat(j.get("standText").asText()).isEqualTo("21,00 €");
        assertThat(j.get("buchungen")).hasSize(2);
        assertThat(j.toString()).doesNotContain("Schönes", "Oma");
    }

    @Test
    void guthabenkarteDesKunden_fehlt_istNichtGefunden_undEntstehtNicht() throws Exception {
        Shop s = laden("Fehlt");
        Card c = karte(s);
        Customer fremd = customers.save(Customer.create("X", UUID.randomUUID() + "@test.invalid"));
        long vorher = customerCards.count();
        String api = "/api/customer/" + fremd.getId() + "/card/" + c.getId();
        seite("/karte/" + fremd.getId() + "/" + c.getId(), 404);
        assertThat(hole(HttpMethod.GET, api + "/stream").getStatus()).isEqualTo(404);
        assertThat(hole(HttpMethod.GET, api + "/balance").getStatus()).isEqualTo(404);
        assertThat(customerCards.count()).isEqualTo(vorher);
        // Der Stand einer Stempelkarte geht ueber diese Adresse nicht.
        CustomerCard stempel = stempelkunde(s);
        assertThat(hole(HttpMethod.GET, "/api/customer/" + stempel.getCustomer().getId() + "/card/"
                + stempel.getCard().getId() + "/balance").getStatus()).isEqualTo(404);
    }

    @Test
    void anmeldeseite_sagtAnDerKasse_auchOhneMailPflicht() throws Exception {
        Shop s = laden("Anmelden");
        Card c = karte(s);
        assertThat(seite("/karte-neu/" + c.getId(), 200)).contains("Diese Karte bekommst du an der Kasse")
                .doesNotContain("<form", "<input");
        s.updateAnmeldungOhneMail(true);
        shops.save(s);
        assertThat(seite("/karte-neu/" + c.getId() + "?lang=en", 200)).doesNotContain("<form", "<input")
                .contains(Texts.t("en", "guthaben.till_title"));
    }

    // ── Fehlerseiten ────────────────────────────────────────────────────

    @Test
    void fehler_sindFreundlicheSeiten_mitDemRichtigenGrund() throws Exception {
        Shop s = laden("Fehler");
        karte(s);
        Map<String, String> p = seitenMit(s, "Oma", "Hi");
        assertThat(seite(p.get("kasse verwendet"), 410)).contains("Dieser QR-Code wurde schon benutzt");
        assertThat(seite(p.get("geschenk verwendet"), 410)).contains("Dieses Geschenk wurde schon abgeholt")
                .doesNotContain("25,50", "Oma");
        assertThat(seite(p.get("geschenk gesperrt"), 410)).contains("Dieser Link wurde gesperrt")
                .doesNotContain("25,50", "Oma");
        assertThat(daten(seite(p.get("geschenk verwendet"), 410)).get("weiter").asBoolean()).isTrue();
        assertThat(daten(seite(p.get("geschenk gesperrt"), 410)).get("weiter").asBoolean()).isFalse();
        for (String pfad : List.of("/g/", "/g/verwalten/", "/geschenk/")) {
            assertThat(seite(pfad + "A".repeat(43), 404)).contains("Diesen Link gibt es nicht");
        }

        String code = offen(s);
        Geschenk alt = geschenk(s, "Oma", "Hi");
        jdbc.update("update gutscheine set kassen_code_bis = ? where kassen_code_bis > ? and shop_id = ?",
                java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(60)),
                java.sql.Timestamp.from(java.time.Instant.now()), s.getId());
        assertThat(seite(code, 410)).contains("Dieser QR-Code ist abgelaufen", "Dein Geld ist nicht weg");
        jdbc.update("update gutscheine set gueltig_bis = ? where shop_id = ?", java.sql.Date.valueOf("2020-12-31"), s.getId());
        // Jetzt hilft auch kein neuer Code: das Guthaben selbst ist abgelaufen.
        for (String pfad : List.of(code, alt.geschenk())) {
            assertThat(seite(pfad, 410)).contains("Dieses Geschenk ist abgelaufen", "31.12.2020")
                    .doesNotContain("Dein Geld ist nicht weg");
        }
        assertThat(seite(alt.verwalten(), 200)).contains("Dieses Geschenk ist abgelaufen")
                .doesNotContain("id=\"sperren-ja\"", "id=\"selbst-ja\"");
    }

    @Test
    void zuVieleAnfragen_seiteUndKnopfMit429() throws Exception {
        for (int i = 0; i < 300; i++) hole(HttpMethod.GET, "/geschenk/x");
        assertThat(seite("/geschenk/x?lang=tr", 429)).contains("lang=\"tr\"", Texts.t("tr", "guthaben.busy_title"),
                "id=\"neu-laden\"");
        for (int i = 0; i < 60; i++) hole(HttpMethod.POST, "/geschenk/x/einloesen");
        assertThat(hole(HttpMethod.POST, "/geschenk/x/einloesen").getStatus()).isEqualTo(429);
    }

    @Test
    void schluesselStehenNichtImLog(CapturedOutput log) throws Exception {
        Shop s = laden("Log");
        karte(s);
        List<String> pfade = new ArrayList<>(seitenMit(s, "Oma", "Hi").values());
        pfade.add(offen(s));
        for (String p : pfade) {
            hole(HttpMethod.GET, p);
            if (!p.startsWith("/karte/")) assertThat(log.getAll()).doesNotContain(token(p));
        }
    }

    // ── Loeschen ────────────────────────────────────────────────────────

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "ar", "tr"})
    void loeschen_warntMitDemBetrag_aufDerSeiteUndInDerMail(String lang) throws Exception {
        Shop cafe = laden("Café <Nord>"), imbiss = laden("Imbiss");
        karte(cafe);
        CustomerCard cc = kunde(cafe, 2550);
        customerCards.save(CustomerCard.create(customers.findById(cc.getCustomer().getId()).orElseThrow(),
                cards.save(Card.create(imbiss, "Kaffee", "x", 10, "Kaffee"))));
        Customer k = customers.findById(cc.getCustomer().getId()).orElseThrow();
        k.setLanguage(lang);
        customers.save(k);
        String betrag = "<bdi dir=\"ltr\">" + com.example.stemplekarte.service.Geld.text(lang, 2550) + "</bdi>";
        String jeLaden = Texts.t(lang, "guthaben.delete_shop", "<bdi>Café &lt;Nord&gt;</bdi>", betrag);

        // Die erste Seite verraet nichts: sie antwortet jedem gleich.
        assertThat(seite("/mail/delete-request?c=" + k.getId(), 200)).doesNotContain(betrag);
        assertThat(mvc.perform(MockMvcRequestBuilders.post("/mail/delete-request").param("c", k.getId())
                .param("s", imbiss.getId())).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain(betrag);
        ArgumentCaptor<String> warnung = ArgumentCaptor.forClass(String.class);
        verify(mail).sendDeletionMail(any(), eq(imbiss.getId()), warnung.capture());
        assertThat(warnung.getValue()).isEqualTo(jeLaden);

        // Beim Imbiss liegt kein Geld: die Warnung steht nur beim Knopf "alles".
        String auswahl = seite("/mail/delete-confirm?token="
                + customers.findById(k.getId()).orElseThrow().getDeleteToken(), 200);
        assertThat(auswahl).contains(Texts.t(lang, "guthaben.delete_all", betrag)).doesNotContain(jeLaden);
        k = customers.findById(k.getId()).orElseThrow();
        k.startDeletion(cafe.getId());
        customers.save(k);
        assertThat(seite("/mail/delete-confirm?token=" + k.getDeleteToken(), 200))
                .contains(jeLaden, Texts.t(lang, "guthaben.delete_all", betrag));
    }

    // ── Farben ──────────────────────────────────────────────────────────

    /** Jede Ladenfarbe muss lesbar bleiben, hell und dunkel, auch Weiss, Schwarz und Neongelb. */
    @Test
    void farben_immerLesbar() {
        for (int r = 0; r < 256; r += 51) for (int g = 0; g < 256; g += 51) for (int b = 0; b < 256; b += 51) {
            String farbe = String.format("#%02X%02X%02X", r, g, b);
            for (var f : List.of(GuthabenFarben.hell(farbe), GuthabenFarben.dunkel(farbe))) {
                assertThat(GuthabenFarben.kontrast(f.text(), f.grund())).as(farbe).isGreaterThan(7);
                assertThat(GuthabenFarben.kontrast(f.leise(), f.grund())).as(farbe).isGreaterThan(4.5);
                assertThat(GuthabenFarben.kontrast(f.leise(), f.flaeche())).as(farbe).isGreaterThan(4.5);
                assertThat(GuthabenFarben.kontrast(f.knopf(), f.flaeche())).as(farbe).isGreaterThanOrEqualTo(3);
            }
        }
        assertThat(GuthabenFarben.css("red;}body{display:none", "</style><script>"))
                .doesNotContain("display", "script").contains("--papier:#");
        assertThat(GuthabenFarben.papier("#abc")).isEqualToIgnoringCase("#aabbcc");
    }

    private static JsonNode daten(String html) throws Exception {
        Matcher m = Pattern.compile("(?s)<script type=\"application/json\" id=\"daten\">(.*?)</script>").matcher(html);
        assertThat(m.find()).isTrue();
        return JSON.readTree(m.group(1));
    }

    private static int zahl(String text, String stueck) { return text.split(Pattern.quote(stueck), -1).length - 1; }
}
