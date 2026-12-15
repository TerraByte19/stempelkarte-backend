package com.example.stemplekarte.service;

import com.example.stemplekarte.model.ScannerMessung;
import com.example.stemplekarte.repository.ScannerMessungRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** Scanner-Messungen: nur Runden aelter als sechs Monate gehen, alles Juengere bleibt. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:scanmessungloeschtest;DB_CLOSE_DELAY=-1")
@ExtendWith(OutputCaptureExtension.class)
class ScannerMessungLoeschServiceTest {

    // 15.12.2026, 4:10 Uhr Berlin. Der 15.6.2026 ist faellig, der 16.6.2026 nicht.
    // Grenze = 16.6.2026 0:00 Berlin (Sommerzeit) = 15.6. 22:00 UTC.
    private static final Instant JETZT = Instant.parse("2026-12-15T03:10:00Z");
    private static final Instant GRENZE = Instant.parse("2026-06-15T22:00:00Z");

    @Autowired private ScannerMessungRepository repo;
    @Autowired private ScannerMessungLoeschService ausgeliefert;

    private final BetreiberHinweisService melder = mock(BetreiberHinweisService.class);

    @BeforeEach
    void leeren() { repo.deleteAll(); }

    private ScannerMessungLoeschService dienst(boolean aktiv, int max) {
        return new ScannerMessungLoeschService(repo, melder, aktiv, max);
    }

    private String messung(Instant am) {
        ScannerMessung m = ScannerMessung.create("SHOP-1", "Kasse Geheim", "ios",
                "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X)", "nimiq", 420, 310, null, am);
        return repo.saveAndFlush(m).getId();
    }

    @Test
    void genauAnDerGrenze() {
        String alt = messung(GRENZE.minusMillis(1));
        String bleibt = messung(GRENZE);
        String heute = messung(JETZT);

        assertThat(dienst(true, 20000).lauf(JETZT)).isEqualTo(1);

        assertThat(repo.existsById(alt)).isFalse();
        assertThat(repo.existsById(bleibt)).isTrue();
        assertThat(repo.existsById(heute)).isTrue();
        // Am naechsten Morgen ist der 16.6. dran, heute bleibt.
        assertThat(dienst(true, 20000).lauf(Instant.parse("2026-12-16T03:10:00Z"))).isEqualTo(1);
        assertThat(repo.existsById(bleibt)).isFalse();
        assertThat(repo.existsById(heute)).isTrue();
    }

    @Test
    void ganzerTagSechsMonateZurueck_fruehUndSpaet() {
        // 15.6.2026 Berlin: 0:00 und 23:59 sind beide faellig, 16.6. 0:00 nicht.
        String frueh = messung(Instant.parse("2026-06-14T22:00:00Z"));
        String spaet = messung(Instant.parse("2026-06-15T21:59:00Z"));
        String naechsterTag = messung(Instant.parse("2026-06-15T22:00:00Z"));

        assertThat(dienst(true, 20000).lauf(JETZT)).isEqualTo(2);

        assertThat(repo.existsById(frueh)).isFalse();
        assertThat(repo.existsById(spaet)).isFalse();
        assertThat(repo.existsById(naechsterTag)).isTrue();
    }

    @Test
    void schalterAus_nichtsGeloescht_nurAnzahlImLog(CapturedOutput log) {
        String alt1 = messung(GRENZE.minusSeconds(3600));
        String alt2 = messung(Instant.parse("2026-01-01T12:00:00Z"));
        String neu = messung(JETZT);

        assertThat(dienst(false, 20000).lauf(JETZT)).isZero();
        assertThat(ausgeliefert.lauf(JETZT)).isZero();

        assertThat(repo.existsById(alt1)).isTrue();
        assertThat(repo.existsById(alt2)).isTrue();
        assertThat(repo.existsById(neu)).isTrue();
        assertThat(log.getAll()).contains("[SCANMESSUNG] Trockenlauf: wuerde 2 Scanner-Messungen loeschen")
                .doesNotContain("Geheim");
        verifyNoInteractions(melder);
    }

    @Test
    void abWerkAus_startLogSagtTrockenlauf(CapturedOutput log) {
        dienst(false, 20000);
        assertThat(log.getAll()).contains("[SCANMESSUNG] Loeschung nach 6 Monaten: Trockenlauf");
        dienst(true, 20000);
        assertThat(log.getAll()).contains("[SCANMESSUNG] Loeschung nach 6 Monaten: AKTIV");
    }

    @Test
    void nurAlteWeg_neueBleiben() {
        String sehrAlt = messung(Instant.parse("2026-01-10T08:00:00Z"));
        String alt = messung(Instant.parse("2026-05-20T08:00:00Z"));
        String fuenfMonate = messung(Instant.parse("2026-07-15T08:00:00Z"));
        String gestern = messung(Instant.parse("2026-12-14T15:00:00Z"));

        assertThat(dienst(true, 20000).lauf(JETZT)).isEqualTo(2);

        assertThat(repo.existsById(sehrAlt)).isFalse();
        assertThat(repo.existsById(alt)).isFalse();
        assertThat(repo.existsById(fuenfMonate)).isTrue();
        assertThat(repo.existsById(gestern)).isTrue();
        assertThat(repo.count()).isEqualTo(2);
    }

    @Test
    void nichtsFaellig_keinLogKeinLoeschen(CapturedOutput log) {
        messung(JETZT);
        assertThat(dienst(false, 20000).lauf(JETZT)).isZero();
        assertThat(dienst(true, 20000).lauf(JETZT)).isZero();
        assertThat(repo.count()).isEqualTo(1);
        assertThat(log.getAll()).doesNotContain("Trockenlauf: wuerde");
    }

    @Test
    void notbremse_zuVieleAufEinmal() {
        for (int i = 0; i < 3; i++) messung(GRENZE.minusSeconds(60));

        assertThat(dienst(true, 2).lauf(JETZT)).isZero();
        assertThat(repo.count()).isEqualTo(3);
        verify(melder).melden(eq("LOESCHUNG"), isNull(), isNull(), eq("Löschung angehalten (Scanner-Messungen)"),
                contains("SCANNER_MESSUNG_LOESCHUNG_MAX_PRO_LAUF"));

        assertThat(dienst(true, 3).lauf(JETZT)).isEqualTo(3);
        assertThat(repo.count()).isZero();
    }
}
