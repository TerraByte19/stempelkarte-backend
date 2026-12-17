package com.example.stemplekarte.config;

import com.example.stemplekarte.model.GuthabenKonto;
import com.example.stemplekarte.model.Gutschein;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.persister.entity.AbstractEntityPersister;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Startpruefung der Guthaben-Tabellen, auf einer eigenen H2-Datenbank: hier
 * wird absichtlich kaputt gemacht und wieder repariert. Haelt fest: eine
 * richtig aufgeruestete Datenbank geht immer durch, egal wie die Regeln heissen
 * und in welcher Reihenfolge ihre Spalten stehen; fehlende Tabellen, Spalten und
 * Unique-Regeln brechen den Start mit Namen ab; kann die Pruefung selbst nicht
 * lesen, startet der Server trotzdem.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:schemapruefung;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password="})
class GuthabenSchemaPruefungTest {

    @Autowired private GuthabenSchemaPruefung pruefung;
    @Autowired private EntityManagerFactory emf;
    @Autowired private DataSource datenbank;
    @Autowired private JdbcTemplate jdbc;

    private interface Schritt { void los() throws Exception; }

    /** Kaputt machen, pruefen, reparieren: danach ist wieder alles da. */
    private List<String> mit(String kaputt, String heil) throws Exception {
        jdbc.execute(kaputt);
        try {
            return pruefung.fehlendes();
        } finally {
            jdbc.execute(heil);
            assertThat(pruefung.fehlendes()).as("nach " + heil).isEmpty();
        }
    }

    /** Name der Unique-Regel ueber genau diese Spalten (H2 schreibt gross). */
    private String regel(String tabelle, String... spalten) {
        return jdbc.queryForList("select tc.constraint_name from information_schema.table_constraints tc "
                        + "join information_schema.key_column_usage k on k.constraint_name = tc.constraint_name "
                        + "and k.table_name = tc.table_name where tc.table_name = ? and tc.constraint_type = 'UNIQUE' "
                        + "group by tc.constraint_name having count(*) = ? and sum(case when k.column_name in ("
                        + String.join(", ", java.util.Collections.nCopies(spalten.length, "?")) + ") then 1 else 0 end) = ?",
                String.class, argumente(tabelle, spalten)).get(0);
    }

    private static Object[] argumente(String tabelle, String... spalten) {
        Object[] a = new Object[spalten.length + 3];
        a[0] = tabelle.toUpperCase();
        a[1] = spalten.length;
        for (int i = 0; i < spalten.length; i++) a[i + 2] = spalten[i].toUpperCase();
        a[a.length - 1] = spalten.length;
        return a;
    }

    @Test
    void frischeDatenbank_allesDa_startGehtDurch() throws Exception {
        assertThat(pruefung.fehlendes()).isEmpty();
        pruefung.pruefe();
    }

    @Test
    void fehlendeSpalte_mitIhrerUniqueRegel() throws Exception {
        assertThat(mit("alter table guthaben_konten drop column zahl_code",
                "alter table guthaben_konten add column zahl_code varchar(43); "
                        + "alter table guthaben_konten add constraint uk_wieder unique (zahl_code)"))
                .containsExactly("Spalte guthaben_konten.zahl_code", "Unique-Regel guthaben_konten (zahl_code)");
        assertThat(mit("alter table guthaben_ereignisse drop column anzahl",
                "alter table guthaben_ereignisse add column anzahl integer"))
                .containsExactly("Spalte guthaben_ereignisse.anzahl");
    }

    @Test
    void fehlendeUniqueRegel_auchUeberZweiSpalten() throws Exception {
        String name = regel("gutscheine", "shop_id", "idempotenz_key");
        assertThat(mit("alter table gutscheine drop constraint " + name,
                // Anderer Name, andere Reihenfolge: zaehlt genauso.
                "alter table gutscheine add constraint ukx9zufall unique (idempotenz_key, shop_id)"))
                .containsExactly("Unique-Regel gutscheine (shop_id, idempotenz_key)");
        // Nur ueber eine der beiden Spalten ist nicht dieselbe Regel.
        String neu = regel("gutscheine", "shop_id", "idempotenz_key");
        assertThat(mit("alter table gutscheine drop constraint " + neu + "; "
                        + "create index nur_key on gutscheine (idempotenz_key)",
                "drop index nur_key; alter table gutscheine add constraint uk_gutschein_key unique (shop_id, idempotenz_key)"))
                .containsExactly("Unique-Regel gutscheine (shop_id, idempotenz_key)");
    }

