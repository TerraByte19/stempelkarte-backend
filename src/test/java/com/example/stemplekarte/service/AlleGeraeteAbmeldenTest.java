package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.security.StaffTokenFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * "Alle Geraete abmelden". Haelt fest: kein alter Schluessel gilt mehr, auch
 * nicht der von Tablets und Filialen und auch nicht, wenn gerade eine Anfrage
 * damit laeuft; die Geraete bleiben mit Name, Rolle und Filiale in der Liste;
 * ihre Tagesgrenze faengt nicht neu an; andere Laeden merken nichts.
 */
class AlleGeraeteAbmeldenTest extends GuthabenTestBasis {

    @Autowired private MockMvc mvc;
    @Autowired private StaffTokenRepository staff;
    @Autowired private JwtService jwt;
    @Autowired private TeamService team;
    @Autowired private GuthabenVerlauf verlauf;

    @AfterEach
    void sitzungLeeren() { SecurityContextHolder.clearContext(); }

    private StaffToken geraet(Shop s, String name, String rolle, String ort) {
        StaffToken t = StaffToken.create(s, name, rolle);
        t.ort(ort);
        return staff.save(t);
    }

    private MockHttpServletResponse info(String token) throws Exception {
        return mvc.perform(get("/api/guthaben/info").header("X-Staff-Token", token)).andReturn().getResponse();
    }

    private static List<String> kurz(List<StaffToken> l) {
        return l.stream().map(t -> t.getLabel() + " " + t.getRolle() + " " + t.getOrtId() + " " + t.getZaehlNummer())
                .sorted().toList();
    }

    @Test
    void alleAlteSchluesselUngueltig_geraeteBleibenInDerListe() throws Exception {
        Shop s = laden("Abmelden"), fremd = laden("Nachbar");
        karte(s);
        karte(fremd);
        List<StaffToken> alte = List.of(geraet(s, "Theke", StaffToken.ROLLE_MITARBEITER, null),
                geraet(s, "Aushilfe", StaffToken.ROLLE_AUSHILFE, null), geraet(s, "Tablet", StaffToken.ROLLE_KIOSK, "ort-1"));
        StaffToken nachbar = geraet(fremd, "Theke", StaffToken.ROLLE_MITARBEITER, null);
        assertThat(info(alte.get(0).getToken()).getStatus()).isEqualTo(200);
        int vorher = staff.findByShop(s).size();
        List<String> geraete = kurz(staff.findByShop(s));

        var a = mvc.perform(post("/api/shop/team/abmelden").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + jwt.generateToken(s.getId(), s.getEmail()))).andReturn().getResponse();
        assertThat(a.getStatus()).isEqualTo(200);
        assertThat(a.getContentAsString()).isEqualTo("{\"abgemeldet\":" + vorher + "}");

