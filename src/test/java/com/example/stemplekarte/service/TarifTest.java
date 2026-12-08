package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.Tarif;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Ein Tarif: jeder darf alles, gesperrt wird erst nach Testphase plus Schonfrist. */
class TarifTest {

    private Shop laden() {
        return Shop.create("a@b.de", "hash", "Laden", 3);
    }

    @Test
    void ohneEintrag_istPro_bestandslaedenVerlierenNichts() {
        Shop s = laden();
        assertThat(s.getTarif()).isEqualTo(Tarif.PRO);
        for (Tarif.Funktion f : Tarif.Funktion.values()) {
            assertThat(TarifPruefung.darf(s, f)).as(f.name()).isTrue();
        }
    }

    @Test
    void sperre_ist402_nicht403_sonstLoggtDasFrontendAus() {
        var antwort = new com.example.stemplekarte.controller.GlobalExceptionHandler()
                .handleTarif(new TarifPruefung.Gesperrt(Tarif.Funktion.NEWSLETTER));
        assertThat(antwort.getStatusCode().value()).isEqualTo(402);
        assertThat(antwort.getBody()).containsEntry("code", "TARIF").containsEntry("funktion", "NEWSLETTER");
    }

    @Test
    void einTarif_jederDarfAlles_auchFruehererBasicLaden() {
        Shop s = laden();
        s.setTarif(Tarif.BASIC);
        for (Tarif.Funktion f : Tarif.Funktion.values()) {
            assertThat(Tarif.BASIC.erlaubt(f)).as(f.name()).isTrue();
            assertThat(Tarif.PRO.erlaubt(f)).as(f.name()).isTrue();
            assertThat(Tarif.KETTE.erlaubt(f)).as(f.name()).isTrue();
            assertThat(TarifPruefung.darf(s, f)).as(f.name()).isTrue();
        }
        TarifPruefung.pruefe(s, Tarif.Funktion.KAMPAGNEN);   // wirft nicht mehr
    }

    @Test
    void testphase_schonfristSiebenTage_dannSperre_verlaengernHebtAuf() {
        Shop s = laden();
        java.time.Instant jetzt = java.time.Instant.now();
        s.setTestBis(jetzt.plusSeconds(3600));
        assertThat(TarifPruefung.testVorbei(s, jetzt)).isFalse();
        assertThat(TarifPruefung.inSchonfrist(s, jetzt)).isFalse();

        // Tag 0 und Tag 6 nach dem Ende: Schonfrist, nichts gesperrt.
        s.setTestBis(jetzt.minusSeconds(1));
        assertThat(TarifPruefung.testVorbei(s, jetzt)).isFalse();
        assertThat(TarifPruefung.inSchonfrist(s, jetzt)).isTrue();
        TarifPruefung.pruefeTestphase(s);
        s.setTestBis(jetzt.minus(java.time.Duration.ofDays(6)));
        assertThat(TarifPruefung.inSchonfrist(s, jetzt)).isTrue();
        assertThat(TarifPruefung.darf(s, Tarif.Funktion.AUTO_NACHRICHTEN)).isTrue();

        // Tag 7: gesperrt.
        s.setTestBis(jetzt.minus(java.time.Duration.ofDays(7)));
        assertThat(TarifPruefung.testVorbei(s, jetzt)).isTrue();
        assertThat(TarifPruefung.inSchonfrist(s, jetzt)).isFalse();
        assertThatThrownBy(() -> TarifPruefung.pruefeTestphase(s)).isInstanceOf(TarifPruefung.TestVorbei.class);
        assertThatThrownBy(() -> TarifPruefung.pruefe(s, Tarif.Funktion.KAMPAGNEN))
                .isInstanceOf(TarifPruefung.TestVorbei.class);
        assertThat(TarifPruefung.darf(s, Tarif.Funktion.AUTO_NACHRICHTEN)).isFalse();
        assertThat(TarifPruefung.stand(s, 3, 3).testVorbei()).isTrue();

        var antwort = new com.example.stemplekarte.controller.GlobalExceptionHandler()
                .handleTestVorbei(new TarifPruefung.TestVorbei());
        assertThat(antwort.getStatusCode().value()).isEqualTo(402);
        assertThat(antwort.getBody()).containsEntry("code", "TEST_VORBEI");

        s.setTestBis(null);   // bezahlt
        assertThat(TarifPruefung.testVorbei(s, jetzt)).isFalse();
        assertThat(TarifPruefung.inSchonfrist(s, jetzt)).isFalse();
        TarifPruefung.pruefe(s, Tarif.Funktion.KAMPAGNEN);
    }

