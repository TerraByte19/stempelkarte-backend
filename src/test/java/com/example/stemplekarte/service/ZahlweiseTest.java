package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Preise je Zahlweise: abgerundet auf ganze Euro, wie auf der Preisseite. */
class ZahlweiseTest {

    @Test
    void grundpreis_49_44_42() {
        assertThat(Preis.monatsCent(Preis.GRUND_CENT, Preis.Zahlweise.MONAT)).isEqualTo(4900);
        assertThat(Preis.monatsCent(Preis.GRUND_CENT, Preis.Zahlweise.JAHR)).isEqualTo(4400);
        assertThat(Preis.monatsCent(Preis.GRUND_CENT, Preis.Zahlweise.ZWEI_JAHRE)).isEqualTo(4200);
    }

    @Test
    void filiale_29_26_25() {
        assertThat(Preis.monatsCent(Preis.FILIALE_CENT, Preis.Zahlweise.MONAT)).isEqualTo(2900);
        assertThat(Preis.monatsCent(Preis.FILIALE_CENT, Preis.Zahlweise.JAHR)).isEqualTo(2600);
        assertThat(Preis.monatsCent(Preis.FILIALE_CENT, Preis.Zahlweise.ZWEI_JAHRE)).isEqualTo(2500);
    }

    @Test
    void festerPreisMitCent_monatlichGenau_sonstAufGanzeEuro() {
        assertThat(Preis.monatsCent(3950, Preis.Zahlweise.MONAT)).isEqualTo(3950);
        assertThat(Preis.monatsCent(3950, Preis.Zahlweise.JAHR)).isEqualTo(3600);
        assertThat(Preis.monatsCent(3950, Preis.Zahlweise.ZWEI_JAHRE)).isEqualTo(3400);
        assertThat(Preis.zeitraumCent(3950, Preis.Zahlweise.MONAT)).isEqualTo(3950);
        assertThat(Preis.zeitraumCent(3950, Preis.Zahlweise.JAHR)).isEqualTo(43_200);
        assertThat(Preis.zeitraumCent(3950, Preis.Zahlweise.ZWEI_JAHRE)).isEqualTo(81_600);
    }

    @Test
    void kleinsterPreis_einEuro_wirdNie0() {
        assertThat(Preis.monatsCent(100, Preis.Zahlweise.MONAT)).isEqualTo(100);
        assertThat(Preis.monatsCent(100, Preis.Zahlweise.JAHR)).isEqualTo(91);
        assertThat(Preis.monatsCent(100, Preis.Zahlweise.ZWEI_JAHRE)).isEqualTo(87);
        assertThat(Preis.monatsCent(0, Preis.Zahlweise.JAHR)).isZero();
    }

    @Test
    void abgebucht_wird_der_ganze_zeitraum() {
        assertThat(Preis.zeitraumCent(Preis.GRUND_CENT, Preis.Zahlweise.MONAT)).isEqualTo(4900);
        assertThat(Preis.zeitraumCent(Preis.GRUND_CENT, Preis.Zahlweise.JAHR)).isEqualTo(52_800);
        assertThat(Preis.zeitraumCent(Preis.GRUND_CENT, Preis.Zahlweise.ZWEI_JAHRE)).isEqualTo(100_800);
    }

    @Test
    void von_liestGrossUndKlein_undKenntUnsinnNicht() {
        assertThat(Preis.Zahlweise.von("jahr")).isEqualTo(Preis.Zahlweise.JAHR);
        assertThat(Preis.Zahlweise.von(" ZWEI_JAHRE ")).isEqualTo(Preis.Zahlweise.ZWEI_JAHRE);
        assertThat(Preis.Zahlweise.von("woche")).isNull();
        assertThat(Preis.Zahlweise.von(null)).isNull();
    }

    @Test
    void stand_nenntAlleDreiZahlweisen() {
        Shop s = Shop.create("z@test.invalid", "hash", "Laden", 3);
        var liste = TarifPruefung.stand(s, 0, 0).zahlweisen();
        assertThat(liste).extracting(TarifPruefung.ZahlweisePreis::id).containsExactly("MONAT", "JAHR", "ZWEI_JAHRE");
        assertThat(liste).extracting(TarifPruefung.ZahlweisePreis::monatCent).containsExactly(4900, 4400, 4200);
        assertThat(liste).extracting(TarifPruefung.ZahlweisePreis::zeitraumCent).containsExactly(4900, 52_800, 100_800);
    }

    @Test
    void stand_mitEinerFiliale_rechnetSieDazu() {
        Shop s = Shop.create("z2@test.invalid", "hash", "Laden", 3);
        s.setMaxOrte(1);
        var liste = TarifPruefung.stand(s, 0, 0).zahlweisen();
        assertThat(liste).extracting(TarifPruefung.ZahlweisePreis::monatCent).containsExactly(7800, 7000, 6700);
        assertThat(liste).extracting(TarifPruefung.ZahlweisePreis::zeitraumCent).containsExactly(7800, 84_000, 160_800);
    }

    @Test
    void stand_festerPreis_alleDreiZahlweisen_ohneFilialen() {
        Shop fest = Shop.create("z3@test.invalid", "hash", "Laden", 3);
        fest.setFesterPreisCent(3900);
        fest.setMaxOrte(1); // der feste Preis deckt die Filiale ab
        var liste = TarifPruefung.stand(fest, 0, 0).zahlweisen();
        assertThat(liste).extracting(TarifPruefung.ZahlweisePreis::id).containsExactly("MONAT", "JAHR", "ZWEI_JAHRE");
        assertThat(liste).extracting(TarifPruefung.ZahlweisePreis::monatCent).containsExactly(3900, 3500, 3400);
        assertThat(liste).extracting(TarifPruefung.ZahlweisePreis::zeitraumCent).containsExactly(3900, 42_000, 81_600);
    }

    @Test
    void stand_ohneZuZahlendenPreis_hatKeineZahlweisen() {
        Shop gratis = Shop.create("z5@test.invalid", "hash", "Laden", 3);
        gratis.setFesterPreisCent(0);
        assertThat(TarifPruefung.stand(gratis, 0, 0).zahlweisen()).isEmpty();

        Shop anfrage = Shop.create("z4@test.invalid", "hash", "Laden", 3);
        anfrage.setMaxOrte(2);
        assertThat(TarifPruefung.stand(anfrage, 0, 0).zahlweisen()).isEmpty();
    }
}
