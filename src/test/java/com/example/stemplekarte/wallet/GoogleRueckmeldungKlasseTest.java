package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.service.RewardService;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * callbackOptions.url an den Google-Klassen (GoogleWalletService): nur mit
 * Schalter, nie an der Testkarten-Klasse, und der Admin-Weg fuer bestehende
 * Klassen schickt nur die Adresse.
 */
class GoogleRueckmeldungKlasseTest {

    private static final String URL = "https://server.test/api/google-wallet/rueckmeldung";

    private final WalletPruefstand.Leitung leitung = new WalletPruefstand.Leitung();
    private GoogleWalletService google;
    private Shop shop;
    private Card karte;

    // Kein Warten im Test.
    private final GoogleTakt takt = new GoogleTakt() {
        @Override
        void schlafe(long ms) {}
    };

    @BeforeEach
    void aufbau() {
        google = WalletPruefstand.google(leitung, mock(CustomerCardRepository.class), mock(RewardService.class), u -> false);
        shop = Shop.create("rm@test.invalid", "hash", "Laden", 3);
        karte = Card.create(shop, "Kaffeekarte", "x", 10, "Kaffee");
    }

    private JsonNode gepatchteKlasse() {
        assertThat(leitung.was()).contains("klasse:patch");
        return leitung.letzte("klasse:patch");
    }

    @Test
    void standardAus_keineAdresseAnDerKlasse() {
        assertThat(google.rueckmeldungAktiv()).isFalse();
        google.refreshClassForCard(karte);
        assertThat(gepatchteKlasse().has("callbackOptions")).isFalse();
    }

    @Test
    void eingeschaltet_adresseAnDerKlasse() {
        google.rueckmeldungAktiv(true);
        google.refreshClassForCard(karte);
        assertThat(gepatchteKlasse().at("/callbackOptions/url").asText()).isEqualTo(URL);
    }

    @Test
    void eingeschaltet_neueKlasse_insertMitAdresse() {
        google.rueckmeldungAktiv(true);
        leitung.klasseGet = 404;
        leitung.fehlerText = "{\"error\":{\"code\":404,\"message\":\"not found\"}}";
        google.refreshClassForCard(karte);
        assertThat(leitung.letzte("klasse:insert").at("/callbackOptions/url").asText()).isEqualTo(URL);
    }

    @Test
    void testkartenKlasse_bekommtKeineAdresse() {
        google.rueckmeldungAktiv(true);
        assertThat(google.rueckmeldungFuer(karte, google.vorschauClassIdFor(karte))).isNull();
        assertThat(google.rueckmeldungFuer(karte, "338.shop_x").getUrl()).isEqualTo(URL);
    }

    @Test
    void ohneHttps_keineAdresse() {
        var props = new AppProperties(10, "http://localhost:8080", WalletPruefstand.PROPS.apple(),
                WalletPruefstand.PROPS.google(), null, null);
        var g = new GoogleWalletService(props, mock(CustomerCardRepository.class), mock(RewardService.class), null, null);
        g.rueckmeldungAktiv(true);
        assertThat(g.rueckmeldungFuer(karte, "338.shop_x")).isNull();
    }

    @Test
    void nachziehen_nurBeiSchalterAn() {
        assertThatThrownBy(() -> google.rueckmeldungNachziehen(List.of("338.shop_x"), takt))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("GOOGLE_RUECKMELDUNG_AKTIV");
        assertThat(leitung.anfragen).isEmpty();
    }

    @Test
    void nachziehen_patchtNurDieAdresse_legtNichtsAn() {
        google.rueckmeldungAktiv(true);
        Card zweite = Card.create(shop, "Zweite", "x", 5, "Kuchen");
        Card guthaben = Card.createBalance(shop, "Guthaben", "x");
        List<String> klassen = google.klassenVon(List.of(karte, zweite, guthaben));
        // zwei Karten desselben Ladens teilen sich die Klasse
        assertThat(klassen).hasSize(2);

        var n = google.rueckmeldungNachziehen(klassen, takt);

        assertThat(n.aktualisiert()).isEqualTo(2);
        JsonNode patch = gepatchteKlasse();
        assertThat(patch.at("/callbackOptions/url").asText()).isEqualTo(URL);
        // Design und Texte bleiben unberuehrt
        assertThat(patch.has("programName")).isFalse();
        assertThat(patch.has("hexBackgroundColor")).isFalse();
        assertThat(patch.has("programLogo")).isFalse();
    }

    @Test
    void nachziehen_klasseFehlt_wirdNichtAngelegt() {
        google.rueckmeldungAktiv(true);
        leitung.klasseGet = 404;
        leitung.fehlerText = "{\"error\":{\"code\":404,\"message\":\"not found\"}}";

        var n = google.rueckmeldungNachziehen(google.klassenVon(List.of(karte)), takt);

        assertThat(n.ohneKlasse()).isEqualTo(1);
        assertThat(leitung.was()).doesNotContain("klasse:insert", "klasse:patch");
    }
}