        for (StaffToken t : alte) assertThat(info(t.getToken()).getStatus()).as(t.getLabel()).isIn(401, 403);
        assertThat(kurz(staff.findByShop(s))).isEqualTo(geraete);
        assertThat(staff.findByShop(s)).allSatisfy(t -> assertThat(t.getLastUsedAt()).isNull());
        for (StaffToken t : staff.findByShop(s)) {
            if (t.getLabel().equals("Theke")) assertThat(info(t.getToken()).getStatus()).isEqualTo(200);
        }
        assertThat(info(nachbar.getToken()).getStatus()).isEqualTo(200);
        assertThat(verlauf.seite(s, 0).items()).singleElement().satisfies(z -> {
            assertThat(z.art()).isEqualTo("GERAETE_ABGEMELDET");
            assertThat(z.anzahl()).isEqualTo(vorher);
            assertThat(z.von()).isEqualTo("Dashboard");
        });
    }

    /**
     * Der Scanner erkennt seine offenen Vorgaenge an "geraet" aus den
     * Einstellungen. Das bleibt nach dem Abmelden gleich, ist je Geraet
     * verschieden und verraet weder Schluessel noch Zaehlnummer.
     */
    @Test
    void geraetKennung_bleibtNachAbmelden_undVerraetNichts() throws Exception {
        Shop s = laden("Kennung");
        StaffToken theke = geraet(s, "Theke", StaffToken.ROLLE_MITARBEITER, null);
        StaffToken hilfe = geraet(s, "Aushilfe", StaffToken.ROLLE_AUSHILFE, null);
        String vorher = einstellung(theke.getToken()), hilfeVorher = einstellung(hilfe.getToken());
        assertThat(vorher).hasSize(16).isNotEqualTo(hilfeVorher);
        for (StaffToken t : List.of(theke, hilfe)) {
            String k = einstellung(t.getToken());
            assertThat(k).isNotEqualTo(t.getZaehlNummer()).isNotEqualTo(t.getKennung());
            assertThat(t.getToken()).doesNotContain(k);
        }
        team.alleAbmelden(s, "Dashboard");
        for (StaffToken neu : staff.findByShop(s)) {
            assertThat(einstellung(neu.getToken())).as(neu.getLabel())
                    .isEqualTo(neu.getLabel().equals("Theke") ? vorher : hilfeVorher);
        }
    }

    private String einstellung(String token) throws Exception {
        MockHttpServletResponse a = mvc.perform(get("/api/scan/einstellungen").header("X-Staff-Token", token))
                .andReturn().getResponse();
        assertThat(a.getStatus()).isEqualTo(200);
        return new com.fasterxml.jackson.databind.ObjectMapper().readTree(a.getContentAsString()).get("geraet").asText();
    }

    @Test
    void zweimalGleichzeitig_keinGeraetDoppelt() throws Exception {
        Shop s = laden("Doppelklick");
        for (int i = 0; i < 4; i++) geraet(s, "Geraet " + i, StaffToken.ROLLE_MITARBEITER, null);
        List<String> geraete = kurz(staff.findByShop(s));
        List<Object> e = gleichzeitig(List.of(() -> team.alleAbmelden(s, "Dashboard"), () -> team.alleAbmelden(s, "Dashboard")));
        assertThat(e).noneMatch(Exception.class::isInstance);
        assertThat(kurz(staff.findByShop(s))).isEqualTo(geraete);
    }

    /** Eine POST-Anfrage, bei der zwischen Laden des Geraets und "zuletzt benutzt" etwas passiert. */
    private void anfrage(StaffToken t, Runnable mittendrin) throws Exception {
        StaffTokenRepository zwischen = mock(StaffTokenRepository.class, AdditionalAnswers.delegatesTo(staff));
        doAnswer(i -> {
            var geladen = staff.findWithShopByToken(t.getToken());
            mittendrin.run();
            return geladen;
        }).when(zwischen).findWithShopByToken(any());
        MockHttpServletRequest r = new MockHttpServletRequest("POST", "/api/scan");
        r.addHeader("X-Staff-Token", t.getToken());
        new StaffTokenFilter(zwischen).doFilter(r, new MockHttpServletResponse(), new MockFilterChain());
    }

    /** Frueher legte "zuletzt benutzt" den geloeschten Schluessel einfach wieder an. */
    @Test
    void laufendeAnfrage_belebtDenAltenSchluesselNichtWieder() throws Exception {
        Shop s = laden("Mittendrin");
        StaffToken t = geraet(s, "Theke", StaffToken.ROLLE_MITARBEITER, null);
        int vorher = staff.findByShop(s).size();
        anfrage(t, () -> team.alleAbmelden(s, "Dashboard"));
        assertThat(staff.findById(t.getToken())).isEmpty();
        assertThat(staff.findByShop(s)).hasSize(vorher);
    }

    @Test
    void laufendeAnfrage_schreibtAlteRolleNichtZurueck_merktSichAberDieNutzung() throws Exception {
        Shop s = laden("Rolle");
        StaffToken t = geraet(s, "Theke", StaffToken.ROLLE_MITARBEITER, null);
        anfrage(t, () -> team.aendern(s, t.getToken(), "Neu", StaffToken.ROLLE_AUSHILFE));
        StaffToken danach = staff.findById(t.getToken()).orElseThrow();
        assertThat(danach.getRolle()).isEqualTo(StaffToken.ROLLE_AUSHILFE);
        assertThat(danach.getLabel()).isEqualTo("Neu");
        assertThat(danach.getLastUsedAt()).isNotNull();
    }
}
