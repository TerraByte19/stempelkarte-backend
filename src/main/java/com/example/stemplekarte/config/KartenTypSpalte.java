package com.example.stemplekarte.config;

import com.example.stemplekarte.model.CardType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * Entfernt die veraltete Werteliste an cards.type.
 *
 * Hibernate legt zu einer Enum-Spalte eine CHECK-Regel mit den Werten VON
 * DIESEM TAG an. ddl-auto: update erweitert sie nie: kommt spaeter ein
 * Kartentyp dazu, lehnt die Datenbank jede Karte damit ab (500 beim Anlegen).
 * Tests merken davon nichts, sie bauen die Tabelle jedes Mal neu.
 *
 * Nur weg damit, nicht neu anlegen: die Werte prueft schon das Enum, und beim
 * naechsten Typ stuende man wieder hier. Fehlt kein Wert, passiert nichts.
 * Aendert keine Daten.
 *
 * Postgres: "drop constraint" braucht die Tabelle kurz fuer sich allein. Haelt
 * die alte Instanz beim Deploy noch eine lange Transaktion auf cards, wartet
 * es - und hinter ihm jede neue Abfrage auf cards, auch die der alten
 * Instanz. Deshalb nur SPERRE_WARTEN lang, sonst spaeter im Hintergrund noch
 * einmal. Nach den PAUSEN ist Schluss, der naechste Start versucht es wieder.
 */
@Component
public class KartenTypSpalte implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(KartenTypSpalte.class);

    static final Duration SPERRE_WARTEN = Duration.ofSeconds(3);
    private static final String SPERRE_NICHT_BEKOMMEN = "55P03";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final TaskScheduler spaeter;

    private List<Duration> pausen = List.of(Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(2),
            Duration.ofMinutes(5), Duration.ofMinutes(10));

    public KartenTypSpalte(JdbcTemplate jdbc, PlatformTransactionManager manager, TaskScheduler spaeter) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
        this.spaeter = spaeter;
    }

    /** Fuer Tests: kuerzer warten. */
    void pausen(List<Duration> pausen) { this.pausen = pausen; }

    @Override
    public void run(ApplicationArguments args) { versuche(0); }

    /** Wirft nie: der Start haengt nicht daran, alles ausser dem neuen Typ geht weiter. */
    private void versuche(int bisher) {
        try {
            pruefe();
        } catch (Exception e) {
            boolean gesperrt = NestedExceptionUtils.getMostSpecificCause(e) instanceof SQLException s
                    && SPERRE_NICHT_BEKOMMEN.equals(s.getSQLState());
            String grund = gesperrt ? "cards ist gerade gesperrt" : e.toString();
            if (bisher >= pausen.size()) {
                log.error("[SCHEMA] Regel an cards.type nach {} Versuchen nicht geprueft ({}). Neue Kartentypen gehen "
                        + "vielleicht nicht, der naechste Start versucht es wieder.", bisher + 1, grund);
                return;
            }
            Duration pause = pausen.get(bisher);
            log.warn("[SCHEMA] Regel an cards.type nicht geprueft ({}). Neue Kartentypen gehen vielleicht noch nicht, "
                    + "naechster Versuch in {} s.", grund, pause.toSeconds());
            spaeter.schedule(() -> versuche(bisher + 1), Instant.now().plus(pause));
        }
    }

    /** Zurueck: wie viele Regeln entfernt wurden. Alles in einer Transaktion, gewartet wird also nur einmal. */
    int pruefe() {
        Integer weg = tx.execute(status -> {
            if (postgres()) jdbc.execute("set local lock_timeout = '" + SPERRE_WARTEN.toMillis() + "ms'");
            return entferne();
        });
        return weg == null ? 0 : weg;
    }

    private boolean postgres() {
        return Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) c ->
                "PostgreSQL".equals(c.getMetaData().getDatabaseProductName())));
    }

    /** information_schema gibt es in Postgres und H2. */
    private int entferne() {
        int weg = 0;
        for (var r : jdbc.queryForList("select cc.constraint_name as name, cc.check_clause as regel "
                + "from information_schema.check_constraints cc "
                + "join information_schema.constraint_column_usage u "
                + "on u.constraint_schema = cc.constraint_schema and u.constraint_name = cc.constraint_name "
                + "where u.constraint_schema = current_schema "
                + "and lower(u.table_name) = 'cards' and lower(u.column_name) = 'type'")) {
            String regel = String.valueOf(r.get("regel"));
            if (Arrays.stream(CardType.values()).allMatch(t -> regel.contains("'" + t.name() + "'"))) continue;
            String name = String.valueOf(r.get("name"));
            // if exists: eine zweite Instanz kann schneller gewesen sein.
            jdbc.execute("alter table cards drop constraint if exists \"" + name.replace("\"", "\"\"") + "\"");
            log.warn("[SCHEMA] veraltete Regel {} an cards.type entfernt: {}", name, regel);
            weg++;
        }
        return weg;
    }
}
