package com.example.stemplekarte.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Ein Tarif: ein Preis fuer alle, Filialen kosten extra, fester Preis geht vor. */
class PreisTest {

    @Test
    void einStandort_49Euro() {
        Preis.Ergebnis e = Preis.monatsPreis(null, false, 0);
        assertThat(e.art()).isEqualTo(Preis.Art.NORMAL);
        assertThat(e.cent()).isEqualTo(4900);
    }

    @Test
    void eineWeitereFiliale_49plus29() {
        Preis.Ergebnis e = Preis.monatsPreis(null, false, 1);
        assertThat(e.art()).isEqualTo(Preis.Art.FILIALEN);
        assertThat(e.cent()).isEqualTo(7800);
    }

    @Test
    void abDreiFilialen_aufAnfrage_ohneBetrag() {
        Preis.Ergebnis e = Preis.monatsPreis(null, false, 2);
        assertThat(e.art()).isEqualTo(Preis.Art.ANFRAGE);
        assertThat(e.cent()).isNull();
        assertThat(Preis.monatsPreis(null, false, 9).art()).isEqualTo(Preis.Art.ANFRAGE);
    }

    @Test
    void kette_immerAufAnfrage() {
        assertThat(Preis.monatsPreis(null, true, 0).art()).isEqualTo(Preis.Art.ANFRAGE);
    }

    @Test
    void festerPreis_gehtVorAllem_auchNull() {
        Preis.Ergebnis e = Preis.monatsPreis(2000, true, 5);
        assertThat(e.art()).isEqualTo(Preis.Art.FEST);
        assertThat(e.cent()).isEqualTo(2000);
        assertThat(Preis.monatsPreis(0, false, 0).cent()).isZero();
    }

    @Test
    void negativeFilialen_zaehlenAlsKeine() {
        assertThat(Preis.monatsPreis(null, false, -3).art()).isEqualTo(Preis.Art.NORMAL);
    }

    @Test
    void euro_glattOhneKomma_sonstZweiStellen() {
        assertThat(Preis.euro(4900)).isEqualTo("49 €");
        assertThat(Preis.euro(3950)).isEqualTo("39,50 €");
        assertThat(Preis.euro(0)).isEqualTo("0 €");
    }
}
