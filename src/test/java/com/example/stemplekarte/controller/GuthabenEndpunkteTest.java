package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.GuthabenRegeln;
import com.example.stemplekarte.service.GuthabenTestBasis;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Guthaben durch die ECHTE Filterkette: Scanner, Dashboard, Admin und die
 * offenen Kunden-Adressen. Haelt fest, welche Felder Scanner und Dashboard
 * bekommen (die App liest sie), wer 403 bekommt (Tablet nie, Aushilfe nicht
 * beim Zuruecknehmen), und dass verbrauchte Links 410 mit code melden.
 */
@ExtendWith(OutputCaptureExtension.class)
class GuthabenEndpunkteTest extends GuthabenTestBasis {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired private MockMvc mvc;
    @Autowired private StaffTokenRepository staff;
    @Autowired private JwtService jwt;
    @Autowired private com.example.stemplekarte.repository.WebhookEreignisRepository webhooks;

    private String geraet(Shop s, String rolle) { return staff.save(StaffToken.create(s, "Kasse 1", rolle)).getToken(); }

    private String inhaber(Shop s) { return "Bearer " + jwt.generateToken(s.getId(), s.getEmail()); }

    private String admin() { return "Bearer " + jwt.generateAdminToken(); }

    private static String json(Object... paare) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < paare.length; i += 2) m.put((String) paare[i], paare[i + 1]);
        return JSON.writeValueAsString(m);
    }

    private ResultActions scanner(String geraet, String pfad, Object... body) throws Exception {
        MockHttpServletRequestBuilder r = post("/api/guthaben" + pfad).contentType(MediaType.APPLICATION_JSON)
                .content(json(body));
        if (geraet != null) r.header("X-Staff-Token", geraet);
        return mvc.perform(r);
    }

    private static JsonNode body(ResultActions r) throws Exception {
        return JSON.readTree(r.andReturn().getResponse().getContentAsString());
    }

    @Test
    void scanner_derGanzeWeg() throws Exception {
        Shop s = laden("Scanner");
        karte(s);
        String g = geraet(s, StaffToken.ROLLE_MITARBEITER);
        mvc.perform(get("/api/guthaben/info").header("X-Staff-Token", g)).andExpect(status().isOk())
                .andExpect(jsonPath("$.aktiv").value(true));
        JsonNode gutschein = body(scanner(g, "/gutscheine", "name", "Kim Muster", "amountCents", 5000, "idempotencyKey", key())
                .andExpect(status().isOk()).andExpect(jsonPath("$.betragCents").value(5000))
                .andExpect(jsonPath("$.codeBis").isNotEmpty()));
        String id = gutschein.get("id").asText();
        mvc.perform(get("/api/guthaben/gutscheine/" + id).header("X-Staff-Token", g))
                .andExpect(jsonPath("$.status").value("OFFEN"));
        mvc.perform(post("/g/" + token(gutschein.get("url").asText()) + "/fuer-mich"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.url").value(containsString("/g/karte/")));
        mvc.perform(get("/api/guthaben/gutscheine/" + id).header("X-Staff-Token", g))
                .andExpect(jsonPath("$.status").value("EINGELOEST"));

        CustomerCard cc = karteVon(id);
        scanner(g, "/stand", "qrPayload", qr(cc)).andExpect(status().isOk())
                .andExpect(jsonPath("$.standCents").value(5000));
        scanner(g, "/aufladen", "qrPayload", qr(cc), "amountCents", 1000, "idempotencyKey", key())
                .andExpect(status().isOk()).andExpect(jsonPath("$.standCents").value(6000))
                .andExpect(jsonPath("$.hinweis").isNotEmpty());
        String k = key();
        JsonNode ab = body(scanner(g, "/abbuchen", "qrPayload", qr(cc), "amountCents", 250, "idempotencyKey", k)
                .andExpect(status().isOk()).andExpect(jsonPath("$.standCents").value(5750)));
        scanner(g, "/abbuchen", "qrPayload", qr(cc), "amountCents", 250, "idempotencyKey", k)
                .andExpect(status().isOk()).andExpect(jsonPath("$.standCents").value(5750));
        scanner(g, "/abbuchen", "qrPayload", qr(cc), "amountCents", 251, "idempotencyKey", k)
                .andExpect(status().isConflict());
        scanner(g, "/abbuchen", "qrPayload", qr(cc), "amountCents", 99999, "idempotencyKey", key())
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(containsString("57,50 €")));
        scanner(g, "/storno", "qrPayload", qr(cc), "bookingId", ab.at("/letzteBuchung/id").asText(),
                "idempotencyKey", key()).andExpect(status().isOk()).andExpect(jsonPath("$.standCents").value(6000));
        scanner(g, "/kartenlink", "qrPayload", qr(cc)).andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value(org.hamcrest.Matchers.endsWith(kartenseite(cc))));
        stimmt(cc, 6000);
    }

    @Test
    void verlaufUndVorgang_fuerEinenOffenenVorgang() throws Exception {
        Shop s = laden("Verlauf"), fremd = laden("Fremd");
        karte(s);
        CustomerCard cc = kunde(s, 5000);
        String g = geraet(s, StaffToken.ROLLE_AUSHILFE), ab = key(), verkauf = key(), nie = key();
        for (int i = 0; i < 11; i++) abbuchen(s, cc, 100);
        guthaben.abbuchen(qr(cc), 50, ab, kasse(s));
        var gs = gutscheine.ausstellen(700, "Kim Muster", verkauf, kasse(s));

        // Vorsatz klein, wie ihn manche Leser liefern. Die Kasse sieht 10 Buchungen,
        // die Aushilfe nur die letzte: in derselben Form, damit ihre Anzeige gleich bleibt.
        String kasse = geraet(s, StaffToken.ROLLE_MITARBEITER);
        for (String[] wer : new String[][]{{kasse, "10"}, {g, "1"}}) {
            JsonNode v = body(scanner(wer[0], "/verlauf", "qrPayload", "sg:" + qr(cc).substring(3)).andExpect(status().isOk()));
            assertThat(v.get("buchungen")).hasSize(Integer.parseInt(wer[1]));
            assertThat(v.at("/buchungen/0").fieldNames()).toIterable()
                    .containsExactly("id", "art", "deltaCents", "createdAt", "staffLabel", "storniertAm");
            assertThat(v.at("/buchungen/0/deltaCents").asLong()).isEqualTo(-50);
            assertThat(v.at("/buchungen/0/staffLabel").asText()).isEqualTo("Kasse 1");
        }

        scanner(kasse, "/vorgang", "idempotencyKey", ab).andExpect(status().isOk())
                .andExpect(jsonPath("$.gebucht").value(true)).andExpect(jsonPath("$.art").value("ABBUCHUNG"))
                .andExpect(jsonPath("$.amountCents").value(-50)).andExpect(jsonPath("$.storniert").value(false));
        scanner(kasse, "/vorgang", "idempotencyKey", verkauf).andExpect(jsonPath("$.art").value("GUTSCHEIN_VERKAUF"))
                .andExpect(jsonPath("$.id").value(gs.id()));
        gutscheine.stornierenLaden(gs.id(), s);
        scanner(kasse, "/vorgang", "idempotencyKey", verkauf).andExpect(jsonPath("$.storniert").value(true));
        scanner(kasse, "/vorgang", "idempotencyKey", nie).andExpect(status().isOk()).andExpect(jsonPath("$.gebucht").value(false));
        scanner(kasse, "/vorgang", "idempotencyKey", "kurz").andExpect(status().isBadRequest());
        // Die Aushilfe: fremde Vorgaenge ohne Auskunft (gebucht null, nie false: sonst sendet
        // der Scanner nach), unbekannte wie bisher false, ihre eigene Abbuchung schon.
        for (String fremderKey : new String[]{ab, verkauf}) {
            scanner(g, "/vorgang", "idempotencyKey", fremderKey).andExpect(status().isOk())
                    .andExpect(jsonPath("$.gebucht").value(org.hamcrest.Matchers.nullValue()))
                    .andExpect(jsonPath("$.code").value("FREMDES_GERAET"))
                    .andExpect(jsonPath("$.id").doesNotExist()).andExpect(jsonPath("$.amountCents").doesNotExist());
        }
        scanner(g, "/vorgang", "idempotencyKey", nie).andExpect(jsonPath("$.gebucht").value(false))
                .andExpect(jsonPath("$.code").doesNotExist());
        String eigene = key();
        scanner(g, "/abbuchen", "qrPayload", qr(cc), "amountCents", 30, "idempotencyKey", eigene).andExpect(status().isOk());
        scanner(g, "/vorgang", "idempotencyKey", eigene).andExpect(jsonPath("$.gebucht").value(true))
                .andExpect(jsonPath("$.amountCents").value(-30));
        scanner(g, "/verlauf", "qrPayload", qr(cc)).andExpect(jsonPath("$.buchungen.length()").value(1))
                .andExpect(jsonPath("$.buchungen[0].deltaCents").value(-30));
        // Ein anderer Laden sieht davon nichts.
        String anderes = geraet(fremd, StaffToken.ROLLE_MITARBEITER);
        scanner(anderes, "/vorgang", "idempotencyKey", ab).andExpect(jsonPath("$.gebucht").value(false));
        scanner(anderes, "/verlauf", "qrPayload", qr(cc)).andExpect(status().isBadRequest());
    }

    @Test
    void rollen_tabletNie_aushilfeNichtStorno_ohneZugang401() throws Exception {
        Shop s = laden("Rollen");
        karte(s);
        CustomerCard cc = kunde(s, 5000);
        String tablet = geraet(s, StaffToken.ROLLE_KIOSK), hilfe = geraet(s, StaffToken.ROLLE_AUSHILFE);
        for (String pfad : new String[]{"/stand", "/verlauf", "/vorgang", "/aufladen", "/abbuchen", "/storno", "/kartenlink", "/gutscheine"}) {
            Object[] b = {"qrPayload", qr(cc), "amountCents", 100, "idempotencyKey", key(), "bookingId", "x"};
            scanner(tablet, pfad, b).andExpect(status().isForbidden());
            scanner(null, pfad, b).andExpect(status().isUnauthorized());
        }
        mvc.perform(get("/api/guthaben/info").header("X-Staff-Token", tablet)).andExpect(status().isForbidden());
        JsonNode ab = body(scanner(hilfe, "/abbuchen", "qrPayload", qr(cc), "amountCents", 100, "idempotencyKey", key())
                .andExpect(status().isOk()));
        scanner(hilfe, "/storno", "qrPayload", qr(cc), "bookingId", ab.at("/letzteBuchung/id").asText(),
                "idempotencyKey", key()).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(GuthabenRegeln.NUR_ABBUCHEN_TEXT));
        // Beim Guthaben darf die Aushilfe auch abbuchen: nicht der Stempel-Text "darf nur stempeln".
        for (String pfad : new String[]{"/kartenlink", "/aufladen", "/gutscheine"}) {
            scanner(hilfe, pfad, "qrPayload", qr(cc), "amountCents", 100, "idempotencyKey", key()).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value(GuthabenRegeln.NUR_ABBUCHEN_TEXT));
        }
        assertThat(GuthabenRegeln.NUR_ABBUCHEN_TEXT).isNotEqualTo(StaffToken.NUR_MITARBEITER_TEXT);
        mvc.perform(get("/api/guthaben/info").header("X-Staff-Token", hilfe)).andExpect(status().isOk())
                .andExpect(jsonPath("$.rechte.abbuchen").value(true)).andExpect(jsonPath("$.rechte.aufladen").value(false))
                .andExpect(jsonPath("$.rechte.verkaufen").value(false)).andExpect(jsonPath("$.rechte.zuruecknehmen").value(false))
                .andExpect(jsonPath("$.rechte.neuerCode").value(false)).andExpect(jsonPath("$.rechte.kartenlink").value(false));
        stimmt(cc, 4900);
    }

    @Test
    void gesperrterLaden_aufladen402_abbuchen200() throws Exception {
        Shop s = laden("Gesperrt");
        karte(s);
        CustomerCard cc = kunde(s, 5000);
        String g = geraet(s, StaffToken.ROLLE_MITARBEITER);
        s.setTestBis(Instant.now().minus(Duration.ofDays(Shop.SCHONFRIST_TAGE + 1)));
        shops.save(s);
        scanner(g, "/aufladen", "qrPayload", qr(cc), "amountCents", 100, "idempotencyKey", key())
                .andExpect(status().isPaymentRequired()).andExpect(jsonPath("$.code").value("TEST_VORBEI"));
        scanner(g, "/abbuchen", "qrPayload", qr(cc), "amountCents", 100, "idempotencyKey", key())
                .andExpect(status().isOk());
        s.setGuthabenAktiv(false);
        shops.save(s);
        scanner(g, "/aufladen", "qrPayload", qr(cc), "amountCents", 100, "idempotencyKey", key())
                .andExpect(status().isNotFound());
        scanner(g, "/abbuchen", "qrPayload", qr(cc), "amountCents", 100, "idempotencyKey", key())
                .andExpect(status().isOk());
        mvc.perform(get("/api/shop/guthaben/uebersicht").header("Authorization", inhaber(s)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.aktiv").value(false))
                .andExpect(jsonPath("$.offenCents").value(4800))
                .andExpect(jsonPath("$.verkauftMonatCents").value(5000));
    }

    @Test
    void kunde_verschenkenSperrenNeuerLinkEinloesen_410MitCode(CapturedOutput log) throws Exception {
        Shop s = laden("Kunde");
        karte(s);
        var g = gutscheine.ausstellen(2500, "Kim Muster", key(), kasse(s));
        String kasse = token(g.url());
        JsonNode v = body(mvc.perform(post("/g/" + kasse + "/verschenken").contentType(MediaType.APPLICATION_JSON)
                .content(json("vonName", "Oma", "nachricht", "Alles Gute"))).andExpect(status().isOk()));
        String verwalten = token(v.get("verwaltungsUrl").asText()), geschenk = token(v.get("geschenkUrl").asText());
        mvc.perform(post("/g/" + kasse + "/fuer-mich")).andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("VERWENDET"));
        mvc.perform(post("/g/verwalten/" + verwalten + "/sperren")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("GESPERRT"));
        mvc.perform(post("/geschenk/" + geschenk + "/einloesen")).andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("GESPERRT"));
        String neu = token(body(mvc.perform(post("/g/verwalten/" + verwalten + "/neuer-link"))
                .andExpect(status().isOk())).get("geschenkUrl").asText());
        mvc.perform(post("/geschenk/" + geschenk + "/einloesen")).andExpect(status().isNotFound());
        mvc.perform(post("/geschenk/" + neu + "/einloesen").contentType(MediaType.APPLICATION_JSON)
                .content(json("language", "en"))).andExpect(status().isOk());
        mvc.perform(post("/g/verwalten/" + verwalten + "/fuer-mich")).andExpect(status().isGone());
        stimmt(karteVon(g.id()), 2500);
        for (String t : new String[]{kasse, verwalten, geschenk, neu}) assertThat(log.getAll()).doesNotContain(t);
    }

    @Test
    void dashboard_karteAnlegen_listen_undNurDerInhaber() throws Exception {
        Shop s = laden("Dashboard");
        MockHttpServletRequestBuilder anlegen = post("/api/shop/cards/balance").contentType(MediaType.APPLICATION_JSON)
                .content(json("name", "Guthaben", "description", "Guthabenkarte", "colorBackground", "#112233"));
        mvc.perform(anlegen.header("Authorization", inhaber(s))).andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("BALANCE")).andExpect(jsonPath("$.guthabenAktiv").value(true));
        mvc.perform(get("/api/shop/me").header("Authorization", inhaber(s)))
                .andExpect(jsonPath("$.guthabenAktiv").value(true));
        CustomerCard cc = kunde(s, 5000);
        var g = gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s));
        gutscheine.verschenken(token(g.url()), "Oma", "Streng privat");
        String liste = mvc.perform(get("/api/shop/guthaben/gutscheine").header("Authorization", inhaber(s)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items[0].kassenCodeBis").exists())
                .andExpect(jsonPath("$.items[0].status").value("VERSCHENKT"))
                .andReturn().getResponse().getContentAsString();
        assertThat(liste).doesNotContain("Oma").doesNotContain("privat").doesNotContainIgnoringCase("hash");
        mvc.perform(get("/api/shop/guthaben/buchungen").header("Authorization", inhaber(s)))
                .andExpect(jsonPath("$.items[0].standDanachCents").value(5000))
                .andExpect(jsonPath("$.items[0].cardName").value("Guthaben"))
                .andExpect(jsonPath("$.items[0].customerCardId").value(cc.getId()));
        mvc.perform(post("/api/shop/guthaben/gutscheine/" + g.id() + "/neuer-code").header("Authorization", inhaber(s)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.url").value(containsString("/g/")));
        Shop fremd = laden("Fremd");
        mvc.perform(post("/api/shop/guthaben/gutscheine/" + g.id() + "/neuer-code").header("Authorization", inhaber(fremd)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/shop/guthaben/uebersicht").header("X-Staff-Token", geraet(s, StaffToken.ROLLE_MITARBEITER)))
                .andExpect(status().isForbidden());
    }

    /** Das verspricht die Mail zum Konto-Loeschen: kein neues Geld, aber abbuchen und stornieren gehen weiter. */
    @Test
    void loeschungBeantragt_aufladen402_abbuchenUndStornoGehen() throws Exception {
        Shop s = laden("Loeschung");
        karte(s);
        var cc = kunde(s, 1000);
        String g = geraet(s, StaffToken.ROLLE_MITARBEITER);
        String a = gutscheine.ausstellen(500, "Kim Muster", key(), kasse(s)).id();
        String b = gutscheine.ausstellen(600, "Kim Muster", key(), kasse(s)).id();
        s.loeschungBeantragen(Instant.now());
        shops.save(s);
        scanner(g, "/aufladen", "qrPayload", qr(cc), "amountCents", 500, "idempotencyKey", key())
                .andExpect(status().isPaymentRequired());
        scanner(g, "/abbuchen", "qrPayload", qr(cc), "amountCents", 1000, "idempotencyKey", key())
                .andExpect(status().isOk());
        scanner(g, "/gutscheine/" + a + "/storno").andExpect(status().isOk());
        mvc.perform(post("/api/shop/guthaben/gutscheine/" + b + "/storno").header("Authorization", inhaber(s)))
                .andExpect(status().isOk());
        assertThat(guthaben.offenCents(s.getId())).isZero();
    }

    private void verkaufGesperrt(Shop s, CustomerCard cc, String cardId) throws Exception {
        String g = geraet(s, StaffToken.ROLLE_MITARBEITER);
        scanner(g, "/gutscheine", "name", "Kim Muster", "amountCents", 500, "idempotencyKey", key()).andExpect(status().isPaymentRequired());
        scanner(g, "/aufladen", "qrPayload", qr(cc), "amountCents", 500, "idempotencyKey", key())
                .andExpect(status().isPaymentRequired());
        mvc.perform(get("/api/guthaben/info").header("X-Staff-Token", g)).andExpect(status().isOk())
                .andExpect(jsonPath("$.aktiv").value(false))
                .andExpect(jsonPath("$.cardId").value(cardId)).andExpect(jsonPath("$.cardName").value("Guthaben"));
        scanner(g, "/stand", "qrPayload", qr(cc)).andExpect(status().isOk())
                .andExpect(jsonPath("$.darfAufladen").value(false));
        scanner(g, "/kartenlink", "qrPayload", qr(cc)).andExpect(status().isOk());
        String b = body(scanner(g, "/abbuchen", "qrPayload", qr(cc), "amountCents", 100, "idempotencyKey", key())
                .andExpect(status().isOk())).at("/letzteBuchung/id").asText();
        scanner(g, "/storno", "qrPayload", qr(cc), "bookingId", b, "idempotencyKey", key()).andExpect(status().isOk());
    }

    /** Der Scanner blendet "Gutschein verkaufen" nach info.aktiv aus: genau dann false, wenn Verkaufen 402 gaebe. */
    @Test
    void info_aktivNurWennDerLadenVerkaufenDarf() throws Exception {
        Shop test = laden("Testphase"), zahlung = laden("Zahlung"), loeschung = laden("Antrag");
        for (Shop s : new Shop[]{test, zahlung, loeschung}) {
            String cardId = karte(s).getId();
            CustomerCard cc = kunde(s, 1000);
            String g = geraet(s, StaffToken.ROLLE_MITARBEITER);
            // In der Schonfrist ist noch nichts gesperrt.
            s.setTestBis(Instant.now().minus(Duration.ofDays(1)));
            shops.save(s);
            mvc.perform(get("/api/guthaben/info").header("X-Staff-Token", g)).andExpect(jsonPath("$.aktiv").value(true));
            scanner(g, "/stand", "qrPayload", qr(cc)).andExpect(jsonPath("$.darfAufladen").value(true));

            if (s == test) s.setTestBis(Instant.now().minus(Duration.ofDays(Shop.SCHONFRIST_TAGE + 1)));
            if (s == zahlung) org.springframework.test.util.ReflectionTestUtils.setField(s, "zahlungGesperrtAb",
                    Instant.now().minus(Duration.ofDays(Shop.SCHONFRIST_TAGE + 1)));
            if (s == loeschung) s.loeschungBeantragen(Instant.now());
            shops.save(s);
            verkaufGesperrt(s, cc, cardId);
        }
    }

    /** Wer Euro statt Cent oder Text schickt, wird abgewiesen statt still umgerechnet. */
    @Test
    void betragNurAlsGanzeZahl_sonst400OhneBuchung() throws Exception {
        Shop s = laden("Cents");
        karte(s);
        CustomerCard cc = kunde(s, 5000);
        String g = geraet(s, StaffToken.ROLLE_MITARBEITER);
        String qr = JSON.writeValueAsString(qr(cc));
        for (String betrag : new String[]{"19.99", "20.0", "1e3", "\"1250\"", "\"\"", "true", "null", "[1250]", "{}",
                "99999999999999999999", "-5", "0"}) {
            for (String pfad : new String[]{"/aufladen", "/abbuchen", "/gutscheine"}) {
                mvc.perform(post("/api/guthaben" + pfad).header("X-Staff-Token", g).contentType(MediaType.APPLICATION_JSON)
                                .content("{\"qrPayload\":" + qr + ",\"amountCents\":" + betrag
                                        + ",\"idempotencyKey\":\"" + key() + "\"}"))
                        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
            }
        }
        scanner(g, "/aufladen", "qrPayload", qr(cc), "idempotencyKey", key()).andExpect(status().isBadRequest());
        stimmt(cc, 5000);
        assertThat(gutscheinRepo.findAll()).filteredOn(x -> x.getShopId().equals(s.getId())).hasSize(1);

        // Auch die Bestaetigung beim Konto-Loeschen; sonst waere "5000" als Text ein Ja.
        for (String betrag : new String[]{"5000.0", "5e3", "\"5000\""}) {
            mvc.perform(post("/api/shop/konto/loeschen").header("Authorization", inhaber(s))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"bestaetigung\":\"LOESCHEN\",\"passwort\":\"x\",\"guthabenCents\":" + betrag + "}"))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("Ungültige Eingabe"));
        }
        assertThat(shops.findById(s.getId()).orElseThrow().getLoeschungBeantragtAm()).isNull();
    }

    /** Wer einen dieser Links hat, hat das Geld des Kunden: der Support-Token sieht nur zu. */
    @Test
    void supportZugang_darfNurLesen() throws Exception {
        Shop s = laden("Support");
        karte(s);
        var offen = gutscheine.ausstellen(500, "Kim Muster", key(), kasse(s));
        CustomerCard cc = kunde(s, 900);
        String eingeloest = gutscheinRepo.findAll().stream().filter(x -> cc.getId().equals(x.getCustomerCardId()))
                .findFirst().orElseThrow().getId();
        String support = "Bearer " + jwt.generateSupportToken(s.getId());
        for (String lesen : new String[]{"/uebersicht", "/buchungen", "/gutscheine"}) {
            mvc.perform(get("/api/shop/guthaben" + lesen).header("Authorization", support)).andExpect(status().isOk());
        }
        for (String pfad : new String[]{offen.id() + "/neuer-code", offen.id() + "/storno", eingeloest + "/kartenlink"}) {
            mvc.perform(post("/api/shop/guthaben/gutscheine/" + pfad).header("Authorization", support))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value(containsString("Support-Zugang")));
        }
        // Nichts passiert: der alte Code gilt noch, der Gutschein ist offen.
        assertThat(gutscheine.ansehenKasse(token(offen.url()))).isNotNull();
        for (String pfad : new String[]{eingeloest + "/kartenlink", offen.id() + "/neuer-code", offen.id() + "/storno"}) {
            mvc.perform(post("/api/shop/guthaben/gutscheine/" + pfad).header("Authorization", inhaber(s)))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void gutscheinStorno_scannerUndDashboard() throws Exception {
        Shop s = laden("Storno");
        s.setApiFreigeschaltet(true);
        s.webhookSetzen("https://hook.test.invalid/x", "geheim");
        shops.save(s);
        karte(s);
        String g = geraet(s, StaffToken.ROLLE_MITARBEITER);
        String eins = gutscheine.ausstellen(1500, "Kim Muster", key(), kasse(s)).id();
        String pfad = "/gutscheine/" + eins + "/storno";
        scanner(geraet(s, StaffToken.ROLLE_AUSHILFE), pfad).andExpect(status().isForbidden());
        scanner(geraet(s, StaffToken.ROLLE_KIOSK), pfad).andExpect(status().isForbidden());
        scanner(null, pfad).andExpect(status().isUnauthorized());
        for (int i = 0; i < 2; i++) {
            scanner(g, pfad).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(eins))
                    .andExpect(jsonPath("$.status").value("STORNIERT")).andExpect(jsonPath("$.betragCents").value(1500));
        }
        // Ohne Body, wie neuer-code.
        mvc.perform(post("/api/guthaben" + pfad).header("X-Staff-Token", g)).andExpect(status().isOk());
        assertThat(webhooks.findTop20ByShopIdOrderByErstelltAmDesc(s.getId()))
                .filteredOn(w -> w.getTyp().equals("voucher.cancelled")).singleElement()
                .satisfies(w -> assertThat(w.getPayload()).contains(eins).contains("1500"));

        var zwei = gutscheine.ausstellen(700, "Kim Muster", key(), kasse(s));
        mvc.perform(post("/api/shop/guthaben/gutscheine/" + zwei.id() + "/storno").header("Authorization", inhaber(laden("Fremd"))))
                .andExpect(status().isNotFound());
        gutscheine.verschenken(token(zwei.url()), null, null);
        mvc.perform(post("/api/shop/guthaben/gutscheine/" + zwei.id() + "/storno").header("Authorization", inhaber(s)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSCHENKT"))
                .andExpect(jsonPath("$.error").isNotEmpty());
        var drei = gutscheine.ausstellen(800, "Kim Muster", key(), kasse(s));
        mvc.perform(post("/api/shop/guthaben/gutscheine/" + drei.id() + "/storno").header("Authorization", inhaber(s)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("STORNIERT"));
        mvc.perform(post("/g/" + token(drei.url()) + "/fuer-mich")).andExpect(status().isNotFound());
    }

    @Test
    void karteMitGuthaben_laesstSichNichtArchivieren() throws Exception {
        Shop s = laden("Archiv");
        Card card = karte(s);
        CustomerCard cc = kunde(s, 500);
        mvc.perform(delete("/api/shop/cards/" + card.getId()).header("Authorization", inhaber(s)))
                .andExpect(status().isBadRequest());
        assertThat(cards.findById(card.getId()).orElseThrow().isActive()).isTrue();
        abbuchen(s, cc, 500);
        mvc.perform(delete("/api/shop/cards/" + card.getId()).header("Authorization", inhaber(s)))
                .andExpect(status().is2xxSuccessful());
        assertThat(cards.findById(card.getId()).orElseThrow().isActive()).isFalse();
    }

    @Test
    void admin_schalterJeLaden_undOffenerBetrag() throws Exception {
        Shop s = laden("Admin");
        karte(s);
        kunde(s, 700);
        mvc.perform(post("/api/admin/shops/" + s.getId() + "/guthaben").header("Authorization", admin())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"aktiv\":false}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.guthabenAktiv").value(false));
        assertThat(shops.findById(s.getId()).orElseThrow().isGuthabenAktiv()).isFalse();
        mvc.perform(get("/api/admin/shops").header("Authorization", admin())).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='" + s.getId() + "')].guthabenOffenCents").value(700));
        mvc.perform(post("/api/admin/shops/" + s.getId() + "/guthaben").header("Authorization", inhaber(s))
                .contentType(MediaType.APPLICATION_JSON).content("{\"aktiv\":true}")).andExpect(status().isForbidden());
    }
}
