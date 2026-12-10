package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Kontaktanfrage;
import com.example.stemplekarte.model.Terminanfrage;
import com.example.stemplekarte.repository.KontaktanfrageRepository;
import com.example.stemplekarte.repository.TerminanfrageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Die Datenschutzerklaerung verspricht, dass Anfragen von der Website
 * spaetestens nach zwoelf Monaten geloescht werden - vorher blieben sie fuer
 * immer stehen. Haelt fest: genau ab welchem Eingang geloescht wird (ganze
 * Berliner Tage), dass ein Termin heute oder spaeter bleibt, und dass ohne
 * den Schalter oder bei zu vielen auf einmal nichts verschwindet.
 *
 * Laeuft gegen H2, weil die Bedingung in den Abfragen steckt. Ohne
 * @Transactional am Test: die naechtliche Aufgabe hat auch keine Transaktion.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:anfragenloeschtest;DB_CLOSE_DELAY=-1")
@ExtendWith(OutputCaptureExtension.class)
class AnfragenLoeschServiceTest {

    // 10.12.2026, 3:50 Uhr Berlin. Der 10.12.2025 ist faellig, der 11.12.2025 nicht.
    private static final Instant JETZT = Instant.parse("2026-12-10T02:50:00Z");
    private static final Instant GRENZE = Instant.parse("2025-12-10T23:00:00Z");
    private static final LocalDate HEUTE = LocalDate.of(2026, 12, 10);
    private static final LocalDate VORBEI = LocalDate.of(2025, 12, 20);

    @Autowired private KontaktanfrageRepository kontakt;
    @Autowired private TerminanfrageRepository termine;
    @Autowired private AnfragenLoeschService ausgeliefert;

    private final BetreiberHinweisService hinweise = mock(BetreiberHinweisService.class);

    @BeforeEach
    void leeren() {
        kontakt.deleteAll();
        termine.deleteAll();
    }

    private AnfragenLoeschService dienst(boolean aktiv, int max) {
        return new AnfragenLoeschService(kontakt, termine, hinweise, aktiv, max);
    }

    private String kontaktVom(Instant eingang, boolean erledigt) {
        Kontaktanfrage k = Kontaktanfrage.create("Erika Muster", "Café Geheim", "erika@test.invalid", "Hallo");
        ReflectionTestUtils.setField(k, "eingegangenAm", eingang);
        k.setErledigt(erledigt);
        return kontakt.saveAndFlush(k).getId();
    }

    private String terminVom(Instant eingang, LocalDate wunschAm) {
        return termine.saveAndFlush(Terminanfrage.create("Erika Muster", "Café Geheim", "erika@test.invalid",
                "0170 1234567", Terminanfrage.Art.TELEFON, wunschAm, "10:30", null, null, "de", eingang)).getId();
    }

    @Test
    void genauAnDerGrenze() {
        String kontaktFaellig = kontaktVom(GRENZE.minusMillis(1), false);
        String kontaktBleibt = kontaktVom(GRENZE, true);
        String terminFaellig = terminVom(GRENZE.minusMillis(1), VORBEI);
        String terminBleibt = terminVom(GRENZE, VORBEI);

        assertThat(dienst(true, 20).lauf(JETZT)).isEqualTo(2);

        assertThat(kontakt.existsById(kontaktFaellig)).isFalse();
        assertThat(kontakt.existsById(kontaktBleibt)).isTrue();
        assertThat(termine.existsById(terminFaellig)).isFalse();
        assertThat(termine.existsById(terminBleibt)).isTrue();
        verify(hinweise, never()).melden(anyString(), any(), any(), anyString(), anyString());
        // Am naechsten Morgen ist der naechste Eingangstag dran.
        assertThat(dienst(true, 20).lauf(Instant.parse("2026-12-11T02:50:00Z"))).isEqualTo(2);
    }

