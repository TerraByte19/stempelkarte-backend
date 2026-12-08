package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.AppleDeviceRegistration;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Wallet-Name gegen eine echte Datenbank: die neue Spalte wird gespeichert
 * (und ist bei alten Karten leer), und die Abfrage fuer das Auffrischen
 * liefert nur Kundenkarten DIESER Karte mit registriertem iPhone.
 */
@DataJpaTest
class KartenWalletNameAbfragenTest {

    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;
    @Autowired private CustomerCardRepository customerCards;
    @Autowired private AppleDeviceRepository devices;
    @Autowired private EntityManager em;

    @Test
    void walletName_wirdGespeichert_undFehltBeiAltenKarten() {
        Shop shop = shops.save(Shop.create("laden@localhost.test", "hash", "BackBaron", 5));
        Card alt = cards.save(Card.create(shop, "Brot", "Brot", 10, "Gratis"));
        Card neu = Card.create(shop, "Brot Wittenau", "Brot", 10, "Gratis");
        neu.updateWalletName("BackBaron Wittenau");
        cards.save(neu);
        em.flush();
        em.clear();

        assertThat(cards.findById(alt.getId()).orElseThrow().getWalletName()).isNull();
        Card geladen = cards.findById(neu.getId()).orElseThrow();
        assertThat(geladen.getWalletName()).isEqualTo("BackBaron Wittenau");
        assertThat(geladen.walletNameOderLaden()).isEqualTo("BackBaron Wittenau");
    }

    @Test
    void serialsFuerKarte_nurDieseKarte_nurMitIphone_ohneDoppelte() {
        Shop shop = shops.save(Shop.create("laden2@localhost.test", "hash", "BackBaron", 5));
        Card haupt = cards.save(Card.create(shop, "Haupt", "Brot", 10, "Gratis"));
        Card wittenau = cards.save(Card.create(shop, "Wittenau", "Brot", 10, "Gratis"));

        CustomerCard mitZweiIphones = customerCards.save(CustomerCard.create(
                customers.save(Customer.create("A", "a@test.de")), wittenau));
        CustomerCard ohneIphone = customerCards.save(CustomerCard.create(
                customers.save(Customer.create("B", "b@test.de")), wittenau));
        CustomerCard andereKarte = customerCards.save(CustomerCard.create(
                customers.save(Customer.create("C", "c@test.de")), haupt));

        devices.save(AppleDeviceRegistration.of("DEV-1", mitZweiIphones.getId(), "TOKEN-1"));
        devices.save(AppleDeviceRegistration.of("DEV-2", mitZweiIphones.getId(), "TOKEN-2"));
        devices.save(AppleDeviceRegistration.of("DEV-3", andereKarte.getId(), "TOKEN-3"));
        em.flush();
        em.clear();

        assertThat(devices.findSerialsFuerKarte(wittenau.getId()))
                .containsExactly(mitZweiIphones.getId())
                .doesNotContain(ohneIphone.getId());
        assertThat(devices.findSerialsFuerKarte(haupt.getId()))
                .containsExactly(andereKarte.getId());
    }
}
