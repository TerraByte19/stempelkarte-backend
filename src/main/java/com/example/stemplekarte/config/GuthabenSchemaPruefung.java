package com.example.stemplekarte.config;

import com.example.stemplekarte.model.Gutschein;
import com.example.stemplekarte.model.GuthabenBuchung;
import com.example.stemplekarte.model.GuthabenEreignis;
import com.example.stemplekarte.model.GuthabenErsetzung;
import com.example.stemplekarte.model.GuthabenKonto;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.Column;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.persister.entity.AbstractEntityPersister;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Bricht den Start ab, wenn den Guthaben-Tabellen eine Spalte oder eine
 * Unique-Regel fehlt.
 *
 * ddl-auto: update meldet Fehler nur als WARN und startet trotzdem. Eine neue
 * Pflichtspalte laesst sich aber nicht anlegen, wenn schon Zeilen da sind
 * (zahl_code in guthaben_konten), eine Unique-Regel nicht bei doppelten
 * Werten. Der Server liefe dann, und jedes Bezahlen scheiterte - oder ein
 * Vorgang liesse sich doppelt buchen. Bricht der Start ab, laesst Render die
 * alte Version online.
 *
 * Liest nur und repariert nichts; was ddl-auto im selben Start schon angelegt
 * hat, bleibt (nullbare Spalten, damit laeuft die alte Version weiter).
 * Gesucht wird nach Spalten, nicht nach Namen:
 * die Regeln heissen je nach Weg anders (uk_..., uk1b5kxx...). Was gebraucht
 * wird, sagen die Entities selbst, eine zweite Liste wuerde veralten.
 *
 * Ein falscher Abbruch waere schlimmer als der Fehler: abgebrochen wird nur,
 * wenn die Datenbank ausdruecklich sagt, dass etwas fehlt. Geht die Pruefung
 * selbst schief (Zeit um, Sperre, Katalog leer), steht es im Log und der Start
 * geht weiter.
 */
@Component
public class GuthabenSchemaPruefung {

    private static final Logger log = LoggerFactory.getLogger(GuthabenSchemaPruefung.class);

    static final List<Class<?>> TABELLEN = List.of(GuthabenKonto.class, GuthabenBuchung.class, Gutschein.class,
            GuthabenErsetzung.class, GuthabenEreignis.class);

    /** Tabelle oder Spalte gibt es nicht: zuerst Postgres, dann H2. */
    private static final Set<String> FEHLT = Set.of("42P01", "42703", "42S02", "42S03", "42S04", "42S22");
    private static final int HOECHSTENS_SEKUNDEN = 5;

    private final SessionFactoryImplementor hibernate;
    private final DataSource datenbank;

    /**
     * Die EntityManagerFactory als Abhaengigkeit heisst auch: ddl-auto ist schon
     * durch. Den Port oeffnet Spring erst nach allen Beans, bei einem Abbruch
     * also nie: die Gesundheitspruefung von Render schlaegt fehl.
     */
    public GuthabenSchemaPruefung(EntityManagerFactory emf, DataSource datenbank) {
        this.hibernate = emf.unwrap(SessionFactoryImplementor.class);
        this.datenbank = datenbank;
    }

    @PostConstruct
    void pruefe() {
        List<String> fehlt;
        try {
            fehlt = fehlendes();
        } catch (SQLException | RuntimeException e) {
            log.warn("[SCHEMA] Guthaben-Tabellen nicht geprueft, der Start geht weiter: {}", e.toString());
            return;
        }
        if (fehlt.isEmpty()) return;
        String text = "Start abgebrochen: In der Datenbank fehlt fuer das Guthaben " + String.join(", ", fehlt)
                + ". Die bisherige Version bleibt online und laeuft mit dieser Datenbank weiter. Der Grund steht weiter "
                + "oben im Log als WARN von Hibernate (\"Error executing DDL\").";
        log.error("[SCHEMA] {}", text);
        throw new IllegalStateException(text);
    }

