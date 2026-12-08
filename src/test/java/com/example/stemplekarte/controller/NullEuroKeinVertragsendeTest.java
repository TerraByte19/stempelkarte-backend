package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Preis von 0 Euro wieder angehoben, kein Abo: die Frist bis zur Sperre
 * bleibt, aber das ist keine Kuendigung - kein Vertragsende, keine Loeschung.
 */
class NullEuroKeinVertragsendeTest {

    @Test
    void preisWiederHoch_fristMitGrundPreis_keinVertragsende() {
        Shop s = Shop.create("null@test.invalid", "hash", "Laden", 3);
        s.setStripeAbo("sub_alt", "canceled", "MONAT", Instant.now(), false);
        s.setFesterPreisCent(0);
        assertThat(s.schonfristBis()).isNull();

        Instant vorher = Instant.now();
        AdminController.nachNullEuro(s, 4900);
        s.setFesterPreisCent(4900);

        assertThat(s.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_PREIS);
        // Die Sperre nach 7 Tagen bleibt.
        assertThat(s.schonfristBis()).isAfterOrEqualTo(vorher.plus(Duration.ofDays(7)))
                .isBefore(vorher.plus(Duration.ofDays(7)).plusSeconds(60));
        assertThat(s.getVertragEndeAm()).isNull();
    }
}
