package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.service.GutscheinService.KundenNameUngueltig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Name des Kunden beim Gutschein-Verkauf: Pflicht, bereinigt wie der Name zum
 * Geschenk, und nach dem Einloesen der Name auf der Karte. Gutscheine von
 * vor dem Namen bleiben einloesbar.
 */
class GutscheinNameTest extends GuthabenTestBasis {

    @Autowired private MockMvc mvc;
    @Autowired private StaffTokenRepository staff;

    private Shop s;

    private Shop laden() {
        s = laden("Namen");
        karte(s);
        return s;
    }

    private static void code(Runnable r, String code) {
        assertThatThrownBy(r::run).isInstanceOfSatisfying(KundenNameUngueltig.class,
                e -> assertThat(e.getCode()).isEqualTo(code));
    }

    private Customer kundeVon(String gutscheinId) {
        CustomerCard cc = karteVon(gutscheinId);
        return customers.findById(cc.getCustomer().getId()).orElseThrow();
    }

    @Test
    void ohneOderMitFalschemNamen_keinGutschein() {
        laden();
        long vorher = gutscheinRepo.count();
        code(() -> gutscheine.ausstellen(2500, null, key(), kasse(s)), KundenNameUngueltig.FEHLT);
        code(() -> gutscheine.ausstellen(2500, "  ​\t ", key(), kasse(s)), KundenNameUngueltig.FEHLT);
        code(() -> gutscheine.ausstellen(2500, "x".repeat(41), key(), kasse(s)), KundenNameUngueltig.ZU_LANG);
        code(() -> gutscheine.ausstellen(2500, "!!!", key(), kasse(s)), KundenNameUngueltig.UNGUELTIG);
        code(() -> gutscheine.ausstellen(2500, "St4mp1t Team", key(), kasse(s)), KundenNameUngueltig.UNGUELTIG);
        assertThat(gutscheinRepo.count()).isEqualTo(vorher);
        // Genau 40 nach dem Kuerzen geht.
        assertThat(gutscheine.ausstellen(2500, "  " + "x".repeat(40) + "  ", key(), kasse(s)).id()).isNotBlank();
    }

    @Test
    void scanner_ohneName_400MitCode() throws Exception {
        laden();
        String geraet = staff.save(StaffToken.create(s, "Kasse", StaffToken.ROLLE_MITARBEITER)).getToken();
        for (String[] fall : new String[][]{{"", "NAME_FEHLT"}, {",\"name\":\"   \"", "NAME_FEHLT"},
                {",\"name\":\"" + "y".repeat(41) + "\"", "NAME_ZU_LANG"}}) {
            MockHttpServletResponse a = mvc.perform(post("/api/guthaben/gutscheine").header("X-Staff-Token", geraet)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"amountCents\":2500,\"idempotencyKey\":\"" + key() + "\"" + fall[0] + "}"))
                    .andReturn().getResponse();
            assertThat(a.getStatus()).isEqualTo(400);
            assertThat(a.getContentAsString()).contains("\"code\":\"" + fall[1] + "\"");
        }
        MockHttpServletResponse ok = mvc.perform(post("/api/guthaben/gutscheine").header("X-Staff-Token", geraet)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amountCents\":2500,\"name\":\"Ayşe Yılmaz\",\"idempotencyKey\":\"" + key() + "\"}"))
                .andReturn().getResponse();
        assertThat(ok.getStatus()).isEqualTo(200);
    }

    @Test
    void fuerMich_nameBereinigtAufDerKarte() {
        laden();
        var g = gutscheine.ausstellen(2500, "  Kim‮   Muster ", key(), kasse(s));
        assertThat(gutscheinRepo.findById(g.id()).orElseThrow().getKundenName()).isEqualTo("Kim Muster");
        gutscheine.fuerMich(token(g.url()), null);
        assertThat(kundeVon(g.id()).getName()).isEqualTo("Kim Muster");
        assertThat(kundeVon(g.id()).isOhneMail()).isTrue();
        // Steht danach nur noch beim Kunden.
        assertThat(gutscheinRepo.findById(g.id()).orElseThrow().getKundenName()).isNull();
    }

    @Test
    void geschenk_nameDesBeschenkten_schenkenderNurBeiDerNachricht() {
        laden();
        var g = gutscheine.ausstellen(2500, "Anna Beispiel", key(), kasse(s));
        var v = gutscheine.verschenken(token(g.url()), "Oma", "Alles Gute");
        gutscheine.einloesen(token(v.geschenkUrl()), null);
        assertThat(kundeVon(g.id()).getName()).isEqualTo("Anna Beispiel");
        assertThat(guthaben.ansicht(karteVon(g.id()).getId(), 5).orElseThrow().nachrichtVon()).isEqualTo("Oma");
    }

    @Test
    void geschenkDochSelbst_ohneNamen() {
        laden();
        var g = gutscheine.ausstellen(2500, "Anna Beispiel", key(), kasse(s));
        var v = gutscheine.verschenken(token(g.url()), "Oma", null);
        gutscheine.verwaltungFuerMich(token(v.verwaltungsUrl()), null);
        assertThat(kundeVon(g.id()).getName()).isEmpty();
    }

    @Test
    void altbestandOhneNamen_bleibtEinloesbar() {
        laden();
        var a = gutscheine.ausstellen(2500, "Weg", key(), kasse(s));
        var b = gutscheine.ausstellen(3000, "Weg", key(), kasse(s));
        jdbc.update("update gutscheine set kunden_name = null where id in (?, ?)", a.id(), b.id());
        gutscheine.fuerMich(token(a.url()), null);
        stimmt(karteVon(a.id()), 2500);
        assertThat(kundeVon(a.id()).getName()).isEmpty();
        var v = gutscheine.verschenken(token(b.url()), null, null);
        gutscheine.einloesen(token(v.geschenkUrl()), null);
        stimmt(karteVon(b.id()), 3000);
        assertThat(kundeVon(b.id()).getName()).isEmpty();
    }

    @Test
    void gleicherSchluessel_andererName_409_gleicherName_neuerCode() {
        laden();
        String k = key();
        var g = gutscheine.ausstellen(2500, "Kim Muster", k, kasse(s));
        assertThatThrownBy(() -> gutscheine.ausstellen(2500, "Kai Muster", k, kasse(s)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        // Derselbe Name, auch anders getippt: derselbe Gutschein, neuer Code.
        var nochmal = gutscheine.ausstellen(2500, " Kim  Muster", k, kasse(s));
        assertThat(nochmal.id()).isEqualTo(g.id());
        assertThat(nochmal.url()).isNotEqualTo(g.url());
    }

    @Test
    void stornieren_vergisstDenNamen() {
        laden();
        var g = gutscheine.ausstellen(2500, "Kim Muster", key(), kasse(s));
        gutscheine.stornieren(g.id(), kasse(s));
        assertThat(gutscheinRepo.findById(g.id()).orElseThrow().getKundenName()).isNull();
    }

    @Test
    void alterPlatzhalterOhneAnmeldung_bleibtOhneNamen() {
        assertThat(Customer.anzeigeName("Kunde 12345", "k-1" + Customer.OHNE_MAIL_ENDUNG)).isEmpty();
        assertThat(Customer.anzeigeName("Kim Muster", "k-1" + Customer.OHNE_MAIL_ENDUNG)).isEqualTo("Kim Muster");
        assertThat(Customer.anzeigeName("Kunde 12345", "echt@test.de")).isEqualTo("Kunde 12345");
        assertThat(Customer.createOhneMail().getName()).isEmpty();
    }
}