    @Test
    void grenze_istDerBerlinerTag() {
        assertThat(AnfragenLoeschService.grenze(JETZT)).isEqualTo(GRENZE);
        // 00:30 Uhr Berlin am 10.12., in UTC noch der 9.12.
        assertThat(AnfragenLoeschService.grenze(Instant.parse("2026-12-09T23:30:00Z"))).isEqualTo(GRENZE);
        // Sommerzeit: Mitternacht ist 22 Uhr UTC.
        assertThat(AnfragenLoeschService.grenze(Instant.parse("2026-07-01T01:50:00Z")))
                .isEqualTo(Instant.parse("2025-07-01T22:00:00Z"));
    }

    @Test
    void grenze_schaltjahr() {
        // Eingang 29.2.2028: zwoelf Monate enden am 28.2.2029, der Tag ist dann mit dran.
        assertThat(AnfragenLoeschService.grenze(Instant.parse("2029-02-28T02:50:00Z")))
                .isEqualTo(Instant.parse("2028-02-29T23:00:00Z"));
        assertThat(AnfragenLoeschService.grenze(Instant.parse("2029-02-27T02:50:00Z")))
                .isEqualTo(Instant.parse("2028-02-27T23:00:00Z"));
        // Eingang 28.2.2027: faellig am 28.2.2028, am 29.2.2028 nichts Neues.
        assertThat(AnfragenLoeschService.grenze(Instant.parse("2028-02-28T02:50:00Z")))
                .isEqualTo(Instant.parse("2027-02-28T23:00:00Z"));
        assertThat(AnfragenLoeschService.grenze(Instant.parse("2028-02-29T02:50:00Z")))
                .isEqualTo(Instant.parse("2027-02-28T23:00:00Z"));
    }

    @Test
    void terminHeuteOderSpaeter_bleibt() {
        Instant alt = Instant.parse("2025-01-01T12:00:00Z");
        String gestern = terminVom(alt, HEUTE.minusDays(1));
        String heute = terminVom(alt, HEUTE);
        String spaeter = terminVom(alt, HEUTE.plusDays(30));

        assertThat(dienst(true, 20).lauf(JETZT)).isEqualTo(1);

        assertThat(termine.existsById(gestern)).isFalse();
        assertThat(termine.existsById(heute)).isTrue();
        assertThat(termine.existsById(spaeter)).isTrue();
    }

    /** Ab Werk aus: der Dienst aus dem Spring-Kontext loescht nichts und loggt nur Zahlen. */
    @Test
    void ohneSchalter_nurAnzahlImLog(CapturedOutput log) {
        String k = kontaktVom(GRENZE.minusMillis(1), true);
        String t = terminVom(GRENZE.minusMillis(1), VORBEI);

        assertThat(ausgeliefert.lauf(JETZT)).isZero();

        assertThat(kontakt.existsById(k)).isTrue();
        assertThat(termine.existsById(t)).isTrue();
        assertThat(log.getAll()).contains("Trockenlauf: wuerde 1 Kontaktanfrage(n) und 1 Terminanfrage(n) loeschen")
                .doesNotContain("Erika").doesNotContain("Geheim").doesNotContain("erika@").doesNotContain(k, t);
    }

    /** Die Notbremse zaehlt beide Tabellen zusammen. Genau so viele wie erlaubt geht noch. */
    @Test
    void notbremse_zuVieleAufEinmal() {
        Instant alt = Instant.parse("2025-06-01T12:00:00Z");
        kontaktVom(alt, false);
        kontaktVom(alt, true);
        terminVom(alt, VORBEI);

        assertThat(dienst(true, 2).lauf(JETZT)).isZero();

        assertThat(kontakt.count()).isEqualTo(2);
        assertThat(termine.count()).isEqualTo(1);
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(hinweise).melden(eq("LOESCHUNG"), isNull(), isNull(), eq("Löschung angehalten (Anfragen)"), text.capture());
        assertThat(text.getValue()).contains("3 Kontakt- und Terminanfragen", "ANFRAGEN_LOESCHUNG_MAX_PRO_LAUF")
                .doesNotContain("Erika");

        assertThat(dienst(true, 3).lauf(JETZT)).isEqualTo(3);
        assertThat(kontakt.count() + termine.count()).isZero();
    }
}
