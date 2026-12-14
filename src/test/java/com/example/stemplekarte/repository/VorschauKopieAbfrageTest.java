package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.PointsRounding;
import com.example.stemplekarte.model.Reward;
import com.example.stemplekarte.model.Shop;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Die Kopie fuer die Testkarte (Card#vorschauKopie) gegen eine echte
 * Datenbank: der Praemien-Katalog einer Punktekarte laesst sich mit ihr
 * abfragen (ApplePassService und Google fragen mit der Karte, die sie
 * bekommen), und Aenderungen an der Kopie landen auch beim Flush nicht in
 * der Datenbank.
 */
@DataJpaTest
class VorschauKopieAbfrageTest {

    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private RewardRepository rewards;
    @Autowired private EntityManager em;

    @Test
    void katalog_ueberDieKopie_undNichtsWirdGeschrieben() {
        Shop shop = shops.save(Shop.create("kopie-db@localhost.test", "hash", "Laden", 3));
        Card card = cards.save(Card.createPoints(shop, "Punkte", "x", 100, PointsRounding.GENAU));
        rewards.save(Reward.create(card, "Kaffee", 1000, 0));
        rewards.save(Reward.create(card, "Kuchen", 2500, 1));
        em.flush();
        em.clear();

        Card geladen = cards.findById(card.getId()).orElseThrow();
        Card kopie = geladen.vorschauKopie(shop);
        kopie.setName("Geaendert");
        kopie.updateColors("#000000", null, null);

        assertThat(rewards.findByCardAndActiveTrueOrderBySortOrderAscCostPointsX100Asc(kopie))
                .extracting(Reward::getName).containsExactly("Kaffee", "Kuchen");

        em.flush();
        em.clear();
        Card nachher = cards.findById(card.getId()).orElseThrow();
        assertThat(nachher.getName()).isEqualTo("Punkte");
        assertThat(nachher.getColorBackground()).isNotEqualTo("#000000");
        assertThat(cards.findByShopAndActiveTrue(shop)).hasSize(1);
    }
}
