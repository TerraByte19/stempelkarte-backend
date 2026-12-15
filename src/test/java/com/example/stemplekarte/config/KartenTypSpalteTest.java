package com.example.stemplekarte.config;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.ShopRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Die Datenbank von live ist aelter als die Guthabenkarte: dort kennt die
 * Regel an cards.type nur die Typen von damals. Haelt fest, dass der Start sie
 * entfernt und danach eine Guthabenkarte angelegt werden kann - und dass eine
 * vollstaendige Regel stehen bleibt.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:kartentyp;DB_CLOSE_DELAY=-1")
class KartenTypSpalteTest {

    @Autowired private KartenTypSpalte spalte;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;

    private Card guthabenkarte() {
        Shop s = shops.save(Shop.create("typ-" + UUID.randomUUID() + "@test.invalid", "hash", "Typ", 3));
        return cards.saveAndFlush(Card.createBalance(s, "Guthaben", "x"));
    }

    @Test
    void alteRegel_wirdEntfernt_danachGehtDieGuthabenkarte() {
        assertThat(spalte.pruefe()).as("frische Tabelle: nichts zu tun").isZero();
        jdbc.execute("alter table cards add constraint alte_regel check (type in ('STAMP', 'POINTS'))");
        assertThatThrownBy(this::guthabenkarte).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

        assertThat(spalte.pruefe()).isEqualTo(1);
        assertThat(cards.findById(guthabenkarte().getId()).orElseThrow().isBalance()).isTrue();
        assertThat(spalte.pruefe()).isZero();
    }
}
