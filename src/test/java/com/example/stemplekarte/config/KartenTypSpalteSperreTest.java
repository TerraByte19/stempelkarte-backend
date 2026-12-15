package com.example.stemplekarte.config;

import com.example.stemplekarte.service.GuthabenTestBasis;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Nur gegen Postgres (GUTHABEN_TEST_URL, siehe GuthabenTestBasis): H2 kennt
 * weder lock_timeout noch diese Warteschlange. Die alte Instanz haelt beim
 * Deploy eine Transaktion auf cards. Haelt fest: der Start wartet hoechstens
 * die Zeitgrenze, andere Abfragen haengen nicht laenger mit, und nach der
 * Freigabe raeumt der naechste Versuch die alte Regel weg.
 */
@EnabledIfEnvironmentVariable(named = "GUTHABEN_TEST_URL", matches = "jdbc:postgresql:.*")
@ExtendWith(OutputCaptureExtension.class)
class KartenTypSpalteSperreTest extends GuthabenTestBasis {

    private static final long GRENZE = KartenTypSpalte.SPERRE_WARTEN.toMillis();

    @Autowired private DataSource dataSource;
    @Autowired private PlatformTransactionManager manager;
    @Autowired private TaskScheduler scheduler;

    private KartenTypSpalte spalte;

    @BeforeEach
    void alteRegel() {
        spalte = new KartenTypSpalte(new JdbcTemplate(dataSource), manager, scheduler);
        jdbc.execute("alter table cards add constraint alte_regel check (type in ('STAMP', 'POINTS')) not valid");
    }

    @AfterEach
    void regelWeg() { jdbc.execute("alter table cards drop constraint if exists alte_regel"); }

    private boolean regelDa() {
        return jdbc.queryForObject("select count(*) from pg_constraint where conname = 'alte_regel'", Long.class) > 0;
    }

    /** Wie eine lange Transaktion der alten Instanz: hat cards nur gelesen und ist noch offen. */
    private Connection sperre() throws Exception {
        Connection c = dataSource.getConnection();
        c.setAutoCommit(false);
        try (var s = c.createStatement()) {
            s.executeQuery("select count(*) from cards").close();
        }
        return c;
    }

    @Test
    void gesperrt_startWartetKurz_abfragenAuch_nachFreigabeIstDieRegelWeg(CapturedOutput log) throws Exception {
        spalte.pausen(List.of(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1)));
        try (Connection alt = sperre()) {
            long start = System.nanoTime();
            CompletableFuture<Void> lauf = CompletableFuture.runAsync(() -> spalte.run(null));
            Thread.sleep(500);
            long frage = System.nanoTime();
            jdbc.queryForObject("select count(*) from cards", Long.class);
            long gewartet = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - frage);
            lauf.get(20, TimeUnit.SECONDS);
            long gedauert = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

            // Untere Grenze: sonst haette gar nichts gesperrt und der Test bewiese nichts.
            assertThat(gewartet).isBetween(1000L, GRENZE + 1000);
            assertThat(gedauert).isBetween(GRENZE - 100, GRENZE + 1500);
            assertThat(regelDa()).isTrue();
            assertThat(log.getAll()).contains("cards ist gerade gesperrt").contains("naechster Versuch in 1 s");
            alt.rollback();
        }
        Instant ende = Instant.now().plusSeconds(15);
        while (regelDa() && Instant.now().isBefore(ende)) Thread.sleep(100);
        assertThat(regelDa()).isFalse();
    }

    @Test
    void bleibtGesperrt_gibtNachDenVersuchenAuf(CapturedOutput log) throws Exception {
        spalte.pausen(List.of(Duration.ofMillis(100)));
        try (Connection alt = sperre()) {
            spalte.run(null);
            Instant ende = Instant.now().plusSeconds(15);
            while (!log.getAll().contains("nach 2 Versuchen") && Instant.now().isBefore(ende)) Thread.sleep(100);
            assertThat(log.getAll()).contains("nach 2 Versuchen nicht geprueft");
            alt.rollback();
        }
        Thread.sleep(500);
        assertThat(regelDa()).as("kein weiterer Versuch").isTrue();
        // Die Zeitgrenze galt nur in jener Transaktion, nicht fuer die Verbindung im Pool.
        assertThat(jdbc.queryForObject("show lock_timeout", String.class)).isEqualTo("0");
        assertThat(spalte.pruefe()).isEqualTo(1);
    }
}
