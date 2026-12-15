package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopPaymentRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalMatchers.and;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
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
    private BetreiberHinweisService hinweise;
    private ZahlungService zahlung;
    private LoeschAufraeumer dienst;

    @BeforeEach
    void aufbau() {
        repo = mock(ShopRepository.class);
        loeschung = mock(LadenLoeschung.class);
        when(loeschung.loeschenWennFaellig(anyString(), any(), any())).thenReturn(ERGEBNIS);
        stripe = mock(StripeApi.class);
        when(stripe.bereit()).thenReturn(true);
        mail = mock(EmailService.class);
        hinweise = mock(BetreiberHinweisService.class);
        zahlung = new ZahlungService(stripe, mock(ZahlungBuchung.class), repo, mail, mock(BetreiberHinweisService.class),
                mock(ZahlungsmittelAbgleich.class), new ObjectMapper(), "", "", "", "https://app.test");
        dienst = aufraeumer(true, 3, "");
    }

    /** Sicherungen wie auf main: LOESCHUNG_AKTIV, LOESCHUNG_MAX_PRO_LAUF, LOESCHUNG_GESCHUETZT. */
    private LoeschAufraeumer aufraeumer(boolean aktiv, int max, String geschuetzt) {
        LadenLoeschService sicherung = new LadenLoeschService(repo, mock(ShopPaymentRepository.class), loeschung,
                mail, mock(BetreiberHinweisService.class), aktiv, 30, max, geschuetzt, false, "https://app.test");
        return new LoeschAufraeumer(repo, loeschung, zahlung, mail, sicherung, hinweise, "betreiber@test.invalid");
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
        verify(loeschung).loeschenWennFaellig(eq("A"), eq(GRENZE), any());
        // Normaler Lauf ohne geschuetzte Laeden: kein Betreiber-Hinweis.
        verify(hinweise, never()).melden(anyString(), any(), any(), anyString(), anyString());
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
        doThrow(new IllegalStateException("Fremdschluessel")).when(loeschung).loeschenWennFaellig(eq("KAPUTT"), eq(GRENZE), any());

        assertThat(dienst.lauf(JETZT)).isEqualTo(1);
        verify(loeschung).loeschenWennFaellig(eq("B"), eq(GRENZE), any());
    }

    /** Waehrend des Laufs zurueckgenommen: LadenLoeschung sagt nein, nichts gezaehlt. */
    @Test
    void inzwischenZurueckgenommen_zaehltNicht() {
        List<Shop> faellig = List.of(laden("ZURUECK"));
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(faellig);
        when(loeschung.loeschenWennFaellig(eq("ZURUECK"), eq(GRENZE), any())).thenReturn(null);

        assertThat(dienst.lauf(JETZT)).isZero();
    }

    @Test
    void aboLaeuftNoch_kuendigungKlapptJetzt_wirdGeloescht() {
        Shop s = mitAbo();
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(List.of(s));

        assertThat(dienst.lauf(JETZT)).isEqualTo(1);
        verify(stripe).delete("/v1/subscriptions/sub_rest");
        verify(loeschung).loeschenWennFaellig(eq(s.getId()), eq(GRENZE), any());
        verify(mail, never()).sendBetreiberHinweis(anyString(), anyString(), anyString());
    }

    @Test
    void aboLaeuftNoch_kuendigungScheitertWieder_bleibtUndBetreiberWirdGewarnt() {
        Shop s = mitAbo();
        Shop andere = laden("ANDERE");
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(List.of(s, andere));
        when(stripe.delete(anyString())).thenThrow(new StripeFehler(500, "api_error", "kaputt"));

        assertThat(dienst.lauf(JETZT)).isEqualTo(1);
        verify(loeschung, never()).loeschenWennFaellig(eq(s.getId()), any(), any());
        verify(loeschung, never()).loesche(anyString());
        verify(mail).sendBetreiberHinweis(eq("betreiber@test.invalid"), contains("Café Abo"), contains("sub_rest"));
        // Der naechste Laden kommt trotzdem dran.
        verify(loeschung).loeschenWennFaellig(eq("ANDERE"), eq(GRENZE), any());
    }

    @Test
    void stripeAus_bleibtUndBetreiberWirdGewarnt() {
        Shop s = mitAbo();
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(List.of(s));
        when(stripe.bereit()).thenReturn(false);

        assertThat(dienst.lauf(JETZT)).isZero();
        verify(loeschung, never()).loeschenWennFaellig(anyString(), any(), any());
        verify(mail).sendBetreiberHinweis(eq("betreiber@test.invalid"), anyString(), anyString());
    }

    /** Unerwarteter Fehler beim Kuendigen: auch dann nicht loeschen, sondern warnen. */
    @Test
    void ausnahmeBeimKuendigen_bleibtUndBetreiberWirdGewarnt() {
        Shop s = mitAbo();
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(List.of(s));
        when(stripe.delete(anyString())).thenThrow(new IllegalStateException("Netz weg"));

        assertThat(dienst.lauf(JETZT)).isZero();
        verify(loeschung, never()).loeschenWennFaellig(anyString(), any(), any());
        verify(mail).sendBetreiberHinweis(eq("betreiber@test.invalid"), anyString(), anyString());
    }

    // ── Sicherungen wie beim Loeschen nach Vertragsende (LadenLoeschService) ──

    /**
     * LOESCHUNG_AKTIV aus: nur loggen. Kein Loeschen, kein Stripe-Aufruf,
     * keine Mail - auch nicht, wenn das Abo noch laeuft.
     */
    @Test
    void trockenlauf_loeschtNichts_keinStripe_keineMail() {
        dienst = aufraeumer(false, 3, "");
        Shop demo = Shop.create("demo@test.invalid", "hash", "Demo", 3);
        demo.setDemo(true);
        List<Shop> faellig = List.of(mitAbo(), laden("A"), demo);
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(faellig);

        assertThat(dienst.lauf(JETZT)).isZero();
        // Ein Sammel-Hinweis je Lauf (Admin-Panel), mit Anzahl und dem geschuetzten Laden.
        verify(hinweise, org.mockito.Mockito.times(1)).melden(eq("LOESCHUNG"), isNull(), isNull(),
                contains("Trockenlauf"), and(contains("2 Konto-Löschung"),
                        and(contains("LOESCHUNG_AKTIV ist aus"), contains(demo.getId() + " (Demo-Laden)"))));
        verify(loeschung, never()).loeschenWennFaellig(anyString(), any(), any());
        verify(loeschung, never()).loesche(any(Shop.class));
        verify(loeschung, never()).bilderLoeschen(any());
        verify(stripe, never()).delete(anyString());
        verify(mail, never()).sendBetreiberHinweis(anyString(), anyString(), anyString());
    }

    /** Konto geloescht, aber Kunden haben dort noch Guthaben: der Laden bleibt, der Betreiber erfaehrt es. */
    @Test
    void offenesGuthaben_nie() {
        Shop offen = Shop.create("offen@test.invalid", "hash", "Offen", 3);
        Shop leer = Shop.create("leer@test.invalid", "hash", "Leer", 3);
        GuthabenService guthaben = mock(GuthabenService.class);
        when(guthaben.offenCents(offen.getId())).thenReturn(500L);
        LadenLoeschService sicherung = new LadenLoeschService(repo, mock(ShopPaymentRepository.class), loeschung,
                mail, mock(BetreiberHinweisService.class), true, 30, 3, "", false, "https://app.test");
        sicherung.guthaben(guthaben);
        dienst = new LoeschAufraeumer(repo, loeschung, zahlung, mail, sicherung, hinweise, "betreiber@test.invalid");
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(List.of(offen, leer));

        assertThat(dienst.lauf(JETZT)).isEqualTo(1);
        verify(loeschung, never()).loeschenWennFaellig(eq(offen.getId()), any(), any());
        verify(loeschung).loeschenWennFaellig(eq(leer.getId()), any(), any());
        verify(hinweise).melden(eq("LOESCHUNG"), any(), any(), anyString(), contains(offen.getId()));
    }

    /** Demo-Laden, LOESCHUNG_GESCHUETZT und Ordner "Intern": nie geloescht, Stripe nie angefasst. */
    @Test
    void demo_geschuetzt_intern_nie() {
        Shop demo = mitAbo();
        demo.setDemo(true);
        Shop intern = Shop.create("intern@test.invalid", "hash", "Intern", 3);
        intern.setAdminOrdner(" INTERN ");
        Shop geschuetzt = Shop.create("schutz@test.invalid", "hash", "Schutz", 3);
        Shop normal = Shop.create("normal@test.invalid", "hash", "Normal", 3);
        dienst = aufraeumer(true, 3, "ANDERER, " + geschuetzt.getId());
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(List.of(demo, intern, geschuetzt, normal));

        assertThat(dienst.lauf(JETZT)).isEqualTo(1);
        verify(loeschung).loeschenWennFaellig(eq(normal.getId()), eq(GRENZE), any());
        for (Shop s : List.of(demo, intern, geschuetzt)) {
            verify(loeschung, never()).loeschenWennFaellig(eq(s.getId()), any(), any());
        }
        verify(stripe, never()).delete(anyString());
        // Offene Antraege geschuetzter Laeden: ein Sammel-Hinweis statt nur Log.
        verify(hinweise, org.mockito.Mockito.times(1)).melden(eq("LOESCHUNG"), isNull(), isNull(),
                contains("geschützt"), and(contains(demo.getId()),
                        and(contains(intern.getId() + " (Ordner Intern)"), contains(geschuetzt.getId()))));
    }

    /**
     * Die Sicherung geht mit in die Loesch-Transaktion: verschiebt der Admin
     * den Laden waehrend des Laufs nach "Intern", haelt die zweite Pruefung
     * mit Zeilensperre an.
     */
    @Test
    void sicherungGehtMitInDieLoeschTransaktion() {
        Shop normal = Shop.create("normal@test.invalid", "hash", "Normal", 3);
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(List.of(normal));
        dienst.lauf(JETZT);

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<java.util.function.Function<Shop, String>> schutz =
                org.mockito.ArgumentCaptor.forClass(java.util.function.Function.class);
        verify(loeschung).loeschenWennFaellig(eq(normal.getId()), eq(GRENZE), schutz.capture());
        assertThat(schutz.getValue().apply(normal)).isNull();
        normal.setAdminOrdner("Intern");
        assertThat(schutz.getValue().apply(normal)).isNotNull();
    }

    /** Mehr faellige Laeden als LOESCHUNG_MAX_PRO_LAUF: nichts loeschen, Betreiber warnen. */
    @Test
    void notbremse_zuVieleFaellig_nichtsGeloescht() {
        dienst = aufraeumer(true, 2, "");
        List<Shop> faellig = List.of(laden("A"), laden("B"), mitAbo());
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(faellig);

        assertThat(dienst.lauf(JETZT)).isZero();
        verify(loeschung, never()).loeschenWennFaellig(anyString(), any(), any());
        verify(stripe, never()).delete(anyString());
        // Wie main: ueber BetreiberHinweisService (Admin-Panel, Mail nur mit BETREIBER_MAIL).
        verify(hinweise, org.mockito.Mockito.times(1)).melden(eq("LOESCHUNG"), isNull(), isNull(),
                contains("angehalten"), and(contains("3 Läden"), contains("LOESCHUNG_MAX_PRO_LAUF")));
        verify(mail, never()).sendBetreiberHinweis(anyString(), anyString(), anyString());
    }

    /** Geschuetzte Laeden zaehlen nicht zur Notbremse. */
    @Test
    void notbremse_zaehltNurLoeschbare() {
        Shop demo = Shop.create("demo@test.invalid", "hash", "Demo", 3);
        demo.setDemo(true);
        dienst = aufraeumer(true, 1, "");
        List<Shop> faellig = List.of(demo, laden("A"));
        when(repo.findByLoeschungBeantragtAmBefore(GRENZE)).thenReturn(faellig);

        assertThat(dienst.lauf(JETZT)).isEqualTo(1);
        verify(loeschung).loeschenWennFaellig(eq("A"), eq(GRENZE), any());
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
