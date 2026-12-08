package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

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
 * Auffrischen aller iPhones einer Karte nach einer Pass-Aenderung (Wallet-Name):
 * erst updatedAt, dann Push - gedrosselt, im Hintergrund.
 */
class KartenPaesseAuffrischerTest {

    private AppleDeviceRepository devices;
    private CustomerCardRepository karten;
    private ApnsPushService apns;
    private final List<Runnable> wartend = new ArrayList<>();
    private final List<Long> pausen = new ArrayList<>();
    private KartenPaesseAuffrischer dienst;
    private Card card;

    @BeforeEach
    void aufbau() {
        devices = mock(AppleDeviceRepository.class);
        karten = mock(CustomerCardRepository.class);
        apns = mock(ApnsPushService.class);
        when(apns.aktiv()).thenReturn(true);
        when(karten.passStillAuffrischen(anyString(), any(Instant.class))).thenReturn(1);
        when(apns.pushAnGeraete(anyString(), anyBoolean()))
                .thenReturn(new ApnsPushService.PushErgebnis(1, 1, 0, 0));
        Executor manuell = wartend::add;
        dienst = new KartenPaesseAuffrischer(devices, karten, apns, manuell, pausen::add);
        card = mock(Card.class);
        when(card.getId()).thenReturn("CARD-1");
    }

    private void abarbeiten() {
        List<Runnable> jetzt = new ArrayList<>(wartend);
        wartend.clear();
        jetzt.forEach(Runnable::run);
    }

    @Test
    void ohneIphones_nichtsZuTun() {
        when(devices.findSerialsFuerKarte("CARD-1")).thenReturn(List.of());

        assertThat(dienst.auffrischen(card)).isZero();

        assertThat(wartend).isEmpty();
        verify(karten, never()).passStillAuffrischen(anyString(), any());
    }

    @Test
    void jedeKundenkarte_wirdAufgefrischtUndGepusht_gedrosselt() {
        List<String> serials = new ArrayList<>();
        for (int i = 0; i < 25; i++) serials.add("CC-" + i);
        when(devices.findSerialsFuerKarte("CARD-1")).thenReturn(serials);

        assertThat(dienst.auffrischen(card)).isEqualTo(25);
        // Im Hintergrund: der Aufruf kehrt sofort zurueck.
        verify(karten, never()).passStillAuffrischen(anyString(), any());

        abarbeiten();

        verify(karten, times(25)).passStillAuffrischen(anyString(), any(Instant.class));
        verify(apns, times(25)).pushAnGeraete(anyString(), eq(true));
        // 25 Karten in 10er-Batches -> zwei Pausen.
        assertThat(pausen).containsExactly(KartenPaesseAuffrischer.PAUSE_MS, KartenPaesseAuffrischer.PAUSE_MS);
    }

    @Test
    void apnsAus_hebtNurUpdatedAnUndPushtNicht() {
        when(apns.aktiv()).thenReturn(false);
        when(devices.findSerialsFuerKarte("CARD-1")).thenReturn(List.of("CC-1", "CC-2"));

        dienst.auffrischen(card);
        abarbeiten();

        verify(karten, times(2)).passStillAuffrischen(anyString(), any(Instant.class));
        verify(apns, never()).pushAnGeraete(anyString(), anyBoolean());
    }

    @Test
    void kaputteKarte_haeltDieAnderenNichtAuf() {
        when(devices.findSerialsFuerKarte("CARD-1")).thenReturn(List.of("CC-1", "CC-2", "CC-3"));
        when(karten.passStillAuffrischen(eq("CC-2"), any(Instant.class)))
                .thenThrow(new RuntimeException("DB weg"));

        dienst.auffrischen(card);
        abarbeiten();

        verify(apns).pushAnGeraete("CC-1", true);
        verify(apns, never()).pushAnGeraete("CC-2", true);
        verify(apns).pushAnGeraete("CC-3", true);
    }
}
