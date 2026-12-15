package com.example.stemplekarte.config;

import com.example.stemplekarte.model.CardType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Arrays;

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
 */
@Component
public class KartenTypSpalte implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(KartenTypSpalte.class);

    private final JdbcTemplate jdbc;

    public KartenTypSpalte(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public void run(ApplicationArguments args) {
        try {
            pruefe();
        } catch (Exception e) {
            // Der Start haengt nicht daran: alles ausser dem neuen Typ geht weiter.
            log.error("[SCHEMA] Regel an cards.type nicht geprueft, neue Kartentypen gehen vielleicht nicht", e);
        }
    }

    /** information_schema gibt es in Postgres und H2. Zurueck: wie viele Regeln entfernt wurden. */
    int pruefe() {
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
            jdbc.execute("alter table cards drop constraint \"" + name.replace("\"", "\"\"") + "\"");
            log.warn("[SCHEMA] veraltete Regel {} an cards.type entfernt: {}", name, regel);
            weg++;
        }
        return weg;
    }
}
