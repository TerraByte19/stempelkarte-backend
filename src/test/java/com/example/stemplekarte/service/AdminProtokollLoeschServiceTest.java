package com.example.stemplekarte.service;

import com.example.stemplekarte.model.AdminZugriff;
import com.example.stemplekarte.repository.AdminZugriffRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** Protokoll der Admin-Zugriffe: nur Eintraege aelter als zwoelf Monate gehen, alles Juengere bleibt. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:protokollloeschtest;DB_CLOSE_DELAY=-1")
@ExtendWith(OutputCaptureExtension.class)
class AdminProtokollLoeschServiceTest {

    // 10.12.2026, 4:05 Uhr Berlin. Der 10.12.2025 ist faellig, der 11.12.2025 nicht.
    private static final Instant JETZT = Instant.parse("2026-12-10T03:05:00Z");
    private static final Instant GRENZE = Instant.parse("2025-12-10T23:00:00Z");

    @Autowired private AdminZugriffRepository repo;
    @Autowired private AdminProtokollLoeschService ausgeliefert;

    private final BetreiberHinweisService melder = mock(BetreiberHinweisService.class);

    @BeforeEach
    void leeren() { repo.deleteAll(); }

    private AdminProtokollLoeschService dienst(boolean aktiv, int max) {
        return new AdminProtokollLoeschService(repo, melder, aktiv, max);
    }

    private String eintrag(Instant am) {
        AdminZugriff z = AdminZugriff.create("SHOP-1", "Café Geheim", AdminZugriff.ZUGANG, null, "203.0.113.7");
        ReflectionTestUtils.setField(z, "zeitpunkt", am);
        return repo.saveAndFlush(z).getId();
    }

    @Test
    void genauAnDerGrenze() {
        String alt = eintrag(GRENZE.minusMillis(1));
        String bleibt = eintrag(GRENZE);
        String heute = eintrag(JETZT);

        assertThat(dienst(true, 200).lauf(JETZT)).isEqualTo(1);

        assertThat(repo.existsById(alt)).isFalse();
        assertThat(repo.existsById(bleibt)).isTrue();
        assertThat(repo.existsById(heute)).isTrue();
        assertThat(dienst(true, 200).lauf(Instant.parse("2026-12-11T03:05:00Z"))).isEqualTo(1);
    }

    @Test
    void abWerkAus_nurAnzahlImLog(CapturedOutput log) {
        String alt = eintrag(GRENZE.minusMillis(1));
        assertThat(ausgeliefert.lauf(JETZT)).isZero();
        assertThat(repo.existsById(alt)).isTrue();
        assertThat(log.getAll()).contains("Trockenlauf: wuerde 1 Eintraege im Zugriffsprotokoll loeschen")
                .doesNotContain("Geheim").doesNotContain("203.0.113.7");
    }

    @Test
    void notbremse_zuVieleAufEinmal() {
        for (int i = 0; i < 3; i++) eintrag(GRENZE.minusSeconds(60));

        assertThat(dienst(true, 2).lauf(JETZT)).isZero();
        assertThat(repo.count()).isEqualTo(3);
        verify(melder).melden(eq("LOESCHUNG"), isNull(), isNull(), eq("Löschung angehalten (Zugriffsprotokoll)"),
                contains("ADMIN_PROTOKOLL_LOESCHUNG_MAX_PRO_LAUF"));

        assertThat(dienst(true, 3).lauf(JETZT)).isEqualTo(3);
    }
}
