package com.example.stemplekarte.service;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Aufraeumen der Drossel. Vorher hiess "mehr als 5000 Schluessel"
 * versuche.clear(): wer genug erfundene IPs oder E-Mails schickte, setzte
 * damit auch den Zaehler der Adresse auf null, die er gerade bombardierte.
 * Jetzt fliegen abgelaufene und dann die am laengsten ruhigen Schluessel.
 */
class DrosselTest {

    @Test
    void vieleNeueSchluesselLoeschenDenAktivenZaehlerNicht() {
        // Der Angreifer beschiesst das Opfer weiter und streut nebenher
        // tausende andere Schluessel - der Opfer-Zaehler ist also frisch.
        Drossel d = new Drossel(1, Duration.ofHours(1));
        Instant t = Instant.parse("2026-12-07T10:00:00Z");
        for (int i = 0; i < Drossel.MAX_SCHLUESSEL; i++) d.pruefe("fake-" + i, t);
        d.pruefe("opfer@test.invalid", t.plusSeconds(5));
        d.pruefe("noch-einer", t.plusSeconds(6));
        assertThat(d.schluessel()).isLessThanOrEqualTo(Drossel.MAX_SCHLUESSEL);
        assertThatThrownBy(() -> d.pruefe("opfer@test.invalid", t.plusSeconds(7)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void abgelaufeneSchluesselFliegenZuerst() {
        Drossel d = new Drossel(3, Duration.ofMinutes(10));
        Instant alt = Instant.parse("2026-12-07T10:00:00Z");
        for (int i = 0; i < Drossel.MAX_SCHLUESSEL; i++) d.pruefe("alt-" + i, alt);
        Instant neu = alt.plus(Duration.ofHours(1));
        d.pruefe("aktiv", neu);
        d.pruefe("aktiv", neu);
        // Ueber die Grenze: alle "alt-" liegen ausserhalb des Fensters und fliegen.
        d.pruefe("neu", neu);
        assertThat(d.schluessel()).isEqualTo(2);
        d.pruefe("aktiv", neu);
        assertThatThrownBy(() -> d.pruefe("aktiv", neu)).isInstanceOf(IllegalArgumentException.class);
    }
}
