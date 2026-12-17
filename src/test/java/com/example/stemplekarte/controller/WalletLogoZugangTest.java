package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.wallet.GoogleErsatzLogo;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Ersatz-Logo fuer Google Wallet durch die ECHTE Filterkette: ohne Login
 * (Google holt es selbst), PNG 660 x 660, darf zwischengespeichert werden.
 * Nur Karten-IDs - eine Kundenkarten-ID fuehrt ins Leere. Text kommt aus der
 * Datenbank: was in der Adresse steht, aendert das Bild nicht.
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:walletlogo;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class WalletLogoZugangTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;
    @Autowired private CustomerCardRepository customerCards;

    private Card karte(boolean guthaben) {
        Shop shop = shops.save(Shop.create("logo-" + UUID.randomUUID() + "@test.invalid", "hash", "Café Mokka", 3));
        Card card = guthaben ? Card.createBalance(shop, "Guthaben", "x") : Card.create(shop, "K", "x", 10, "R");
        card.updateColors("#102030", null, null);
        return cards.findById(cards.save(card).getId()).orElseThrow();
    }

    private MvcResult hole(String pfad) throws Exception {
        return mockMvc.perform(get(pfad)).andReturn();
    }

    @Test
    void ohneLogin_png660_zwischenspeicherbar() throws Exception {
        for (boolean guthaben : new boolean[] {false, true}) {
            Card card = karte(guthaben);
            String url = GoogleErsatzLogo.url("https://server.test", card);
            MvcResult r = hole(url.substring("https://server.test".length()));

            assertThat(r.getResponse().getStatus()).isEqualTo(200);
            assertThat(r.getResponse().getContentType()).isEqualTo("image/png");
            assertThat(r.getResponse().getHeader("Cache-Control")).contains("max-age=86400").contains("public");
            BufferedImage bild = ImageIO.read(new ByteArrayInputStream(r.getResponse().getContentAsByteArray()));
            assertThat(bild.getWidth()).isEqualTo(660);
            assertThat(bild.getHeight()).isEqualTo(660);
        }
    }

    @Test
    void adresseAendertDasBildNicht() throws Exception {
        Card card = karte(false);
        byte[] ohne = hole("/wallet/logo/" + card.getId() + ".png").getResponse().getContentAsByteArray();
        byte[] mit = hole("/wallet/logo/" + card.getId() + ".png?v=x&text=HACK&farbe=%23FF0000")
                .getResponse().getContentAsByteArray();
        assertThat(mit).isEqualTo(ohne);
    }

    @Test
    void kundenkarteOderUnbekannt_404() throws Exception {
        Card card = karte(true);
        Customer kunde = customers.save(Customer.createOhneMail());
        CustomerCard cc = customerCards.save(CustomerCard.create(kunde, card));

        MvcResult kundenkarte = hole("/wallet/logo/" + cc.getId() + ".png");
        assertThat(kundenkarte.getResponse().getStatus()).isEqualTo(404);
        assertThat(kundenkarte.getResponse().getContentAsByteArray()).isEmpty();
        assertThat(hole("/wallet/logo/CARD-GIBTSNICHT.png").getResponse().getStatus()).isEqualTo(404);
        // Kein Weg aus dem Muster heraus.
        assertThat(hole("/wallet/logo/..%2F..%2Fetc.png").getResponse().getStatus()).isNotEqualTo(200);
    }
}