    @Test
    void stand_zeigtKartenPreisUndAlteFelderFuerDasAlteFrontend() {
        Shop s = laden();
        s.setTarif(Tarif.BASIC);
        TarifPruefung.Stand st = TarifPruefung.stand(s, 150, 180);
        assertThat(st.kundenGrenze()).isNull();
        assertThat(st.grenzeErreicht()).isFalse();
        assertThat(st.funktionen()).containsEntry("kampagnen", true).containsEntry("filialen", true)
                .containsEntry("api", true).containsEntry("mails", true);
        assertThat(st.kunden()).isEqualTo(150);
        assertThat(st.karten()).isEqualTo(180);
        assertThat(st.preisCent()).isEqualTo(4900);
        assertThat(st.preisArt()).isEqualTo("NORMAL");
        assertThat(st.weitereFilialen()).isZero();
        assertThat(st.inSchonfrist()).isFalse();
        assertThat(st.schonfristBis()).isNull();

        assertThat(TarifPruefung.stand(s, 150, 250).preisCent()).isEqualTo(4900);
        s.setMaxOrte(2);
        TarifPruefung.Stand anfrage = TarifPruefung.stand(s, 150, 250);
        assertThat(anfrage.preisArt()).isEqualTo("ANFRAGE");
        assertThat(anfrage.preisCent()).isNull();
        assertThat(anfrage.weitereFilialen()).isEqualTo(2);
    }

    @Test
    void schnittstelle_haengtNurNochAnDerFreischaltung() {
        Shop s = laden();
        assertThat(s.isApiAktiv()).isFalse();
        s.setApiFreigeschaltet(true);
        s.setTarif(Tarif.BASIC);
        assertThat(s.isApiAktiv()).isTrue();
    }

    @Test
    void filialen_haengenNurNochAmAdminLimit() {
        Shop s = laden();
        s.setMaxOrte(3);
        s.setTarif(Tarif.BASIC);
        assertThat(OrteService.erlaubt(s)).isEqualTo(3);
        s.setMaxOrte(0);
        assertThat(OrteService.erlaubt(s)).isZero();
    }

    @Test
    void von_nimmtKleinschreibung_unbekanntKnallt() {
        assertThat(Tarif.von(" basic ")).isEqualTo(Tarif.BASIC);
        assertThat(Tarif.von("Kette")).isEqualTo(Tarif.KETTE);
        assertThatThrownBy(() -> Tarif.von("gold")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Tarif.von(" ")).isInstanceOf(IllegalArgumentException.class);
    }

    // ── Sperrtext ohne Gratis-Monat ─────────────────────────────────────

    /** Fehler: Scanner meldete "Die Gratis-Testphase ist vorbei" an einen Laden, der nie eine hatte. */
    @Test
    void sperrText_ohneGratisMonat_neutral() {
        Shop s = laden();
        s.setTestBis(java.time.Instant.now().minus(java.time.Duration.ofDays(10)));
        s.setGratisMonat(false);
        assertThat(TarifPruefung.testVorbei(s, java.time.Instant.now())).isTrue();
        assertThat(TarifPruefung.sperrText(s)).isEqualTo(TarifPruefung.OHNE_GRATIS_SPERR_TEXT)
                .doesNotContainIgnoringCase("gratis");
        assertThatThrownBy(() -> TarifPruefung.pruefeTestphase(s))
                .isInstanceOf(TarifPruefung.TestVorbei.class)
                .hasMessage(TarifPruefung.OHNE_GRATIS_SPERR_TEXT);
    }

    @Test
    void sperrText_mitGratisMonat_wieBisher() {
        Shop s = laden();
        s.setTestBis(java.time.Instant.now().minus(java.time.Duration.ofDays(10)));
        s.setGratisMonat(true);
        assertThat(TarifPruefung.sperrText(s)).isEqualTo(TarifPruefung.TEST_VORBEI_TEXT);
    }
}
