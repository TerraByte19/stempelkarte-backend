package com.example.stemplekarte.wallet;

import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
 * Stilles Wallet-Update ohne Datenbank und ohne Apple: Drosselung,
 * Doppelstart, Trockenlauf, 410-Zaehlung. Der Lauf-Thread wird durch einen
 * Executor ersetzt, den der Test selbst ausfuehrt, die Pause durch eine Liste.
 */
class StillesUpdateServiceTest {

    private AppleDeviceRepository devices;
    private CustomerCardRepository karten;
    private ApnsPushService apns;
    private final List<Runnable> wartend = new ArrayList<>();
    private final List<Long> pausen = new ArrayList<>();
    private StillesUpdateService dienst;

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
        dienst = new StillesUpdateService(devices, karten, apns, manuell, pausen::add);
    }

    private void serials(int n) {
        List<String> s = new ArrayList<>();
        for (int i = 0; i < n; i++) s.add("CC-" + i);
        when(devices.findAlleSerials()).thenReturn(s);
        when(devices.count()).thenReturn((long) n);
    }

    private void laufAbarbeiten() {
        List<Runnable> jetzt = new ArrayList<>(wartend);
        wartend.clear();
        jetzt.forEach(Runnable::run);
    }

    @Test
    void trockenlauf_liefertNurAnzahl_aendertNichts() {
        when(devices.findAlleSerials()).thenReturn(List.of("CC-1", "CC-2", "CC-3"));
        when(devices.count()).thenReturn(5L);

        Map<String, Object> r = dienst.trockenlauf(2, 6000);

        assertThat(r).containsEntry("trockenlauf", true)
                .containsEntry("karten", 3)
                .containsEntry("registrierungen", 5L)
                .containsEntry("geschaetzteDauerSek", 6L); // 2 Batches -> 1 Pause
        verify(karten, never()).passStillAuffrischen(anyString(), any());
        verify(apns, never()).pushAnGeraete(anyString(), anyBoolean());
        assertThat(wartend).isEmpty();
        assertThat(dienst.status()).containsEntry("zustand", "KEIN_LAUF");
    }

    @Test
    void drosselung_pauseNurZwischenDenBatches() {
        serials(7);

        dienst.starte(3, 6000);
        assertThat(wartend).hasSize(1);          // laeuft im Hintergrund, nicht im Aufrufer
        verify(apns, never()).pushAnGeraete(anyString(), anyBoolean());
        laufAbarbeiten();

        // 7 Karten in Batches zu 3: 3 | 3 | 1 -> genau zwei Pausen, keine am Ende,
        // jede in Stuecken zu 250 ms geschlafen
        assertThat(pausen).hasSize(2 * 6000 / 250).allMatch(ms -> ms == 250L);
        assertThat(pausen.stream().mapToLong(Long::longValue).sum()).isEqualTo(12_000L);
        verify(apns, times(7)).pushAnGeraete(anyString(), eq(true)); // leise: kein Log-Spam
        Map<String, Object> s = dienst.status();
        assertThat(s).containsEntry("zustand", "FERTIG")
                .containsEntry("kartenFertig", 7)
                .containsEntry("aufgefrischt", 7)
                .containsEntry("gesendet", 7);
    }

    @Test
    void erstAuffrischenDannPush() {
        serials(1);
        org.mockito.InOrder reihenfolge = org.mockito.Mockito.inOrder(karten, apns);
        dienst.starte(10, 0);
        laufAbarbeiten();
        reihenfolge.verify(karten).passStillAuffrischen(eq("CC-0"), any());
        reihenfolge.verify(apns).pushAnGeraete("CC-0", true);
    }

    @Test
    void grenzen_batchUndPause() {
        assertThat(StillesUpdateService.batch(0)).isEqualTo(StillesUpdateService.BATCH_STANDARD);
        assertThat(StillesUpdateService.batch(100_000)).isEqualTo(StillesUpdateService.BATCH_MAX);
        assertThat(StillesUpdateService.pause(-1)).isEqualTo(5_000L);
        assertThat(StillesUpdateService.pause(0)).isEqualTo(5_000L);   // mindestens 5 s
        assertThat(StillesUpdateService.pause(Long.MAX_VALUE)).isEqualTo(StillesUpdateService.PAUSE_MAX_MS);
        // Standard: 10 Karten je 30 s
        assertThat(StillesUpdateService.BATCH_STANDARD).isEqualTo(10);
        assertThat(StillesUpdateService.PAUSE_STANDARD_MS).isEqualTo(30_000L);
    }

    @Test
    void doppelstart_wirdAbgewiesen_nachDemEndeWiederFrei() {
        serials(2);
        StillesUpdateService.Lauf erster = dienst.starte(10, 0);

        assertThatThrownBy(() -> dienst.starte(10, 0))
                .isInstanceOf(StillesUpdateService.LaeuftSchon.class)
                .hasMessageContaining(erster.id());
        assertThat(wartend).hasSize(1); // kein zweiter Lauf eingeplant

        laufAbarbeiten();
        StillesUpdateService.Lauf zweiter = dienst.starte(10, 0);
        assertThat(zweiter.id()).isNotEqualTo(erster.id());
    }

    @Test
    void unregistered_wirdGezaehlt() {
        serials(3);
        when(apns.pushAnGeraete("CC-1", true)).thenReturn(new ApnsPushService.PushErgebnis(2, 1, 0, 1));
        when(apns.pushAnGeraete("CC-2", true)).thenReturn(new ApnsPushService.PushErgebnis(1, 0, 1, 0));

        dienst.starte(10, 0);
        laufAbarbeiten();

        assertThat(dienst.status()).containsEntry("gesendet", 2)
                .containsEntry("unregistered", 1)
                .containsEntry("fehler", 1);
    }

    @Test
    void geloeschteKarte_keinPush() {
        serials(2);
        when(karten.passStillAuffrischen(eq("CC-0"), any())).thenReturn(0);
        when(karten.existsById("CC-0")).thenReturn(false);

        dienst.starte(10, 0);
        laufAbarbeiten();

        verify(apns, never()).pushAnGeraete(eq("CC-0"), anyBoolean());
        assertThat(dienst.status()).containsEntry("ohneKarte", 1).containsEntry("gesendet", 1);
    }

    /**
     * Geloeschte Karte MIT Grabstein (WalletEntwertung): wird gepusht, damit
     * das iPhone den ungueltigen Pass holt. Vorher zaehlte sie als ohneKarte
     * und wurde uebersprungen - starb der Server mitten in der gedrosselten
     * Push-Schlange nach einer Loeschung, holte kein stiller Lauf das nach.
     * Der Trockenlauf zaehlt sie wie bisher mit (eine Registrierung = eine Karte).
     */
    @Test
    void geloeschteKarteMitGrabstein_wirdGepusht() {
        com.example.stemplekarte.repository.WalletGrabsteinRepository grabsteine =
                mock(com.example.stemplekarte.repository.WalletGrabsteinRepository.class);
        dienst.grabsteine(grabsteine);
        serials(3);
        when(karten.passStillAuffrischen(eq("CC-0"), any())).thenReturn(0);
        when(karten.existsById("CC-0")).thenReturn(false);
        when(grabsteine.existsById("CC-0")).thenReturn(true);
        when(karten.passStillAuffrischen(eq("CC-1"), any())).thenReturn(0);
        when(karten.existsById("CC-1")).thenReturn(false);
        when(grabsteine.existsById("CC-1")).thenReturn(false);

        assertThat(dienst.trockenlauf(10, 5000)).containsEntry("karten", 3);
        dienst.starte(10, 0);
        laufAbarbeiten();

        verify(apns).pushAnGeraete("CC-0", true);
        verify(apns, never()).pushAnGeraete(eq("CC-1"), anyBoolean());
        assertThat(dienst.status()).containsEntry("entwertet", 1).containsEntry("ohneKarte", 1)
                .containsEntry("aufgefrischt", 1).containsEntry("gesendet", 2)
                .containsEntry("kartenFertig", 3);
    }

    @Test
    void ausnahmeBeiEinerKarte_laufGehtWeiter() {
        serials(3);
        when(apns.pushAnGeraete("CC-1", true)).thenThrow(new RuntimeException("kaputt"));

        dienst.starte(10, 0);
        laufAbarbeiten();

        assertThat(dienst.status()).containsEntry("zustand", "FERTIG")
                .containsEntry("kartenFertig", 3)
                .containsEntry("fehler", 1)
                .containsEntry("gesendet", 2);
    }

    @Test
    void abbrechen_stopptVorDerNaechstenKarte() {
        serials(5);
        StillesUpdateService.Lauf lauf = dienst.starte(2, 0);
        assertThat(dienst.abbrechen()).isTrue();
        laufAbarbeiten();
        assertThat(lauf.zustand()).isEqualTo(StillesUpdateService.Zustand.ABGEBROCHEN);
        verify(apns, never()).pushAnGeraete(anyString(), anyBoolean());
        assertThat(dienst.abbrechen()).isFalse(); // nichts laeuft mehr
    }

    @Test
    void abbrechen_inDerPause_wirktSofort() {
        serials(4);
        StillesUpdateService[] ref = new StillesUpdateService[1];
        List<Long> stuecke = new ArrayList<>();
        ref[0] = new StillesUpdateService(devices, karten, apns, wartend::add, ms -> {
            stuecke.add(ms);
            ref[0].abbrechen();             // Abbruch waehrend der ersten Pause
        });
        StillesUpdateService.Lauf lauf = ref[0].starte(2, 30_000);
        laufAbarbeiten();

        assertThat(stuecke).hasSize(1);    // nicht 120 Stuecke abgesessen
        assertThat(lauf.zustand()).isEqualTo(StillesUpdateService.Zustand.ABGEBROCHEN);
        verify(apns, times(2)).pushAnGeraete(anyString(), anyBoolean());
    }

    @Test
    void abbrechen_waehrendDesStarts_gehtNichtVerloren() {
        serials(3);
        // Abbruch genau in der Phase, in der die Liste noch geladen wird
        org.mockito.Mockito.doAnswer(inv -> { dienst.abbrechen(); return null; })
                .when(apns).pruefeSchluessel();
        StillesUpdateService.Lauf lauf = dienst.starte(10, 0);
        laufAbarbeiten();
        assertThat(lauf.zustand()).isEqualTo(StillesUpdateService.Zustand.ABGEBROCHEN);
        verify(apns, never()).pushAnGeraete(anyString(), anyBoolean());
    }

    @Test
    void schluesselFehlerBeimStart_keinLauf() {
        serials(3);
        org.mockito.Mockito.doThrow(new ApnsPushService.SchluesselFehler(new java.io.IOException("AuthKey.p8 fehlt")))
                .when(apns).pruefeSchluessel();
        assertThatThrownBy(() -> dienst.starte(10, 0))
                .isInstanceOf(StillesUpdateService.ApnsAus.class)
                .hasMessageContaining("AuthKey.p8 fehlt");
        assertThat(wartend).isEmpty();
        org.mockito.Mockito.doNothing().when(apns).pruefeSchluessel();
        dienst.starte(10, 0);              // nicht blockiert
    }

    @Test
    void schluesselFehlerImLauf_brichtBeimErstenMalAb() {
        serials(5);
        when(apns.pushAnGeraete("CC-1", true))
                .thenThrow(new ApnsPushService.SchluesselFehler(new IllegalStateException("kaputt")));

        dienst.starte(10, 0);
        laufAbarbeiten();

        verify(apns, times(2)).pushAnGeraete(anyString(), anyBoolean()); // CC-0 und CC-1, dann Schluss
        assertThat(dienst.status()).containsEntry("zustand", "FEHLER").containsEntry("kartenFertig", 1);
        dienst.starte(10, 0);              // danach wieder startbar
    }

    @Test
    void herunterfahren_stopptLaufendenThread() throws Exception {
        serials(3);
        java.util.concurrent.ExecutorService echt = java.util.concurrent.Executors.newSingleThreadExecutor();
        StillesUpdateService mitThread = new StillesUpdateService(devices, karten, apns, echt, Thread::sleep);
        StillesUpdateService.Lauf lauf = mitThread.starte(1, 60_000); // nach jeder Karte 60 s Pause
        long t0 = System.nanoTime();
        while (lauf.kartenFertig.get() < 1 && System.nanoTime() - t0 < 5_000_000_000L) Thread.sleep(10);

        mitThread.herunterfahren();

        assertThat(echt.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(lauf.zustand()).isEqualTo(StillesUpdateService.Zustand.ABGEBROCHEN);
        verify(apns, times(1)).pushAnGeraete(anyString(), anyBoolean());
        assertThatThrownBy(() -> mitThread.starte(1, 0)).isInstanceOf(StillesUpdateService.ApnsAus.class);
    }

    @Test
    void apnsAus_keinStart() {
        when(apns.aktiv()).thenReturn(false);
        serials(2);
        assertThatThrownBy(() -> dienst.starte(10, 0)).isInstanceOf(StillesUpdateService.ApnsAus.class);
        assertThatThrownBy(() -> dienst.einzel("CC-0")).isInstanceOf(StillesUpdateService.ApnsAus.class);
        assertThat(wartend).isEmpty();
        verify(karten, never()).passStillAuffrischen(anyString(), any());
        // Und ein neuer Start ist danach nicht blockiert
        when(apns.aktiv()).thenReturn(true);
        dienst.starte(10, 0);
    }

    @Test
    void einzel_frischtAufUndPushtNichtLeise() {
        when(karten.existsById("CC-ADHAM")).thenReturn(true);
        when(apns.pushAnGeraete("CC-ADHAM", false)).thenReturn(new ApnsPushService.PushErgebnis(1, 1, 0, 0));

        StillesUpdateService.Einzel e = dienst.einzel("CC-ADHAM");

        assertThat(e.karteGefunden()).isTrue();
        assertThat(e.aufgefrischt()).isTrue();
        assertThat(e.gesendet()).isEqualTo(1);
        verify(karten).passStillAuffrischen(eq("CC-ADHAM"), any());
    }

    @Test
    void einzel_unbekannteKarte_nichtsGesendet() {
        when(karten.existsById("CC-X")).thenReturn(false);
        assertThat(dienst.einzel("CC-X").karteGefunden()).isFalse();
        verify(apns, never()).pushAnGeraete(anyString(), anyBoolean());
        verify(karten, never()).passStillAuffrischen(anyString(), any());
    }
}
