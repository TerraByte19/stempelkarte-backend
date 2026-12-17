package com.example.stemplekarte.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Anlass zum Geschenk: nur die feste Liste, leer heisst Automatisch, und
 * Automatisch richtet sich nach dem Tag des Oeffnens.
 */
class GeschenkAnlassTest {

    @Test
    void festeListe_leerIstAutomatisch() {
        for (GeschenkAnlass a : GeschenkAnlass.values()) assertThat(GeschenkAnlass.aus(a.name())).isSameAs(a);
        assertThat(GeschenkAnlass.aus(null)).isNull();
        assertThat(GeschenkAnlass.aus("")).isNull();
        assertThat(GeschenkAnlass.aus("  ")).isNull();
        assertThat(GeschenkAnlass.aus("AUTO")).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"liebe", "Liebe", " LIEBE", "LIEBE ", "FEUERWERK", "KONFETTI", "<script>alert(1)</script>",
            "LIEBE\u0000", "OSTERN;DROP TABLE gutscheine"})
    void allesAndere_wirdAbgelehnt_ohneDenTextZuWiederholen(String wert) {
        assertThatThrownBy(() -> GeschenkAnlass.aus(wert)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unbekannter Anlass.");
    }

    @Test
    void gewaehlt_gehtVorDemDatum() {
        LocalDate weihnachten = LocalDate.of(2026, 12, 24);
        assertThat(GeschenkAnlass.feier(GeschenkAnlass.GEBURTSTAG, weihnachten)).isEqualTo("geburtstag");
        assertThat(GeschenkAnlass.feier(GeschenkAnlass.LIEBE, weihnachten)).isEqualTo("liebe");
        assertThat(GeschenkAnlass.feier(GeschenkAnlass.DANKE, weihnachten)).isEqualTo("danke");
        assertThat(GeschenkAnlass.feier(GeschenkAnlass.HALLOWEEN, weihnachten)).isEqualTo("halloween");
    }

    @ParameterizedTest
    @CsvSource({
            "2026-11-30, konfetti",
            "2026-12-01, weihnachten",
            "2026-12-24, weihnachten",
            "2026-12-26, weihnachten",
            "2026-12-27, konfetti",
            "2026-12-30, konfetti",
            "2026-12-31, silvester",
            "2027-01-01, silvester",
            "2027-01-02, konfetti",
            "2026-10-30, konfetti",
            "2026-10-31, halloween",
            "2026-11-01, konfetti",
            // Ostern 2026: 5. April. Palmsonntag bis Ostermontag.
            "2026-03-28, konfetti",
            "2026-03-29, ostern",
            "2026-04-05, ostern",
            "2026-04-06, ostern",
            "2026-04-07, konfetti",
            // Ostern 2027: 28. Maerz
            "2027-03-21, ostern",
            "2027-03-29, ostern",
            "2027-03-30, konfetti",
            "2026-07-15, konfetti"
    })
    void automatisch_nachDemTag(LocalDate tag, String feier) {
        assertThat(GeschenkAnlass.feier(null, tag)).isEqualTo(feier);
    }

    @Test
    void ostersonntag_stimmt() {
        assertThat(GeschenkAnlass.ostersonntag(2024)).isEqualTo(LocalDate.of(2024, 3, 31));
        assertThat(GeschenkAnlass.ostersonntag(2025)).isEqualTo(LocalDate.of(2025, 4, 20));
        assertThat(GeschenkAnlass.ostersonntag(2026)).isEqualTo(LocalDate.of(2026, 4, 5));
        assertThat(GeschenkAnlass.ostersonntag(2027)).isEqualTo(LocalDate.of(2027, 3, 28));
        assertThat(GeschenkAnlass.ostersonntag(2038)).isEqualTo(LocalDate.of(2038, 4, 25));
    }

    @Test
    void spalte_unbekannterWertIstAutomatisch_keinFehler() {
        GeschenkAnlassSpalte s = new GeschenkAnlassSpalte();
        assertThat(s.convertToDatabaseColumn(GeschenkAnlass.OSTERN)).isEqualTo("OSTERN");
        assertThat(s.convertToDatabaseColumn(null)).isNull();
        assertThat(s.convertToEntityAttribute("OSTERN")).isEqualTo(GeschenkAnlass.OSTERN);
        assertThat(s.convertToEntityAttribute("MUTTERTAG")).isNull();
        assertThat(s.convertToEntityAttribute(null)).isNull();
    }
}
