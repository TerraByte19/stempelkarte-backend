package com.example.stemplekarte.service;

import com.example.stemplekarte.model.BetreiberHinweis;
import com.example.stemplekarte.model.ShopPayment;
import com.example.stemplekarte.model.StripeGebuehr;
import com.example.stemplekarte.repository.BetreiberHinweisRepository;
import com.example.stemplekarte.repository.ShopPaymentRepository;
import com.example.stemplekarte.repository.StripeGebuehrRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Zahlungs-Hinweise gehen nach zwoelf Monaten, gerechnet in ganzen Berliner
 * Tagen. Zahlungen und Gebuehren (Buchhaltung) und der Nachweis ueber
 * geloeschte Laeden bleiben immer.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:hinweisloeschtest;DB_CLOSE_DELAY=-1")
@ExtendWith(OutputCaptureExtension.class)
class HinweisLoeschServiceTest {

    // 10.12.2026, 4:00 Uhr Berlin. Der 10.12.2025 ist faellig, der 11.12.2025 nicht.
    private static final Instant JETZT = Instant.parse("2026-12-10T03:00:00Z");
    private static final Instant GRENZE = Instant.parse("2025-12-10T23:00:00Z");

    @Autowired private BetreiberHinweisRepository repo;
    @Autowired private ShopPaymentRepository zahlungen;
    @Autowired private StripeGebuehrRepository gebuehren;
    @Autowired private HinweisLoeschService ausgeliefert;

    private final BetreiberHinweisService melder = mock(BetreiberHinweisService.class);

    @BeforeEach
    void leeren() { repo.deleteAll(); }

    private HinweisLoeschService dienst(boolean aktiv, int max) {
        return new HinweisLoeschService(repo, melder, aktiv, max);
    }

    private String hinweis(String art, Instant am, boolean gelesen) {
        BetreiberHinweis h = BetreiberHinweis.create(art, "SHOP-1", "Café Geheim", "Abbuchung fehlgeschlagen", "Text");
        ReflectionTestUtils.setField(h, "erstelltAm", am);
        h.setGelesen(gelesen);
        return repo.saveAndFlush(h).getId();
    }

    @Test
    void genauAnDerGrenze_gelesenOderNicht() {
        String alt = hinweis("FEHLGESCHLAGEN", GRENZE.minusMillis(1), true);
        String altUngelesen = hinweis("GEBUEHR", GRENZE.minusMillis(1), false);
        String bleibt = hinweis("FEHLGESCHLAGEN", GRENZE, true);

        assertThat(dienst(true, 50).lauf(JETZT)).isEqualTo(2);

        assertThat(repo.existsById(alt)).isFalse();
        assertThat(repo.existsById(altUngelesen)).isFalse();
        assertThat(repo.existsById(bleibt)).isTrue();
        // Am naechsten Morgen ist der naechste Tag dran.
        assertThat(dienst(true, 50).lauf(Instant.parse("2026-12-11T03:00:00Z"))).isEqualTo(1);
    }

    @Test
    void nachweisUeberGeloeschteLaeden_bleibt() {
        String nachweis = hinweis("LOESCHUNG", Instant.parse("2020-01-01T12:00:00Z"), true);
        assertThat(dienst(true, 50).lauf(JETZT)).isZero();
        assertThat(repo.existsById(nachweis)).isTrue();
    }

    /** Aufbewahrungspflicht: der Dienst fasst Zahlungen und Gebuehren nicht an, egal wie alt. */
    @Test
    void zahlungenUndGebuehren_bleiben() {
        Instant uralt = Instant.parse("2020-01-01T12:00:00Z");
        ShopPayment z = ShopPayment.create("SHOP-1", "in_alt", new BigDecimal("49.00"), 1,
                null, LocalDate.of(2020, 1, 31), "STRIPE");
        ReflectionTestUtils.setField(z, "createdAt", uralt);
        zahlungen.saveAndFlush(z);
        StripeGebuehr g = StripeGebuehr.create("geb_alt", "SHOP-1", "FEHLSCHLAG", 350, "ii_1");
        ReflectionTestUtils.setField(g, "createdAt", uralt);
        gebuehren.saveAndFlush(g);
        hinweis("FEHLGESCHLAGEN", uralt, true);

        assertThat(dienst(true, 50).lauf(JETZT)).isEqualTo(1);

        assertThat(zahlungen.findByReference("in_alt")).isPresent();
        assertThat(gebuehren.existsById("geb_alt")).isTrue();
    }

    @Test
    void abWerkAus_nurAnzahlImLog(CapturedOutput log) {
        String alt = hinweis("ZURUECKGEHOLT", GRENZE.minusMillis(1), true);
        assertThat(ausgeliefert.lauf(JETZT)).isZero();
        assertThat(repo.existsById(alt)).isTrue();
        assertThat(log.getAll()).contains("Trockenlauf: wuerde 1 Zahlungs-Hinweis(e) loeschen").doesNotContain("Geheim");
    }

    @Test
    void notbremse_zuVieleAufEinmal() {
        for (int i = 0; i < 3; i++) hinweis("FEHLGESCHLAGEN", GRENZE.minusSeconds(60), true);

        assertThat(dienst(true, 2).lauf(JETZT)).isZero();
        assertThat(repo.count()).isEqualTo(3);
        verify(melder).melden(eq("LOESCHUNG"), isNull(), isNull(), eq("Löschung angehalten (Zahlungs-Hinweise)"),
                contains("HINWEIS_LOESCHUNG_MAX_PRO_LAUF"));

        assertThat(dienst(true, 3).lauf(JETZT)).isEqualTo(3);
    }

    @Test
    void nichtsFaellig_meldetNichts() {
        hinweis("FEHLGESCHLAGEN", GRENZE, true);
        assertThat(dienst(true, 0).lauf(JETZT)).isZero();
        verify(melder, never()).melden(anyString(), any(), any(), anyString(), anyString());
    }
}
