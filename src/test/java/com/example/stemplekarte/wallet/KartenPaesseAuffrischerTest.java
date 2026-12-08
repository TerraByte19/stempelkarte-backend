package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Auffrischen der iPhones nach einem geaenderten Wallet-Namen.
 *
 * Festgenagelt, was im Review auffiel:
 * - updatedAt geht sofort und in EINER Zeile fuer alle Kundenkarten hoch
 *   (ein Neustart vor dem Push verlor sonst die Aenderung).
 * - Der Push wartet 10 Minuten; eine zweite Aenderung derselben Karte
 *   ersetzt den wartenden Lauf statt einen zweiten anzuhaengen (vorher
 *   kostete jedes Speichern einen Push je iPhone).
 * - Kundenkarten mit heute schon 2 Pushes bekommen keinen weiteren.
 * - Gedrosselt in 10er-Batches.
 */
class KartenPaesseAuffrischerTest {

    private record Geplant(Runnable lauf, long ms, CompletableFuture<Void> future) {}

    private AppleDeviceRepository devices;
    private CustomerCardRepository karten;
    private ApnsPushService apns;
    private WalletDiagnose diagnose;
    private final List<Geplant> geplant = new ArrayList<>();
    private final List<Long> pausen = new ArrayList<>();
    private KartenPaesseAuffrischer dienst;
    private Card card;

    @BeforeEach
    void aufbau() {
        devices = mock(AppleDeviceRepository.class);
        karten = mock(CustomerCardRepository.class);
        apns = mock(ApnsPushService.class);
        diagnose = mock(WalletDiagnose.class);
        when(apns.aktiv()).thenReturn(true);
        when(karten.passStillAuffrischenFuerKarte(anyString(), any(Instant.class))).thenReturn(7);
        when(apns.pushAnGeraete(anyString(), anyBoolean()))
                .thenReturn(new ApnsPushService.PushErgebnis(1, 1, 0, 0));
        KartenPaesseAuffrischer.Planer planer = (lauf, ms) -> {
            CompletableFuture<Void> f = new CompletableFuture<>();
            geplant.add(new Geplant(lauf, ms, f));
            return f;
        };
        dienst = new KartenPaesseAuffrischer(devices, karten, apns, diagnose, planer, pausen::add, null);
        card = mock(Card.class);
        when(card.getId()).thenReturn("CARD-1");
    }

    /** Laesst alle nicht abgebrochenen Laeufe laufen, wie der Zeitplaner nach 10 Minuten. */
    private void zeitVergeht() {
        List<Geplant> jetzt = new ArrayList<>(geplant);
        geplant.clear();
        for (Geplant g : jetzt) if (!g.future().isCancelled()) g.lauf().run();
    }

    @Test
    void updatedAtSofortInEinerZeile_pushErstNachZehnMinuten() {
        when(devices.findSerialsFuerKarte("CARD-1")).thenReturn(List.of("CC-1", "CC-2"));

        assertThat(dienst.auffrischen(card)).isEqualTo(7);

        verify(karten).passStillAuffrischenFuerKarte(eq("CARD-1"), any(Instant.class));
        verify(karten, never()).passStillAuffrischen(anyString(), any());
        assertThat(geplant).hasSize(1);
        assertThat(geplant.get(0).ms()).isEqualTo(10 * 60_000L);
        verify(apns, never()).pushAnGeraete(anyString(), anyBoolean());

        zeitVergeht();

        verify(apns).pushAnGeraete("CC-1", true);
        verify(apns).pushAnGeraete("CC-2", true);
        assertThat(dienst.wartendeLaeufe()).isZero();
    }

    @Test
    void weitereAenderung_ersetztDenWartendenLauf() {
        when(devices.findSerialsFuerKarte("CARD-1")).thenReturn(List.of("CC-1"));

        dienst.auffrischen(card);
        dienst.auffrischen(card);
        dienst.auffrischen(card);

        assertThat(geplant).extracting(g -> g.future().isCancelled()).containsExactly(true, true, false);
        assertThat(dienst.wartendeLaeufe()).isEqualTo(1);

        zeitVergeht();

        // Ein Push, nicht drei.
        verify(apns, times(1)).pushAnGeraete("CC-1", true);
        // updatedAt geht bei jeder Aenderung hoch - das kostet keinen Push.
        verify(karten, times(3)).passStillAuffrischenFuerKarte(eq("CARD-1"), any(Instant.class));
    }

