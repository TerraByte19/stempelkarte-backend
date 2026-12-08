package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Konto loeschen sperrt den Laden sofort mit eigenem Grund LOESCHUNG.
 * Die Sperre haengt an zahlungGesperrtAb, damit Scanner, Nachrichten und
 * NFC ohne neue Abfragen gesperrt sind (TarifPruefung.testVorbei). Gefahr:
 * Stripe-Meldungen und Admin-Knoepfe heben diese Frist sonst wieder auf
 * (setZahlungGesperrtAb(null)). Waehrend der Loeschung darf das nur
 * loeschungZuruecknehmen(). Was Stripe oder der Admin in der Zeit an der
 * Zahlungsfrist aendern, landet darunter und gilt nach dem Zuruecknehmen.
 */
class LoeschungSperreTest {

    private static final Instant JETZT = Instant.parse("2026-12-01T10:00:00Z");

    private Shop laden() {
        return Shop.create("laden@test.invalid", "hash", "Laden", 3);
    }

    @Test
    void beantragen_sperrtSofortMitEigenemGrund() {
        Shop s = laden();
        s.loeschungBeantragen(JETZT);

        assertThat(s.getLoeschungBeantragtAm()).isEqualTo(JETZT);
        assertThat(s.getZahlungGesperrtAb()).isEqualTo(JETZT);
        assertThat(s.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_LOESCHUNG);
        assertThat(TarifPruefung.testVorbei(s, JETZT)).isTrue();
        assertThat(TarifPruefung.sperrGrund(s)).isEqualTo(TarifPruefung.GRUND_LOESCHUNG);
        assertThat(s.loeschungAm()).isEqualTo(JETZT.plus(Duration.ofDays(30)));
    }

    @Test
    void auchNachAbgelaufenerTestphase_bleibtDerGrundLoeschung() {
        Shop s = laden();
        // Testphase plus Schonfrist lag schon vor dem Antrag: ohne Vorrang
        // fuer LOESCHUNG hiesse der Grund TEST.
        s.setTestBis(JETZT.minus(Duration.ofDays(20)));
        s.loeschungBeantragen(JETZT);
        assertThat(TarifPruefung.sperrGrund(s)).isEqualTo(TarifPruefung.GRUND_LOESCHUNG);
    }

    @Test
    void stripeUndAdmin_hebenDieSperreNichtAuf() {
        Shop s = laden();
        s.loeschungBeantragen(JETZT);

        s.setZahlungGesperrtAb(null);                                       // bezahlt, Admin-Testphase
        s.setZahlungGesperrtAb(JETZT.plus(Duration.ofDays(5)), Shop.SPERRE_ENDE); // Abo beendet

        assertThat(s.getZahlungGesperrtAb()).isEqualTo(JETZT);
        assertThat(s.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_LOESCHUNG);
    }

