package com.example.stemplekarte.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** Ein Tarif: Preis aus Kartenstufe und Filialen, fester Preis geht vor. */
class PreisTest {

    private static final LocalDate HEUTE = LocalDate.of(2026, 11, 29);

    @Test
    void einStandort_ohneDatum_klein() {
        Preis.Ergebnis e = Preis.monatsPreis(null, false, 0, null, HEUTE);
        assertThat(e.art()).isEqualTo(Preis.Art.KLEIN);
        assertThat(e.cent()).isEqualTo(2900);
    }

    @Test
    void einStandort_datumInDerZukunft_nochKlein_abDemTagGross() {
        LocalDate ab = LocalDate.of(2026, 12, 1);
        assertThat(Preis.monatsPreis(null, false, 0, ab, HEUTE).art()).isEqualTo(Preis.Art.KLEIN);
        assertThat(Preis.monatsPreis(null, false, 0, ab, ab.minusDays(1)).cent()).isEqualTo(2900);
        Preis.Ergebnis amTag = Preis.monatsPreis(null, false, 0, ab, ab);
        assertThat(amTag.art()).isEqualTo(Preis.Art.GROSS);
        assertThat(amTag.cent()).isEqualTo(4900);
        assertThat(Preis.monatsPreis(null, false, 0, ab, ab.plusDays(40)).cent()).isEqualTo(4900);
    }

    @Test
    void eineWeitereFiliale_49plus29_egalWieVieleKarten() {
        Preis.Ergebnis e = Preis.monatsPreis(null, false, 1, null, HEUTE);
        assertThat(e.art()).isEqualTo(Preis.Art.FILIALEN);
        assertThat(e.cent()).isEqualTo(7800);
        assertThat(Preis.monatsPreis(null, false, 1, HEUTE.minusDays(5), HEUTE).cent()).isEqualTo(7800);
    }

    @Test
    void abDreiFilialen_aufAnfrage_ohneBetrag() {
        Preis.Ergebnis e = Preis.monatsPreis(null, false, 2, null, HEUTE);
        assertThat(e.art()).isEqualTo(Preis.Art.ANFRAGE);
        assertThat(e.cent()).isNull();
        assertThat(Preis.monatsPreis(null, false, 9, null, HEUTE).art()).isEqualTo(Preis.Art.ANFRAGE);
    }

    @Test
    void kette_immerAufAnfrage() {
        assertThat(Preis.monatsPreis(null, true, 0, null, HEUTE).art()).isEqualTo(Preis.Art.ANFRAGE);
    }

    @Test
    void festerPreis_gehtVorAllem_auchNull() {
        Preis.Ergebnis e = Preis.monatsPreis(3900, true, 5, HEUTE.minusDays(1), HEUTE);
        assertThat(e.art()).isEqualTo(Preis.Art.FEST);
        assertThat(e.cent()).isEqualTo(3900);
        assertThat(Preis.monatsPreis(0, false, 0, null, HEUTE).cent()).isZero();
    }

    @Test
    void negativeFilialen_zaehlenAlsKeine() {
        assertThat(Preis.monatsPreis(null, false, -3, null, HEUTE).art()).isEqualTo(Preis.Art.KLEIN);
    }

    @Test
    void ersterDesFolgemonats_auchUeberDenJahreswechsel() {
        assertThat(Preis.ersterDesFolgemonats(LocalDate.of(2026, 11, 29))).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(Preis.ersterDesFolgemonats(LocalDate.of(2026, 12, 1))).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(Preis.ersterDesFolgemonats(LocalDate.of(2026, 12, 31))).isEqualTo(LocalDate.of(2027, 1, 1));
    }

    @Test
    void euro_glattOhneKomma_sonstZweiStellen() {
        assertThat(Preis.euro(2900)).isEqualTo("29 €");
        assertThat(Preis.euro(3950)).isEqualTo("39,50 €");
        assertThat(Preis.euro(0)).isEqualTo("0 €");
    }
}