    @Test
    void andereKarte_ersetztNichts() {
        Card andere = mock(Card.class);
        when(andere.getId()).thenReturn("CARD-2");

        dienst.auffrischen(card);
        dienst.auffrischen(andere);

        assertThat(geplant).extracting(g -> g.future().isCancelled()).containsExactly(false, false);
        assertThat(dienst.wartendeLaeufe()).isEqualTo(2);
    }

    @Test
    void abZweiPushesHeute_keinWeitererPush() {
        when(devices.findSerialsFuerKarte("CARD-1")).thenReturn(List.of("CC-0", "CC-1", "CC-2"));
        when(diagnose.pushesHeute("CC-0")).thenReturn(0);
        when(diagnose.pushesHeute("CC-1")).thenReturn(1);
        when(diagnose.pushesHeute("CC-2")).thenReturn(2);

        dienst.auffrischen(card);
        zeitVergeht();

        verify(apns).pushAnGeraete("CC-0", true);
        verify(apns).pushAnGeraete("CC-1", true);
        verify(apns, never()).pushAnGeraete("CC-2", true);
    }

    @Test
    void gedrosseltInZehnerBatches() {
        List<String> serials = new ArrayList<>();
        for (int i = 0; i < 25; i++) serials.add("CC-" + i);
        when(devices.findSerialsFuerKarte("CARD-1")).thenReturn(serials);

        dienst.auffrischen(card);
        zeitVergeht();

        verify(apns, times(25)).pushAnGeraete(anyString(), eq(true));
        assertThat(pausen).containsExactly(KartenPaesseAuffrischer.PAUSE_MS, KartenPaesseAuffrischer.PAUSE_MS);
    }

    @Test
    void apnsAus_keinPush_updatedAtTrotzdemOben() {
        when(apns.aktiv()).thenReturn(false);
        when(devices.findSerialsFuerKarte("CARD-1")).thenReturn(List.of("CC-1"));

        dienst.auffrischen(card);
        zeitVergeht();

        verify(karten).passStillAuffrischenFuerKarte(eq("CARD-1"), any(Instant.class));
        verify(apns, never()).pushAnGeraete(anyString(), anyBoolean());
    }

    @Test
    void kaputteKarte_haeltDieAnderenNichtAuf() {
        when(devices.findSerialsFuerKarte("CARD-1")).thenReturn(List.of("CC-1", "CC-2", "CC-3"));
        when(apns.pushAnGeraete("CC-2", true)).thenThrow(new RuntimeException("APNs weg"));

        dienst.auffrischen(card);
        zeitVergeht();

        verify(apns).pushAnGeraete("CC-1", true);
        verify(apns).pushAnGeraete("CC-3", true);
    }

    @Test
    void ersetzterLauf_derTrotzdemStartet_pushtNicht() {
        // cancel(false) kommt zu spaet, wenn der Lauf gerade anlaeuft. Dann
        // darf er nicht pushen - der neuere Lauf uebernimmt.
        when(devices.findSerialsFuerKarte("CARD-1")).thenReturn(List.of("CC-1"));

        dienst.auffrischen(card);
        dienst.auffrischen(card);
        Geplant alt = geplant.get(0);
        Geplant neu = geplant.get(1);

        alt.lauf().run();
        verify(apns, never()).pushAnGeraete(anyString(), anyBoolean());
        assertThat(dienst.wartendeLaeufe()).isEqualTo(1);

        neu.lauf().run();
        verify(apns, times(1)).pushAnGeraete("CC-1", true);
        assertThat(dienst.wartendeLaeufe()).isZero();
    }

    @Test
    void fehlerImLauf_wirdGefangenUndGeloggt() {
        when(devices.findSerialsFuerKarte("CARD-1")).thenThrow(new RuntimeException("DB weg"));

        dienst.auffrischen(card);
        // Ohne den Fang verschwaende die Ausnahme still im Future.
        org.assertj.core.api.Assertions.assertThatCode(this::zeitVergeht).doesNotThrowAnyException();
        verify(apns, never()).pushAnGeraete(anyString(), anyBoolean());
    }
}
