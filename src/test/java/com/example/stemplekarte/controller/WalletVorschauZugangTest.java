package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * "In meinem Wallet testen" durch die ECHTE Filterkette: nur ein Laden-Login
 * (Inhaber oder Support-Zugang) baut eine Testkarte, und nur fuer eigene
 * Karten. Filial-Login, Admin und Anonyme nicht. Der Abhol-Link geht ohne
 * Login, ein unbekannter oder abgelaufener zeigt eine Hinweisseite.
 *
 * Hier liegt kein Apple-Zertifikat: ein erlaubter Aufruf endet mit 503
 * ("nicht eingerichtet") - genau das zeigt, dass er durch die Sperren kam.
 * Den Pass selbst prueft WalletVorschauTest mit eigenem Zertifikat.
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:walletvorschau;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class WalletVorschauZugangTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private JwtService jwt;

    private static final String DESIGN = """
            {"colorBackground":"#102030","colorForeground":"#FFFFFF","colorLabel":"#FAC875","sprache":"de"}
            """;

    private Shop laden(String name) {
        return shops.save(Shop.create("vorschau-" + UUID.randomUUID() + "@test.invalid", "hash", name, 3));
    }

    private static String pfad(Card card) {
        return "/api/shop/cards/" + card.getId() + "/wallet-vorschau/apple";
    }

    @Test
    void ohneLogin_403() throws Exception {
        Card card = cards.save(Card.create(laden("A"), "K", "x", 10, "R"));
        mockMvc.perform(post(pfad(card)).contentType(MediaType.APPLICATION_JSON).content(DESIGN))
                .andExpect(status().isForbidden());
    }

    @Test
    void filialLoginUndAdmin_403() throws Exception {
        Shop shop = laden("B");
        Card card = cards.save(Card.create(shop, "K", "x", 10, "R"));
        mockMvc.perform(post(pfad(card)).header("Authorization", "Bearer " + jwt.generateFilialToken("FZ-1", shop.getId(), 1))
                        .contentType(MediaType.APPLICATION_JSON).content(DESIGN))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(pfad(card)).header("Authorization", "Bearer " + jwt.generateAdminToken())
                        .contentType(MediaType.APPLICATION_JSON).content(DESIGN))
                .andExpect(status().isForbidden());
    }

    @Test
    void inhaberUndSupport_kommenDurch_hierOhneZertifikat503() throws Exception {
        Shop shop = laden("C");
        Card card = cards.save(Card.create(shop, "K", "x", 10, "R"));
        for (String token : new String[] {jwt.generateToken(shop.getId(), shop.getEmail()),
                jwt.generateSupportToken(shop.getId())}) {
            String antwort = mockMvc.perform(post(pfad(card)).header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content(DESIGN))
                    .andExpect(status().isServiceUnavailable())
                    .andReturn().getResponse().getContentAsString();
            assertThat(antwort).contains("nicht eingerichtet");
        }
    }

    @Test
    void google_ohneEinrichtung503_filiale403() throws Exception {
        Shop shop = laden("G");
        Card card = cards.save(Card.create(shop, "K", "x", 10, "R"));
        String pfad = "/api/shop/cards/" + card.getId() + "/wallet-vorschau/google";
        mockMvc.perform(post(pfad).header("Authorization", "Bearer " + jwt.generateToken(shop.getId(), shop.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON).content(DESIGN))
                .andExpect(status().isServiceUnavailable());
        mockMvc.perform(post(pfad).header("Authorization", "Bearer " + jwt.generateFilialToken("FZ-1", shop.getId(), 1))
                        .contentType(MediaType.APPLICATION_JSON).content(DESIGN))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(pfad).contentType(MediaType.APPLICATION_JSON).content(DESIGN))
                .andExpect(status().isForbidden());
    }

    @Test
    void fremdeKarte_400_vorDemBau() throws Exception {
        Shop eigener = laden("D");
        Card fremde = cards.save(Card.create(laden("E"), "K", "x", 10, "R"));
        mockMvc.perform(post(pfad(fremde)).header("Authorization", "Bearer " + jwt.generateToken(eigener.getId(), eigener.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON).content(DESIGN))
                .andExpect(status().isBadRequest());
    }

    @Test
    void fremdesBild_400_vorDemBau() throws Exception {
        Shop shop = laden("F");
        Card card = cards.save(Card.create(shop, "K", "x", 10, "R"));
        mockMvc.perform(post(pfad(card)).header("Authorization", "Bearer " + jwt.generateToken(shop.getId(), shop.getEmail()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"logoUrl\":\"http://169.254.169.254/latest/meta-data/\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void abholLink_ohneLogin_unbekannt404MitHinweis() throws Exception {
        String seite = mockMvc.perform(get("/api/public/wallet-vorschau/" + "A".repeat(32)))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andReturn().getResponse().getContentAsString();
        assertThat(seite).contains("Link abgelaufen");
    }
}
