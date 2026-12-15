package com.example.stemplekarte.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Zahlen, Zeiten und Kurzzeichen des Daten-Exports, ohne Datenbank. */
class DatenExportFormatTest {

    @Test
    void dezimal_mitKommaUndVorzeichen() {
        assertThat(DatenExportService.dezimal(1250)).isEqualTo("12,5");
        assertThat(DatenExportService.dezimal(300)).isEqualTo("3");
        assertThat(DatenExportService.dezimal(1205)).isEqualTo("12,05");
        // PointsMath.formatiere verliert hier das Minus - im Verlauf zaehlt es.
        assertThat(DatenExportService.dezimal(-50)).isEqualTo("-0,5");
        assertThat(DatenExportService.dezimal(0)).isEqualTo("0");
    }

    @Test
    void zeit_isoMitBerlinerZone_ohneBruchteile() {
        assertThat(DatenExportService.zeit(Instant.parse("2026-12-15T10:04:09.123Z")))
                .isEqualTo("2026-12-15T11:04:09+01:00");
        assertThat(DatenExportService.zeit(Instant.parse("2026-07-01T10:00:00Z")))
                .isEqualTo("2026-07-01T12:00:00+02:00");
        assertThat(DatenExportService.zeit(null)).isNull();
    }

    @Test
    void kurzzeichen_gleichInnerhalb_andersZwischenExporten_leerOhneId() {
        DatenExportService.Kurzzeichen a = new DatenExportService.Kurzzeichen();
        DatenExportService.Kurzzeichen b = new DatenExportService.Kurzzeichen();
        assertThat(a.kunde("CUST-1")).isEqualTo(a.kunde("CUST-1")).matches("KU-[0-9a-f]{12}");
        assertThat(a.kunde("CUST-1")).isNotEqualTo(a.kunde("CUST-2"));
        assertThat(a.kunde("CUST-1")).isNotEqualTo(b.kunde("CUST-1"));
        assertThat(a.kunde(null)).isEmpty();
        assertThat(a.filialeOderHaupt(null)).isEqualTo("HAUPT");
        assertThat(a.filialeOderHaupt("ORT-1")).startsWith("FI-");
    }

    @Test
    void koordinate_ohneExponent() {
        assertThat(DatenExportService.koordinate(52.5)).isEqualTo("52,5");
        assertThat(DatenExportService.koordinate(0.0001)).isEqualTo("0,0001");
        assertThat(DatenExportService.koordinate(-0.00001)).isEqualTo("-0,00001");
        assertThat(DatenExportService.koordinate(100.0)).isEqualTo("100");
        assertThat(DatenExportService.koordinate(0.0)).isEqualTo("0");
    }

    @Test
    void drossel_vollUndMerke_zaehlenNurGemerkte() {
        Drossel d = new Drossel(2, java.time.Duration.ofHours(1));
        Instant t = Instant.parse("2026-12-15T10:00:00Z");
        assertThat(d.voll("a", t)).isFalse();
        assertThat(d.voll("a", t)).isFalse();   // nachsehen zaehlt nicht
        d.merke("a", t);
        assertThat(d.voll("a", t)).isFalse();
        d.merke("a", t);
        assertThat(d.voll("a", t)).isTrue();
        assertThat(d.voll("b", t)).isFalse();
        // Nach dem Fenster wieder frei.
        assertThat(d.voll("a", t.plusSeconds(3601))).isFalse();
    }

    @Test
    void csvWerte() {
        assertThat(DatenExportService.Csv.wert(true)).isEqualTo("ja");
        assertThat(DatenExportService.Csv.wert(false)).isEqualTo("nein");
        assertThat(DatenExportService.Csv.wert(null)).isEmpty();
        assertThat(DatenExportService.Csv.wert(Instant.parse("2026-12-15T10:00:00Z")))
                .isEqualTo("2026-12-15T11:00:00+01:00");
    }

    @Test
    @SuppressWarnings("unchecked")
    void jedeAbfrage_mitZeitlimit() {
        EntityManager em = Mockito.mock(EntityManager.class);
        TypedQuery<String> q = Mockito.mock(TypedQuery.class);
        Mockito.when(em.createQuery(Mockito.anyString(), Mockito.eq(String.class))).thenReturn(q);
        Mockito.when(q.setHint(Mockito.anyString(), Mockito.any())).thenReturn(q);
        DatenExportService d = new DatenExportService();
        ReflectionTestUtils.setField(d, "em", em);
        assertThat(d.abfrage("select 1", String.class)).isSameAs(q);
        Mockito.verify(q).setHint("jakarta.persistence.query.timeout", 5 * 60 * 1000);
    }
}
