package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Konto loeschen, Teil 2: nach 30 Tagen loescht die naechtliche Aufgabe
 * den Laden endgueltig - nicht vorher (die Grenze kommt aus
 * Shop.LOESCH_FRIST_TAGE) und ein kaputter Laden haelt die anderen nicht auf.
 */
class LoeschAufraeumerTest {

    private static final Instant JETZT = Instant.parse("2026-12-31T02:30:00Z");

    private ShopRepository repo;
    private LadenLoeschung loeschung;
    private LoeschAufraeumer dienst;

    @BeforeEach
    void aufbau() {
        repo = mock(ShopRepository.class);
        loeschung = mock(LadenLoeschung.class);
        dienst = new LoeschAufraeumer(repo, loeschung);
    }

    private Shop laden(String id) {
        Shop s = mock(Shop.class);
        when(s.getId()).thenReturn(id);
        return s;
    }

    @Test
    void fragtGenauDreissigTageZurueck() {
        Instant grenze = JETZT.minus(Duration.ofDays(Shop.LOESCH_FRIST_TAGE));
        // Laeden vorher bauen: laden() stubbt selbst, und ein Stub innerhalb
        // von when(...).thenReturn(...) endet in UnfinishedStubbing.
        List<Shop> faellig = List.of(laden("A"));
        when(repo.findByLoeschungBeantragtAmBefore(grenze)).thenReturn(faellig);

        assertThat(dienst.lauf(JETZT)).isEqualTo(1);
        verify(repo).findByLoeschungBeantragtAmBefore(grenze);
        verify(loeschung).loeschen("A");
    }

    @Test
    void nichtsFaellig_nichtsGeloescht() {
        when(repo.findByLoeschungBeantragtAmBefore(JETZT.minus(Duration.ofDays(30)))).thenReturn(List.of());
        assertThat(dienst.lauf(JETZT)).isZero();
    }

    @Test
    void einFehler_haeltDieAnderenNichtAuf() {
        List<Shop> faellig = List.of(laden("KAPUTT"), laden("B"));
        when(repo.findByLoeschungBeantragtAmBefore(JETZT.minus(Duration.ofDays(30))))
                .thenReturn(faellig);
        doThrow(new IllegalStateException("Fremdschluessel")).when(loeschung).loeschen("KAPUTT");

        assertThat(dienst.lauf(JETZT)).isEqualTo(1);
        verify(loeschung).loeschen("B");
    }

    /**
     * Jeder Laden braucht seine eigene Transaktion (die von
     * LadenLoeschung.loeschen). Eine aeussere @Transactional wuerde nach dem
     * ersten Fehler als rollback-only markiert und alle Loeschungen der Nacht
     * zuruecknehmen - auch die erfolgreichen.
     */
    @Test
    void keineAeussereTransaktion() {
        assertThat(LoeschAufraeumer.class.isAnnotationPresent(
                org.springframework.transaction.annotation.Transactional.class)).isFalse();
        for (java.lang.reflect.Method m : LoeschAufraeumer.class.getDeclaredMethods()) {
            assertThat(m.isAnnotationPresent(org.springframework.transaction.annotation.Transactional.class))
                    .as("@Transactional an %s", m.getName()).isFalse();
        }
    }
}
