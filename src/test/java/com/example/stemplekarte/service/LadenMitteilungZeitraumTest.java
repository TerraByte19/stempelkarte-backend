package com.example.stemplekarte.service;

import com.example.stemplekarte.repository.LadenMitteilungRepository;
import com.example.stemplekarte.repository.ShopRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * Zeitraum einer Mitteilung an die Laeden: die Fehlermeldung muss zu dem
 * passen, was der Admin eingegeben hat. Ist "sichtbar von" leer, darf sie
 * nicht von "sichtbar von" reden.
 */
class LadenMitteilungZeitraumTest {

    private final LadenMitteilungService service = new LadenMitteilungService(
            mock(LadenMitteilungRepository.class), mock(ShopRepository.class));

    private static Instant jetztPlus(long stunden) {
        return Instant.now().plus(stunden, ChronoUnit.HOURS);
    }

    @Test
    void vonLeer_bisVorbei_meldetVergangenheit() {
        assertThatThrownBy(() -> service.anlegen("Wartung", "WARTUNG", null, jetztPlus(-2), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("„Sichtbar bis“ liegt schon in der Vergangenheit.");
    }

    @Test
    void vonGesetzt_bisVorVon_meldetReihenfolge() {
        assertThatThrownBy(() -> service.anlegen("Wartung", "WARTUNG", jetztPlus(5), jetztPlus(3), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("„Sichtbar bis“ muss nach „sichtbar von“ liegen.");
    }

    @Test
    void vonGesetzt_bisNachVonAberVorbei_meldetVergangenheit() {
        assertThatThrownBy(() -> service.anlegen("Wartung", "WARTUNG", jetztPlus(-5), jetztPlus(-2), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("„Sichtbar bis“ liegt schon in der Vergangenheit.");
    }
}