    @Test
    void zuruecknehmen_hebtAllesAuf() {
        Shop s = laden();
        s.loeschungBeantragen(JETZT);
        s.loeschungZuruecknehmen();

        assertThat(s.getLoeschungBeantragtAm()).isNull();
        assertThat(s.getZahlungGesperrtAb()).isNull();
        assertThat(s.getZahlungSperrGrund()).isNull();
        assertThat(s.loeschungAm()).isNull();
        // Danach wirken die normalen Setter wieder.
        s.setZahlungGesperrtAb(JETZT, Shop.SPERRE_AUSFALL);
        assertThat(s.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
    }

    @Test
    void zuruecknehmen_bringtDieSperreVonVorherZurueck() {
        Shop s = laden();
        Instant ausfall = JETZT.plus(Duration.ofDays(3));
        s.setZahlungGesperrtAb(ausfall, Shop.SPERRE_AUSFALL);
        s.loeschungBeantragen(JETZT);
        // Ein zweiter Antrag darf LOESCHUNG nicht als "alte Sperre" merken.
        s.loeschungBeantragen(JETZT.plusSeconds(60));
        s.loeschungZuruecknehmen();

        assertThat(s.getZahlungGesperrtAb()).isEqualTo(ausfall);
        assertThat(s.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
        assertThat(s.sperreWegenAusfall()).isTrue();

        // Ein spaeterer Antrag ohne Sperre bringt beim Zuruecknehmen keine alte mit.
        s.setZahlungGesperrtAb(null);
        s.loeschungBeantragen(JETZT);
        s.loeschungZuruecknehmen();
        assertThat(s.getZahlungGesperrtAb()).isNull();
        assertThat(s.getZahlungSperrGrund()).isNull();
    }

    @Test
    void waehrendDerLoeschung_aendertSichDieZahlungsfristDarunter() {
        Shop s = laden();
        s.setStripeAbo("sub_1", "active", "MONAT", JETZT.plus(Duration.ofDays(30)), false);
        s.loeschungBeantragen(JETZT);
        assertThat(s.aboLiefBeimLoeschAntrag()).isTrue();

        Instant ende = JETZT.plus(Duration.ofDays(7));
        s.setZahlungGesperrtAb(ende, Shop.SPERRE_ENDE);
        // Die Loeschsperre bleibt, darunter steht jetzt die Frist nach Abo-Ende.
        assertThat(s.getZahlungGesperrtAb()).isEqualTo(JETZT);
        assertThat(s.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_LOESCHUNG);
        assertThat(s.getZahlungsFrist()).isEqualTo(ende);
        assertThat(s.getZahlungsFristGrund()).isEqualTo(Shop.SPERRE_ENDE);
        assertThat(s.aboLiefBeimLoeschAntrag()).isTrue();

        // Aufgehoben (Ueberweisung, Testphase): Frist und "Abo lief" weg.
        s.setZahlungGesperrtAb(null);
        assertThat(s.getZahlungsFrist()).isNull();
        assertThat(s.getZahlungsFristGrund()).isNull();
        assertThat(s.aboLiefBeimLoeschAntrag()).isFalse();
        assertThat(s.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_LOESCHUNG);

        s.loeschungZuruecknehmen();
        assertThat(s.getZahlungGesperrtAb()).isNull();
        assertThat(s.getZahlungSperrGrund()).isNull();
    }

    @Test
    void ohneAntrag_keinLoeschDatum() {
        assertThat(laden().loeschungAm()).isNull();
        assertThat(TarifPruefung.sperrGrund(laden())).isNull();
    }

    @Test
    void scanner_bekommtDenLoeschText() {
        Shop s = laden();
        s.loeschungBeantragen(Instant.now().minusSeconds(1));
        assertThatThrownBy(() -> TarifPruefung.pruefeTestphase(s))
                .isInstanceOf(TarifPruefung.TestVorbei.class)
                .hasMessage(TarifPruefung.LOESCHUNG_TEXT);
    }

    /** Sonderpreis 0 Euro hebt sonst jede Sperre auf (schonfristBis), die Loeschsperre aber nicht. */
    @Test
    void nullEuroLaden_mitLoeschAntrag_istGesperrt() {
        Shop s = laden();
        s.setFesterPreisCent(0);
        assertThat(TarifPruefung.testVorbei(s, JETZT)).isFalse();

        s.loeschungBeantragen(JETZT);
        assertThat(s.schonfristBis()).isEqualTo(JETZT);
        assertThat(TarifPruefung.testVorbei(s, JETZT)).isTrue();
        assertThat(TarifPruefung.sperrGrund(s)).isEqualTo(TarifPruefung.GRUND_LOESCHUNG);
    }

    @Test
    void adminSetztNullEuroWaehrendDerLoeschung_bleibtGesperrt() {
        Shop s = laden();
        s.loeschungBeantragen(JETZT);
        s.setFesterPreisCent(0);

        assertThat(TarifPruefung.testVorbei(s, JETZT.plus(Duration.ofDays(1)))).isTrue();
        assertThat(TarifPruefung.sperrGrund(s)).isEqualTo(TarifPruefung.GRUND_LOESCHUNG);

        // Nach dem Zuruecknehmen gilt der Sonderpreis wieder: frei.
        s.loeschungZuruecknehmen();
        assertThat(s.schonfristBis()).isNull();
        assertThat(TarifPruefung.testVorbei(s, JETZT.plus(Duration.ofDays(1)))).isFalse();
    }
}