    @Test
    void fehlendeTabelle() throws Exception {
        assertThat(mit("alter table guthaben_ersetzungen rename to weg_ersetzungen",
                "alter table weg_ersetzungen rename to guthaben_ersetzungen"))
                .containsExactly("Tabelle guthaben_ersetzungen");
    }

    @Test
    void abbruch_nenntWasFehlt() throws Exception {
        jdbc.execute("alter table guthaben_buchungen drop column geraet");
        try {
            assertThatThrownBy(pruefung::pruefe).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Start abgebrochen").hasMessageContaining("Spalte guthaben_buchungen.geraet")
                    .hasMessageContaining("bisherige Version bleibt online");
        } finally {
            jdbc.execute("alter table guthaben_buchungen add column geraet varchar(16)");
        }
    }

    // ── Kann die Pruefung nicht lesen, startet der Server trotzdem ─────────

    @Test
    void keineVerbindung_startGehtWeiter() {
        DataSource kaputt = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{DataSource.class},
                (p, m, a) -> { throw new SQLException("Verbindung weg", "08006"); });
        new GuthabenSchemaPruefung(emf, kaputt).pruefe();
    }

    /** Zeigt der Katalog gar keinen Index, nicht einmal den Primaerschluessel, heisst "fehlt" nichts. */
    @Test
    void leererKatalog_keinAbbruch() throws Exception {
        DataSource ohneIndexe = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{DataSource.class},
                (p, m, a) -> m.getName().equals("getConnection") ? ohneIndexe(datenbank.getConnection()) : m.invoke(datenbank, a));
        GuthabenSchemaPruefung p = new GuthabenSchemaPruefung(emf, ohneIndexe);
        assertThat(p.fehlendes()).isEmpty();
        p.pruefe();
    }

    private static Connection ohneIndexe(Connection echt) {
        return (Connection) Proxy.newProxyInstance(GuthabenSchemaPruefungTest.class.getClassLoader(), new Class<?>[]{Connection.class},
                (p, m, a) -> {
                    if (!m.getName().equals("getMetaData")) return m.invoke(echt, a);
                    DatabaseMetaData md = echt.getMetaData();
                    return Proxy.newProxyInstance(GuthabenSchemaPruefungTest.class.getClassLoader(),
                            new Class<?>[]{DatabaseMetaData.class}, (q, n, b) -> n.getName().equals("getIndexInfo")
                                    ? echt.createStatement().executeQuery("select 1 as x where 1 = 0") : n.invoke(md, b));
                });
    }

    // ── Was geprueft wird, kommt aus den Entities ────────────────────────────

    @Test
    void alleGuthabenTabellenSindDabei() {
        var hibernate = emf.unwrap(SessionFactoryImplementor.class);
        Set<Class<?>> guthaben = hibernate.getMappingMetamodel().streamEntityDescriptors()
                .filter(d -> d instanceof AbstractEntityPersister a
                        && (a.getTableName().startsWith("guthaben_") || a.getTableName().equals("gutscheine")))
                .map(d -> (Class<?>) d.getMappedClass()).collect(Collectors.toSet());
        assertThat(guthaben).containsExactlyInAnyOrderElementsOf(GuthabenSchemaPruefung.TABELLEN);
    }

    @Test
    void regeln_ausDenAnnotationen() {
        assertThat(GuthabenSchemaPruefung.regeln(GuthabenKonto.class))
                .containsExactlyInAnyOrder(Set.of("zahl_code"), Set.of("seiten_code"));
        assertThat(GuthabenSchemaPruefung.regeln(Gutschein.class)).containsExactlyInAnyOrder(
                Set.of("shop_id", "idempotenz_key"), Set.of("kassen_hash"), Set.of("geschenk_hash"), Set.of("verwaltungs_hash"));
    }
}
