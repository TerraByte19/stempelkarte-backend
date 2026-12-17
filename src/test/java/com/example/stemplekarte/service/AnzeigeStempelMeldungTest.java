package com.example.stemplekarte.service;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Speicher fuer den letzten Selbst-Scan je Display und Karte: nur Zahlen,
 * nur fuer genau dieses Display, nach 30 Sekunden weg.
 */
class AnzeigeStempelMeldungTest {

    private static final Instant T = Instant.parse("2026-12-17T10:00:00Z");

    private final AnzeigeStempelMeldung meldung = new AnzeigeStempelMeldung();

    @Test
    void merkenUndLesen() {
        meldung.merken("SHOP-1", "kenn-a", "CARD-1", 5, 8, false, T);
        AnzeigeStempelMeldung.Meldung m = meldung.lesen("SHOP-1", "kenn-a", "CARD-1", T.plusSeconds(2)).orElseThrow();
        assertThat(m.stempel()).isEqualTo(5);
        assertThat(m.von()).isEqualTo(8);
        assertThat(m.voll()).isFalse();
        assertThat(m.wann()).isEqualTo(T);
    }

    @Test
    void nurFuerDiesesDisplayDiesenLadenDieseKarte() {
        meldung.merken("SHOP-1", "kenn-a", "CARD-1", 5, 8, false, T);
        assertThat(meldung.lesen("SHOP-1", "kenn-b", "CARD-1", T)).isEmpty();
        assertThat(meldung.lesen("SHOP-2", "kenn-a", "CARD-1", T)).isEmpty();
        assertThat(meldung.lesen("SHOP-1", "kenn-a", "CARD-2", T)).isEmpty();
        assertThat(meldung.lesen(null, "kenn-a", "CARD-1", T)).isEmpty();
        assertThat(meldung.lesen("SHOP-1", null, "CARD-1", T)).isEmpty();
    }

    @Test
    void voll_alleKreise() {
        // Karte fing nach der Praemie schon neu an (0 Stempel): trotzdem 8 von 8.
        meldung.merken("SHOP-1", "kenn-a", "CARD-1", 0, 8, true, T);
        AnzeigeStempelMeldung.Meldung m = meldung.lesen("SHOP-1", "kenn-a", "CARD-1", T).orElseThrow();
        assertThat(m.stempel()).isEqualTo(8);
        assertThat(m.voll()).isTrue();
    }

    @Test
    void stempelNieUeberDemZiel() {
        meldung.merken("SHOP-1", "kenn-a", "CARD-1", 12, 8, false, T);
        assertThat(meldung.lesen("SHOP-1", "kenn-a", "CARD-1", T).orElseThrow().stempel()).isEqualTo(8);
    }

    @Test
    void neuerStempel_hoehereNummer_ersetztDenAlten() {
        meldung.merken("SHOP-1", "kenn-a", "CARD-1", 5, 8, false, T);
        long erste = meldung.lesen("SHOP-1", "kenn-a", "CARD-1", T).orElseThrow().nr();
        meldung.merken("SHOP-1", "kenn-a", "CARD-1", 3, 8, false, T.plusSeconds(4));
        AnzeigeStempelMeldung.Meldung m = meldung.lesen("SHOP-1", "kenn-a", "CARD-1", T.plusSeconds(4)).orElseThrow();
        assertThat(m.nr()).isGreaterThan(erste);
        assertThat(m.stempel()).isEqualTo(3);
        assertThat(meldung.anzahl()).isEqualTo(1);
    }

    @Test
    void nach30Sekunden_weg() {
        meldung.merken("SHOP-1", "kenn-a", "CARD-1", 5, 8, false, T);
        assertThat(meldung.lesen("SHOP-1", "kenn-a", "CARD-1", T.plusSeconds(30))).isPresent();
        assertThat(meldung.lesen("SHOP-1", "kenn-a", "CARD-1", T.plusSeconds(31))).isEmpty();
        assertThat(meldung.anzahl()).isZero();
    }

    @Test
    void alteEintraegeFallenBeimNaechstenStempelWeg() {
        meldung.merken("SHOP-1", "kenn-a", "CARD-1", 5, 8, false, T);
        meldung.merken("SHOP-2", "kenn-b", "CARD-9", 1, 10, false, T.plusSeconds(1));
        meldung.merken("SHOP-3", "kenn-c", "CARD-7", 2, 10, false, T.plusSeconds(60));
        assertThat(meldung.anzahl()).isEqualTo(1);
    }
}
