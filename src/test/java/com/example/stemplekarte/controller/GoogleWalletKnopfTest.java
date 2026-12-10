package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.PointsRounding;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.wallet.GoogleWalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Das Anzeigen der Kartenseite schickt nichts an Google, erst der Druck auf
 * "Zu Google Wallet". Und der Merker dafuer ueberlebt gleichzeitige Stempel.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:googleknopf;DB_CLOSE_DELAY=-1",
        "stempelkarte.base-url=https://server.test"
})
@AutoConfigureMockMvc
class GoogleWalletKnopfTest {

    private static final String GOOGLE = "https://pay.google.com/gp/v/save/abc.def.ghi";

    @Autowired private MockMvc mvc;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;
    @Autowired private CustomerCardRepository customerCards;
    @MockitoBean private GoogleWalletService google;

    private Shop shop;

    @BeforeEach
    void aufbau() {
        shop = shops.save(Shop.create("gw-" + UUID.randomUUID() + "@test.invalid", "hash", "Laden", 3));
        when(google.istBereit()).thenReturn(true);
        when(google.generateSaveUrl(any())).thenReturn(GOOGLE);
    }

    private CustomerCard kundenkarte(Card karte) {
        Card c = cards.save(karte);
        Customer k = customers.save(Customer.create("Kunde", UUID.randomUUID() + "@test.invalid"));
        return customerCards.save(CustomerCard.create(k, c));
    }

    private static String pfad(CustomerCard cc, String ende) {
        return "/api/customer/" + cc.getCustomer().getId() + "/card/" + cc.getCard().getId() + "/" + ende;
    }

    @Test
    void seiteAnzeigen_alleKartenarten_nichtsAnGoogle() throws Exception {
        for (Card karte : List.of(
                Card.create(shop, "Stempel", "x", 10, "Kaffee"),
                Card.createPoints(shop, "Punkte", "x", 100, PointsRounding.values()[0]),
                Card.createMember(shop, "Mitglied", "x"),
                Card.createPackage(shop, "Paket", "x", 10, "Kurse"))) {
            CustomerCard cc = kundenkarte(karte);
            mvc.perform(get("/karte/" + cc.getCustomer().getId() + "/" + cc.getCard().getId()))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("href='https://server.test" + pfad(cc, "google-wallet") + "'")))
                    .andExpect(content().string(not(containsString("pay.google.com"))));
        }
        verify(google, never()).generateSaveUrl(any());
    }

    @Test
    void nichtEingerichtet_keinKnopf() throws Exception {
        when(google.istBereit()).thenReturn(false);
        CustomerCard cc = kundenkarte(Card.create(shop, "Stempel", "x", 10, "Kaffee"));
        mvc.perform(get("/karte/" + cc.getCustomer().getId() + "/" + cc.getCard().getId()))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("google-wallet"))));
    }

    @Test
    void knopf_leitetZuGoogleWeiter_ohneZwischenspeicher() throws Exception {
        CustomerCard cc = kundenkarte(Card.create(shop, "Stempel", "x", 10, "Kaffee"));
        mvc.perform(get(pfad(cc, "google-wallet")))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", GOOGLE))
                .andExpect(header().string("Cache-Control", containsString("no-store")));
    }

    @Test
    void googlePass_liefertNurDenLink() throws Exception {
        CustomerCard cc = kundenkarte(Card.create(shop, "Stempel", "x", 10, "Kaffee"));
        mvc.perform(get(pfad(cc, "google-pass")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.saveUrl").value("https://server.test" + pfad(cc, "google-wallet")));
        verify(google, never()).generateSaveUrl(any());
    }

    @Test
    void merker_bleibtWennGleichzeitigGestempeltWird() {
        CustomerCard cc = kundenkarte(Card.create(shop, "Stempel", "x", 10, "Kaffee"));
        assertThat(customerCards.findById(cc.getId()).orElseThrow().getGoogleGeholt()).isFalse();
        assertThat(customerCards.idsVonKarteFuerGoogle(cc.getCard())).isEmpty();

        // Kasse laedt die Karte, dann drueckt der Kunde den Knopf, dann speichert die Kasse.
        CustomerCard kasse = customerCards.findById(cc.getId()).orElseThrow();
        assertThat(customerCards.googleGeholt(cc.getId(), Instant.now())).isEqualTo(1);
        kasse.addStamp();
        customerCards.save(kasse);

        CustomerCard danach = customerCards.findById(cc.getId()).orElseThrow();
        assertThat(danach.getStamps()).isEqualTo(1);
        assertThat(danach.getGoogleGeholt()).isTrue();
        assertThat(danach.getGoogleGeholtAm()).isNotNull();
        assertThat(customerCards.idsVonKarteFuerGoogle(cc.getCard())).containsExactly(cc.getId());
    }
}