    /** Leer = alles da. */
    List<String> fehlendes() throws SQLException {
        List<String> fehlt = new ArrayList<>();
        try (Connection c = datenbank.getConnection()) {
            for (Class<?> entity : TABELLEN) {
                var tabelle = (AbstractEntityPersister) hibernate.getMappingMetamodel().getEntityDescriptor(entity);
                String name = tabelle.getTableName();
                if (!liest(c, name, "1")) {
                    fehlt.add("Tabelle " + name);
                    continue;
                }
                List<String> spalten = spalten(tabelle);
                if (!liest(c, name, String.join(", ", spalten))) {
                    for (String s : spalten) if (!liest(c, name, s)) fehlt.add("Spalte " + name + "." + s);
                }
                Collection<Set<String>> da = eindeutige(c, name);
                // Den Primaerschluessel hat jede Tabelle. Ohne ihn zeigt der Katalog nichts, und "fehlt" hiesse nichts.
                if (!da.contains(Set.of(tabelle.getIdentifierColumnNames()))) {
                    log.warn("[SCHEMA] Unique-Regeln von {} nicht geprueft: der Katalog zeigt keine.", name);
                    continue;
                }
                for (Set<String> regel : regeln(entity)) {
                    if (!da.contains(regel)) fehlt.add("Unique-Regel " + name + " (" + String.join(", ", regel) + ")");
                }
            }
        }
        return fehlt;
    }

    private static List<String> spalten(AbstractEntityPersister tabelle) {
        Set<String> out = new LinkedHashSet<>(Arrays.asList(tabelle.getIdentifierColumnNames()));
        for (String feld : tabelle.getPropertyNames()) out.addAll(Arrays.asList(tabelle.getPropertyColumnNames(feld)));
        return List.copyOf(out);
    }

    static List<Set<String>> regeln(Class<?> entity) {
        List<Set<String>> out = new ArrayList<>();
        for (UniqueConstraint u : entity.getAnnotation(Table.class).uniqueConstraints()) {
            out.add(new LinkedHashSet<>(Arrays.asList(u.columnNames())));
        }
        for (Field f : entity.getDeclaredFields()) {
            Column c = f.getAnnotation(Column.class);
            if (c != null && c.unique()) out.add(Set.of(c.name()));
        }
        return out;
    }

    /**
     * Dieselbe Namenssuche wie jede Abfrage der App, deshalb kein Blick in den
     * Katalog. Liest keine Zeile. false nur, wenn die Datenbank sagt, dass es
     * etwas nicht gibt, alles andere fliegt weiter.
     */
    private static boolean liest(Connection c, String tabelle, String spalten) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.setQueryTimeout(HOECHSTENS_SEKUNDEN);
            s.executeQuery("select " + spalten + " from " + tabelle + " where 1 = 0").close();
            return true;
        } catch (SQLException e) {
            if (e.getSQLState() != null && FEHLT.contains(e.getSQLState())) return false;
            throw e;
        }
    }

    /** Die Spalten jedes Unique-Index, egal wie er heisst. Ein Index nur fuer einen Teil der Zeilen zaehlt nicht. */
    private static Collection<Set<String>> eindeutige(Connection c, String tabelle) throws SQLException {
        DatabaseMetaData m = c.getMetaData();
        String name = m.storesUpperCaseIdentifiers() ? tabelle.toUpperCase(Locale.ROOT) : tabelle;
        Map<String, Set<String>> je = new HashMap<>();
        Set<String> teilweise = new HashSet<>();
        try (ResultSet r = m.getIndexInfo(c.getCatalog(), null, name, true, true)) {
            while (r.next()) {
                String spalte = r.getString("COLUMN_NAME");
                if (spalte == null) continue;
                String index = r.getString("TABLE_SCHEM") + "." + r.getString("INDEX_NAME");
                je.computeIfAbsent(index, k -> new HashSet<>()).add(spalte.toLowerCase(Locale.ROOT));
                String filter = r.getString("FILTER_CONDITION");
                if (filter != null && !filter.isBlank()) teilweise.add(index);
            }
        }
        je.keySet().removeAll(teilweise);
        return new HashSet<>(je.values());
    }
}
