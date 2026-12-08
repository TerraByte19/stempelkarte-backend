package com.example.stemplekarte.model;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** Testphase: angefangene Tage zaehlen, vorbei = 0, keine = null. */
class TestphaseTest {

    private final Instant jetzt = Instant.parse("2026-11-04T12:00:00Z");

    @Test
    void ohneTestphase_null() {
        Shop s = Shop.create("a@b.de", "hash", "Laden", 3);
        assertThat(s.getTestBis()).isNull();
        assertThat(s.testTageUebrig(jetzt)).isNull();
    }

    @Test
    void tageZaehlen_angefangeneAufgerundet() {
        Shop s = Shop.create("a@b.de", "hash", "Laden", 3);
        s.setTestBis(jetzt.plus(Duration.ofDays(Shop.TEST_TAGE)));
        assertThat(s.testTageUebrig(jetzt)).isEqualTo(30);
        assertThat(s.testTageUebrig(jetzt.plusSeconds(1))).isEqualTo(30);
        assertThat(s.testTageUebrig(jetzt.plus(Duration.ofDays(29)).plusSeconds(1))).isEqualTo(1);
        assertThat(s.testTageUebrig(jetzt.plus(Duration.ofDays(30)))).isZero();
        assertThat(s.testTageUebrig(jetzt.plus(Duration.ofDays(60)))).isZero();
    }

    // ── Hatte der Laden einen Gratis-Monat? ─────────────────────────────

    @Test
    void gratisMonat_ohneMerker_bestandsladenGiltAlsMitGratisMonat() {
        Shop s = Shop.create("a@b.de", "hash", "Laden", 3);
        assertThat(s.hatteGratisMonat()).isTrue();
        s.setTestBis(jetzt.plus(Duration.ofDays(Shop.TEST_TAGE)));
        assertThat(s.hatteGratisMonat()).isTrue();
    }

    /**
     * Vor dem Merker angelegt, aber ohne Gratis-Monat (E-Mail hatte schon
     * einen): ShopService.anlegen setzte das Testende auf die Anlage.
     */
    @Test
    void gratisMonat_ohneMerker_testendeGleichAnlage_keinGratisMonat() {
        Shop s = Shop.create("a@b.de", "hash", "Laden", 3);
        s.setTestBis(s.getCreatedAt().plusMillis(3));
        assertThat(s.hatteGratisMonat()).isFalse();
    }

    @Test
    void gratisMonat_gemerkt_giltVorDerHerleitung() {
        Shop ohne = Shop.create("a@b.de", "hash", "Laden", 3);
        ohne.setTestBis(jetzt.plus(Duration.ofDays(Shop.TEST_TAGE)));
        ohne.setGratisMonat(false);
        assertThat(ohne.hatteGratisMonat()).isFalse();

        Shop mit = Shop.create("c@d.de", "hash", "Laden", 3);
        mit.setTestBis(mit.getCreatedAt());
        mit.setGratisMonat(true);
        assertThat(mit.hatteGratisMonat()).isTrue();
    }
}
