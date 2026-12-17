package com.example.stemplekarte.config;

import com.example.stemplekarte.service.GuthabenTestBasis;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;

import javax.sql.DataSource;
import java.sql.Connection;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Nur gegen Postgres (GUTHABEN_TEST_URL, siehe GuthabenTestBasis). Haelt fest:
 * Regeln mit Zufallsnamen wie live (uk1b5kxx...) gehen durch; ein Unique-Index
 * nur fuer einen Teil der Zeilen zaehlt nicht; und haelt jemand eine Tabelle
 * gesperrt, wartet die Pruefung kurz und laesst den Start dann weiterlaufen.
 */
@EnabledIfEnvironmentVariable(named = "GUTHABEN_TEST_URL", matches = "jdbc:postgresql:.*")
class GuthabenSchemaPruefungPostgresTest extends GuthabenTestBasis {

    @Autowired private GuthabenSchemaPruefung pruefung;
    @Autowired private DataSource datenbank;

    private String regel(String tabelle, String spalten) {
        return jdbc.queryForObject("select i.relname from pg_index x join pg_class i on i.oid = x.indexrelid "
                + "join pg_class c on c.oid = x.indrelid where c.relname = ? and x.indisunique and not x.indisprimary "
                + "and (select string_agg(a.attname, ',' order by a.attname) from pg_attribute a "
                + "where a.attrelid = c.oid and a.attnum = any(x.indkey)) = ?", String.class, tabelle, spalten);
    }

    @Test
    void zufallsnamen_undTeilIndex() throws Exception {
        assertThat(pruefung.fehlendes()).isEmpty();
        String name = regel("gutscheine", "kassen_hash");
        jdbc.execute("alter table gutscheine drop constraint " + name);
        try {
            jdbc.execute("create unique index nur_offene on gutscheine (kassen_hash) where status = 'OFFEN'");
            assertThat(pruefung.fehlendes()).containsExactly("Unique-Regel gutscheine (kassen_hash)");
        } finally {
            jdbc.execute("drop index if exists nur_offene");
            jdbc.execute("alter table gutscheine add constraint ukaois9r0mepcf4qxo255cufnw4 unique (kassen_hash)");
        }
        assertThat(pruefung.fehlendes()).isEmpty();
    }

    @Test
    void gesperrt_keinAbbruch() throws Exception {
        try (Connection alt = datenbank.getConnection()) {
            alt.setAutoCommit(false);
            try (var s = alt.createStatement()) {
                s.execute("lock table guthaben_buchungen in access exclusive mode");
            }
            long start = System.nanoTime();
            pruefung.pruefe();
            assertThat((System.nanoTime() - start) / 1_000_000).isBetween(4_000L, 15_000L);
            alt.rollback();
        }
        assertThat(pruefung.fehlendes()).isEmpty();
    }

    @Test
    void fehlendeSpalte_abbruch() {
        jdbc.execute("alter table guthaben_konten drop column seiten_code");
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(pruefung::pruefe).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Spalte guthaben_konten.seiten_code")
                    .hasMessageContaining("Unique-Regel guthaben_konten (seiten_code)");
        } finally {
            jdbc.execute("alter table guthaben_konten add column seiten_code varchar(43)");
            jdbc.execute("alter table guthaben_konten add constraint uk_wieder_seite unique (seiten_code)");
        }
    }
}
