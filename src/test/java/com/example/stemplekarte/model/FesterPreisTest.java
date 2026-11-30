package com.example.stemplekarte.model;

import com.example.stemplekarte.service.Preis;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Fester Preis vom Admin, Datum fuer den hoeheren Preis, Schonfrist nach dem Test. */
class FesterPreisTest {

    private Shop laden() {
        return Shop.create("a@b.de", "hash", "Laden", 3);
    }

    @Test
    void festerPreis_setzenLeerenUndGrenzen() {
        Shop s = laden();
        assertThat(s.getFesterPreisCent()).isNull();
        s.setFesterPreisCent(3900);
        assertThat(s.getFesterPreisCent()).isEqualTo(3900);
        s.setFesterPreisCent(0);
        assertThat(s.getFesterPreisCent()).isZero();
        s.setFesterPreisCent(null);
        assertThat(s.getFesterPreisCent()).isNull();
        s.setFesterPreisCent(100000);
        assertThat(s.getFesterPreisCent()).isEqualTo(100000);
        assertThatThrownBy(() -> s.setFesterPreisCent(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> s.setFesterPreisCent(100001)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void preisFuerLaden_nimmtFestenPreisFilialenKetteUndDatum() {
        LocalDate heute = LocalDate.of(2026, 11, 29);
        Shop s = laden();
        assertThat(Preis.fuer(s, heute).cent()).isEqualTo(2900);
        s.setPreisHoeherAb(LocalDate.of(2026, 11, 1));
        assertThat(Preis.fuer(s, heute).cent()).isEqualTo(4900);
        s.setMaxOrte(1);
        assertThat(Preis.fuer(s, heute).cent()).isEqualTo(7800);
        s.setTarif(Tarif.KETTE);
        assertThat(Preis.fuer(s, heute).art()).isEqualTo(Preis.Art.ANFRAGE);
        s.setFesterPreisCent(12000);
        assertThat(Preis.fuer(s, heute).cent()).isEqualTo(12000);
    }

    @Test
    void schonfrist_siebenTageNachTestende() {
        Shop s = laden();
        assertThat(s.schonfristBis()).isNull();
        assertThat(s.schonfristTageUebrig(Instant.now())).isNull();
        Instant ende = Instant.parse("2026-11-29T12:00:00Z");
        s.setTestBis(ende);
        assertThat(s.schonfristBis()).isEqualTo(ende.plus(Duration.ofDays(7)));
        assertThat(s.schonfristTageUebrig(ende)).isEqualTo(7);
        assertThat(s.schonfristTageUebrig(ende.plus(Duration.ofDays(6)).plusSeconds(1))).isEqualTo(1);
        assertThat(s.schonfristTageUebrig(ende.plus(Duration.ofDays(7)))).isZero();
    }
}
