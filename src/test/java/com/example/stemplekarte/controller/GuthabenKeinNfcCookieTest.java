package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.PointsRounding;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.GuthabenTestBasis;
import com.example.stemplekarte.service.KundenCookie;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Eine Guthabenkarte hat keinen NFC-Weg, ihre Seite setzt deshalb kein
 * NFC-Cookie; alle anderen Kartenarten setzen es wie bisher. Und liegt doch
 * eines im Handy,
 * kommt man damit am Tresen nicht an das Guthaben.
 */
@TestPropertySource(properties = {
        "stempelkarte.nfc.enabled=true",
        "stempelkarte.nfc.cookie-secret=" + GuthabenKeinNfcCookieTest.GEHEIM})
class GuthabenKeinNfcCookieTest extends GuthabenTestBasis {

    static final String GEHEIM = "test-geheim-mindestens-32-zeichen-lang-ok";

    @Autowired private MockMvc mvc;

    private MockHttpServletResponse seite(String kundenId, Card karte) throws Exception {
        MockHttpServletResponse a = mvc.perform(get("/karte/" + kundenId + "/" + karte.getId())
                .header("Sec-Fetch-Dest", "document")).andReturn().getResponse();
        assertThat(a.getStatus()).isEqualTo(200);
        return a;
    }

    @Test
    void kartenseite_setztDasCookie_nurNichtBeiDerGuthabenkarte() throws Exception {
        Shop s = laden("Cookie");
        Card balance = karte(s);
        CustomerCard cc = kunde(s, 900);
        String kundenId = cc.getCustomer().getId();
        for (String pfad : List.of(kartenseite(cc), "/karte/" + kundenId + "/" + balance.getId())) {
            assertThat(mvc.perform(get(pfad).header("Sec-Fetch-Dest", "document")).andReturn().getResponse()
                    .getHeaders("Set-Cookie")).isEmpty();
        }

        for (Card neu : List.of(Card.create(s, "Stempel", "x", 10, "Kaffee"),
                Card.createPoints(s, "Punkte", "x", 100, PointsRounding.values()[0]),
                Card.createMember(s, "Mitglied", "x"),
                Card.createPackage(s, "Zehner", "x", 10, "Kaffee"))) {
            Card karte = cards.save(neu);
            assertThat(seite(kundenId, karte).getHeaders("Set-Cookie")).as(karte.getName()).singleElement().asString()
                    .startsWith(KundenCookie.name(karte.getId()) + "=" + kundenId + ".");
        }
    }

    /**
     * Der Wert ist nur ueber die Kunden-ID signiert, nicht ueber die Karte:
     * das Cookie der Stempelkarte gilt unter anderem Namen auch fuer die
     * Guthabenkarte. Selbst mit einem NFC-Schluessel an der Karte (die
     * Oberflaeche legt keinen an) bucht es nichts und zeigt nichts.
     */
    @Test
    void vorhandenesCookie_istKeinAusweisFuerDieGuthabenkarte() throws Exception {
        Shop s = laden("Ausweis");
        Card balance = karte(s);
        balance.neuerNfcToken();
        balance = cards.save(balance);
        CustomerCard geld = kunde(s, 1234);
        String kundenId = geld.getCustomer().getId();
        MockHttpServletResponse hilfe = new MockHttpServletResponse();
        KundenCookie.setzen(hilfe, balance.getId(), kundenId, GEHEIM, false);
        String wert = hilfe.getHeader("Set-Cookie").split("[=;]")[1];

        MockHttpServletResponse a = mvc.perform(get("/t/" + balance.getNfcToken())
                .cookie(new Cookie(KundenCookie.name(balance.getId()), wert))).andReturn().getResponse();
        assertThat(a.getStatus()).isEqualTo(200);
        assertThat(a.getContentAsString(StandardCharsets.UTF_8)).contains("zeig deine Karte")
                .doesNotContain(kundenId).doesNotContain(geld.getId()).doesNotContain("12,34");
        assertThat(konten.findById(geld.getId()).orElseThrow().getStandCents()).isEqualTo(1234);
        assertThat(buchungen.findAll()).filteredOn(b -> geld.getId().equals(b.getCustomerCardId())).hasSize(1);
    }
}
