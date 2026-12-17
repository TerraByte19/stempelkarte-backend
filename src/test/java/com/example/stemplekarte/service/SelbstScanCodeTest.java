package com.example.stemplekarte.service;

import com.example.stemplekarte.service.SelbstScanCode.Inhalt;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Der wechselnde Code des Scan-Displays: gueltig im eigenen und im
 * folgenden 60-Sekunden-Fenster, also mindestens 60 und hoechstens 120
 * Sekunden. Gefaelscht, veraendert oder kaputt: nie gueltig.
 */
class SelbstScanCodeTest {

    private static final String G = "geheim-mindestens-32-zeichen-lang-0123456789";
    private static final Instant T = Instant.parse("2026-12-17T10:00:00Z"); // Fensteranfang
    private final Inhalt i = new Inhalt("SHOP-1", "abcdef0123456789", "CARD-1");

    @Test
    void gueltigBisEndeDesFolgefensters() {
        String c = SelbstScanCode.erzeugen(i, G, T);
        assertThat(SelbstScanCode.pruefen(c, G, T)).contains(i);
        assertThat(SelbstScanCode.pruefen(c, G, T.plusSeconds(119))).contains(i);
        assertThat(SelbstScanCode.pruefen(c, G, T.plusSeconds(120))).isEmpty();
        assertThat(SelbstScanCode.pruefen(c, G, T.minusSeconds(1))).isEmpty();
    }

    @Test
    void amEndeDesFenstersErzeugt_giltNochVolleSechzigSekunden() {
        String c = SelbstScanCode.erzeugen(i, G, T.plusSeconds(59));
        assertThat(SelbstScanCode.pruefen(c, G, T.plusSeconds(119))).contains(i);
        assertThat(SelbstScanCode.pruefen(c, G, T.plusSeconds(120))).isEmpty();
    }

    @Test
    void gefaelschtOderKaputt() {
        String c = SelbstScanCode.erzeugen(i, G, T);
        assertThat(SelbstScanCode.pruefen(c, G + "x", T)).isEmpty();
        assertThat(SelbstScanCode.pruefen("A" + c, G, T)).isEmpty();
        assertThat(SelbstScanCode.pruefen(c + "A", G, T)).isEmpty();
        for (String s : new String[]{null, "", ".", "a.b", "%%%.%%%", "..", c + "." + c}) {
            assertThat(SelbstScanCode.pruefen(s, G, T)).isEmpty();
        }
    }

    @Test
    void andererInhaltMitAlterSignatur_istUngueltig() {
        String c = SelbstScanCode.erzeugen(i, G, T);
        String fremd = SelbstScanCode.erzeugen(new Inhalt("SHOP-1", "abcdef0123456789", "CARD-2"), G, T);
        String gemischt = fremd.substring(0, fremd.indexOf('.')) + c.substring(c.indexOf('.'));
        assertThat(SelbstScanCode.pruefen(gemischt, G, T)).isEmpty();
    }

    @Test
    void ohneGeheimwert_keinCode() {
        String c = SelbstScanCode.erzeugen(i, G, T);
        assertThat(SelbstScanCode.pruefen(c, "", T)).isEmpty();
        assertThat(SelbstScanCode.pruefen(c, null, T)).isEmpty();
    }

    @Test
    void codeIstUrlSicher() {
        assertThat(SelbstScanCode.erzeugen(i, G, T)).matches("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
    }

    @Test
    void rest() {
        assertThat(SelbstScanCode.restSekunden(T)).isEqualTo(60);
        assertThat(SelbstScanCode.restSekunden(T.plusSeconds(45))).isEqualTo(15);
        assertThat(SelbstScanCode.restSekunden(T.plusSeconds(59))).isEqualTo(1);
    }
}
