package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Konto loeschen, Teil 2: nach 30 Tagen loescht die naechtliche Aufgabe
 * den Laden endgueltig - nicht vorher (die Grenze kommt aus
 * Shop.LOESCH_FRIST_TAGE) und ein kaputter Laden haelt die anderen nicht auf.
 *
 * Laeuft das Stripe-Abo noch, weil die Kuendigung beim Antrag scheiterte,
 * wird vorher noch einmal gekuendigt. Frueher wurde der Laden trotzdem
 * geloescht und Stripe buchte bei einem Kunden ohne Laden weiter ab.
 *
 * Stripe ist eine Attrappe (StripeApi gemockt), ZahlungService echt: so
 * laeuft genau der Aufruf, den auch KontoLoeschung nutzt.
 */
class LoeschAufraeumerTest {

    private static final Instant JETZT = Instant.parse("2026-12-31T02:30:00Z");
    private static final Instant GRENZE = JETZT.minus(Duration.ofDays(Shop.LOESCH_FRIST_TAGE));
    private static final LadenLoeschung.Ergebnis ERGEBNIS =
            new LadenLoeschung.Ergebnis("A", "Laden", 0, 0, 0, 0, List.of());

    private ShopRepository repo;
    private LadenLoeschung loeschung;
    private StripeApi stripe;
    private EmailService mail;
    private LoeschAufraeumer dienst;

    @BeforeEach
    void aufbau() {
        repo = mock(ShopRepository.class);
        loeschung = mock(LadenLoeschung.class);
        when(loeschung.loeschenWennFaellig(anyString(), any())).thenReturn(ERGEBNIS);
        stripe = mock(StripeApi.class);
        when(stripe.bereit()).thenReturn(true);
        mail = mock(EmailService.class);
        ZahlungService zahlung = new ZahlungService(stripe, mock(ZahlungBuchung.class), repo, mail, mock(BetreiberHinweisService.class),
                mock(ZahlungsmittelAbgleich.class), new ObjectMapper(), "", "", "", "https://app.test");
        dienst = new LoeschAufraeumer(repo, loeschung, zahlung, mail, "betreiber@test.invalid");
    }

    private Shop laden(String id) {
        Shop s = mock(Shop.class);
        when(s.getId()).thenReturn(id);
        return s;
    }

    private Shop mitAbo() {
        Shop s = Shop.create("abo@test.invalid", "hash", "Café Abo", 3);
        s.setStripeAbo("sub_rest", "active", "MONAT", JETZT.plus(Duration.ofDays(10)), false);
        return s;
    }

    @Test
    void fragtGenauDreissigTageZurueck() {
        // Laeden vorher bauen: laden() stubbt selbst, und ein Stub innerhalb
        // von when(...).thenReturn(...) endet in UnfinishedStubbing.
        List<Shop> faellig = List.of(laden("A"));
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(faellig);

        assertThat(dienst.lauf(JETZT)).isEqualTo(1);
        verify(repo).findByLoeschungBeantragtAmBefore(GRENZE);
        verify(loeschung).loeschenWennFaellig("A", GRENZE);
        // Bilder bei Cloudinary erst nach der Loesch-Transaktion.
        verify(loeschung).bilderLoeschen(ERGEBNIS);
        verify(stripe, never()).delete(anyString());
    }

    @Test
    void nichtsFaellig_nichtsGeloescht() {
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(List.of());
        assertThat(dienst.lauf(JETZT)).isZero();
    }

    @Test
    void einFehler_haeltDieAnderenNichtAuf() {
        List<Shop> faellig = List.of(laden("KAPUTT"), laden("B"));
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(faellig);
        doThrow(new IllegalStateException("Fremdschluessel")).when(loeschung).loeschenWennFaellig("KAPUTT", GRENZE);

        assertThat(dienst.lauf(JETZT)).isEqualTo(1);
        verify(loeschung).loeschenWennFaellig("B", GRENZE);
    }

    /** Waehrend des Laufs zurueckgenommen: LadenLoeschung sagt nein, nichts gezaehlt. */
    @Test
    void inzwischenZurueckgenommen_zaehltNicht() {
        List<Shop> faellig = List.of(laden("ZURUECK"));
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(faellig);
        when(loeschung.loeschenWennFaellig("ZURUECK", GRENZE)).thenReturn(null);

        assertThat(dienst.lauf(JETZT)).isZero();
    }

    @Test
    void aboLaeuftNoch_kuendigungKlapptJetzt_wirdGeloescht() {
        Shop s = mitAbo();
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(List.of(s));

        assertThat(dienst.lauf(JETZT)).isEqualTo(1);
        verify(stripe).delete("/v1/subscriptions/sub_rest");
        verify(loeschung).loeschenWennFaellig(s.getId(), GRENZE);
        verify(mail, never()).sendBetreiberHinweis(anyString(), anyString(), anyString());
    }

    @Test
    void aboLaeuftNoch_kuendigungScheitertWieder_bleibtUndBetreiberWirdGewarnt() {
        Shop s = mitAbo();
        Shop andere = laden("ANDERE");
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(List.of(s, andere));
        when(stripe.delete(anyString())).thenThrow(new StripeFehler(500, "api_error", "kaputt"));

        assertThat(dienst.lauf(JETZT)).isEqualTo(1);
        verify(loeschung, never()).loeschenWennFaellig(eq(s.getId()), any());
        verify(loeschung, never()).loesche(anyString());
        verify(mail).sendBetreiberHinweis(eq("betreiber@test.invalid"), contains("Café Abo"), contains("sub_rest"));
        // Der naechste Laden kommt trotzdem dran.
        verify(loeschung).loeschenWennFaellig("ANDERE", GRENZE);
    }

    @Test
    void stripeAus_bleibtUndBetreiberWirdGewarnt() {
        Shop s = mitAbo();
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(List.of(s));
        when(stripe.bereit()).thenReturn(false);

        assertThat(dienst.lauf(JETZT)).isZero();
        verify(loeschung, never()).loeschenWennFaellig(anyString(), any());
        verify(mail).sendBetreiberHinweis(eq("betreiber@test.invalid"), anyString(), anyString());
    }

    /** Unerwarteter Fehler beim Kuendigen: auch dann nicht loeschen, sondern warnen. */
    @Test
    void ausnahmeBeimKuendigen_bleibtUndBetreiberWirdGewarnt() {
        Shop s = mitAbo();
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(List.of(s));
        when(stripe.delete(anyString())).thenThrow(new IllegalStateException("Netz weg"));

        assertThat(dienst.lauf(JETZT)).isZero();
        verify(loeschung, never()).loeschenWennFaellig(anyString(), any());
        verify(mail).sendBetreiberHinweis(eq("betreiber@test.invalid"), anyString(), anyString());
    }

    /**
     * Jeder Laden braucht seine eigene Transaktion (die von
     * LadenLoeschung.loeschenWennFaellig). Eine aeussere @Transactional wuerde
     * nach dem ersten Fehler als rollback-only markiert und alle Loeschungen
     * der Nacht zuruecknehmen - auch die erfolgreichen. Ausserdem hielte sie
     * die Datenbank waehrend des Stripe-Aufrufs offen.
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
