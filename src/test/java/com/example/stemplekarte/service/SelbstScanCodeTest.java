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

    // --- kurzes Format (QR am Display: Base32, ohne Fenster, HMAC 80 Bit) ---

    private static final String KARTE = "CARD-1A2B3C4D";
    private static final String KENNUNG = "abcdef0123456789";

    private static String kurz(Instant wann) {
        return SelbstScanCode.kurz(KARTE, KENNUNG, G, wann).orElseThrow();
    }

    @Test
    void kurz_29ZeichenBase32_undGueltigBisEndeDesFolgefensters() {
        String c = kurz(T.plusSeconds(59));
        assertThat(c).hasSize(SelbstScanCode.KURZ_LAENGE).matches("[A-Z2-7]{29}");
        SelbstScanCode.Ziel z = SelbstScanCode.lesen(c, G, T).orElseThrow();
        assertThat(z.cardId()).isEqualTo(KARTE);
        assertThat(z.shopId()).isNull();
        assertThat(z.passt(KENNUNG)).isTrue();
        assertThat(z.passt("abcdef01ffffffff")).isTrue(); // nur der Anfang steht drin
        assertThat(z.passt("bbcdef0123456789")).isFalse();
        assertThat(SelbstScanCode.lesen(c, G, T.plusSeconds(119))).isPresent();
        assertThat(SelbstScanCode.lesen(c, G, T.plusSeconds(120))).isEmpty();
        assertThat(SelbstScanCode.lesen(c, G, T.minusSeconds(1))).isEmpty();
    }

    @Test
    void kurz_mindestens60Sekunden_undNachZweiFensternAbgelaufen() {
        String c = kurz(T);
        assertThat(SelbstScanCode.lesen(c, G, T.plusSeconds(60))).isPresent();
        assertThat(SelbstScanCode.lesen(c, G, T.plusSeconds(120))).isEmpty();
        assertThat(SelbstScanCode.lesen(c, G, T.plusSeconds(600))).isEmpty();
    }

    @Test
    void kurz_grossKleinEgal() {
        String c = kurz(T);
        assertThat(SelbstScanCode.lesen(c.toLowerCase(), G, T)).isPresent();
        String gemischt = c.substring(0, 10).toLowerCase() + c.substring(10);
        assertThat(SelbstScanCode.lesen(gemischt, G, T)).isPresent();
    }

    @Test
    void kurz_gefaelschtOderKaputt() {
        String c = kurz(T);
        assertThat(SelbstScanCode.lesen(c, G + "x", T)).isEmpty();
        assertThat(SelbstScanCode.lesen(c, null, T)).isEmpty();
        // Jedes einzelne Zeichen veraendert: nie gueltig (auch das letzte mit dem Fuellbit).
        for (int k = 0; k < c.length(); k++) {
            char alt = c.charAt(k);
            for (char neu : new char[]{'A', 'B', '7', 'Q'}) {
                if (neu == alt) continue;
                String f = c.substring(0, k) + neu + c.substring(k + 1);
                assertThat(SelbstScanCode.lesen(f, G, T)).as(f).isEmpty();
            }
        }
        for (String s : new String[]{c.substring(1), c + "A", c.replace(c.charAt(3), '1'), "0".repeat(29), "=".repeat(29)}) {
            assertThat(SelbstScanCode.lesen(s, G, T)).as(s).isEmpty();
        }
    }

    @Test
    void kurz_andereKarteOderAndererZugang_andereSignatur() {
        String a = kurz(T);
        String b = SelbstScanCode.kurz("CARD-1A2B3C4E", KENNUNG, G, T).orElseThrow();
        String z = SelbstScanCode.kurz(KARTE, "bbcdef0123456789", G, T).orElseThrow();
        // Ziel des einen, Signatur des anderen: ungueltig.
        assertThat(SelbstScanCode.lesen(b.substring(0, 13) + a.substring(13), G, T)).isEmpty();
        assertThat(SelbstScanCode.lesen(z.substring(0, 13) + a.substring(13), G, T)).isEmpty();
    }

    @Test
    void kurz_nurFuerUeblicheKartenIds() {
        assertThat(SelbstScanCode.kurz("CARD-1", KENNUNG, G, T)).isEmpty();
        assertThat(SelbstScanCode.kurz("CARD-1a2b3c4d", KENNUNG, G, T)).isEmpty();
        assertThat(SelbstScanCode.kurz("CARD-1A2B3C4DE", KENNUNG, G, T)).isEmpty();
        assertThat(SelbstScanCode.kurz(KARTE, "kurz", G, T)).isEmpty();
        assertThat(SelbstScanCode.kurz(null, KENNUNG, G, T)).isEmpty();
    }

    @Test
    void langesFormatWirdWeiterGelesen() {
        String c = SelbstScanCode.erzeugen(i, G, T);
        SelbstScanCode.Ziel z = SelbstScanCode.lesen(c, G, T).orElseThrow();
        assertThat(z).isEqualTo(new SelbstScanCode.Ziel("SHOP-1", "CARD-1", "abcdef0123456789"));
        assertThat(z.passt("abcdef0123456789")).isTrue();
        assertThat(z.passt("abcdef01")).isFalse();
    }

    @Test
    void base32_hinUndZurueck() {
        byte[] b = new byte[18];
        for (int k = 0; k < b.length; k++) b[k] = (byte) (k * 37 + 5);
        String s = SelbstScanCode.base32(b);
        assertThat(s).hasSize(29);
        assertThat(SelbstScanCode.base32Lesen(s)).isEqualTo(b);
        assertThat(SelbstScanCode.base32("foobar".getBytes())).isEqualTo("MZXW6YTBOI"); // RFC 4648
    }

    @Test
    void rest() {
        assertThat(SelbstScanCode.restSekunden(T)).isEqualTo(60);
        assertThat(SelbstScanCode.restSekunden(T.plusSeconds(45))).isEqualTo(15);
        assertThat(SelbstScanCode.restSekunden(T.plusSeconds(59))).isEqualTo(1);
    }

    @Test
    void beginn_nenntDenAnfangDesCodes_beideFormate() {
        java.time.Instant t = java.time.Instant.ofEpochSecond(1_800_000_000L - (1_800_000_000L % 60) + 10);
        java.time.Instant anfang = t.minusSeconds(10);
        String lang = SelbstScanCode.erzeugen(new SelbstScanCode.Inhalt("SHOP-1", "abcdef0123456789", "CARD-1"), G, t);
        String kurz = SelbstScanCode.kurz("CARD-0A1B2C3D", "abcdef0123456789", G, t).orElseThrow();
        // im eigenen Fenster und im naechsten: immer der Anfang des Codes
        for (String c : new String[]{lang, kurz}) {
            assertThat(SelbstScanCode.beginn(c, G, t.plusSeconds(20))).contains(anfang);
            assertThat(SelbstScanCode.beginn(c, G, t.plusSeconds(80))).contains(anfang);
            assertThat(SelbstScanCode.beginn(c, G, t.plusSeconds(140))).isEmpty();
        }
        assertThat(SelbstScanCode.beginn("unsinn", G, t)).isEmpty();
    }
}
