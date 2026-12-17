package com.example.stemplekarte.service;

import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.google.zxing.qrcode.decoder.Mode;
import com.google.zxing.qrcode.encoder.Encoder;
import com.google.zxing.qrcode.encoder.QRCode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Zahlcode der Guthabenkarte: neu 128 Bit als Base32 (26 Zeichen, A-Z2-7),
 * alt 256 Bit base64url (43). Beide gelten, beide verschwinden aus dem Log.
 * Und der Grund fuer den Wechsel: der QR-Code wird deutlich kleiner.
 */
class ZahlCodeTest {

    private static final String ALT = "aB-_" + "x9Yz".repeat(9) + "Q-_";

    @Test
    void neu_26ZeichenBase32_128BitZufall() {
        Set<String> gesehen = new HashSet<>();
        for (int i = 0; i < 2000; i++) {
            String c = ZahlCode.neu();
            assertThat(c).hasSize(26).matches("[A-Z2-7]{26}");
            // 128 Bit: das letzte Zeichen traegt nur noch 3 Bit, die unteren 2 sind 0.
            assertThat("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c.charAt(25)) & 3).isZero();
            gesehen.add(c);
        }
        assertThat(gesehen).hasSize(2000);
    }

    @Test
    void base32_wieRfc4648_ohneAuffuellung() {
        String[][] faelle = {{"", ""}, {"f", "MY"}, {"fo", "MZXQ"}, {"foo", "MZXW6"}, {"foob", "MZXW6YQ"},
                {"fooba", "MZXW6YTB"}, {"foobar", "MZXW6YTBOI"}};
        for (String[] f : faelle) {
            assertThat(ZahlCode.base32(f[0].getBytes(StandardCharsets.US_ASCII))).as(f[0]).isEqualTo(f[1]);
        }
        assertThat(ZahlCode.base32(new byte[16])).isEqualTo("A".repeat(26));
    }

    @Test
    void lesen_neuOhneRuecksichtAufGrossKlein_altZeichenFuerZeichen() {
        String neu = ZahlCode.neu();
        assertThat(QrPayload.zahlCode("SG:" + neu)).isEqualTo(neu);
        assertThat(QrPayload.zahlCode("sg:" + neu.toLowerCase())).isEqualTo(neu);
        assertThat(QrPayload.zahlCode(" Sg: " + neu + "\n")).isEqualTo(neu);
        assertThat(QrPayload.zahlCode("SG:" + ALT)).isEqualTo(ALT);
        assertThat(QrPayload.zahlCode("SG:" + ALT.toUpperCase())).isEqualTo(ALT.toUpperCase());
        // Falsche Laenge oder Zeichen ausserhalb von Base32: unlesbar, ohne den Inhalt zu nennen.
        for (String kaputt : new String[]{neu.substring(1), neu + "A", neu.substring(1) + "1", neu.substring(1) + "8",
                neu.substring(1) + "-", ALT.substring(1)}) {
            assertThatThrownBy(() -> QrPayload.zahlCode("SG:" + kaputt)).as(kaputt)
                    .isInstanceOf(IllegalArgumentException.class).hasMessage(QrPayload.UNGUELTIG);
        }
    }

    @Test
    void maskiert_beideLaengen_mitUndOhneSg() {
        String neu = ZahlCode.neu();
        for (String code : new String[]{neu, neu.toLowerCase(), ALT}) {
            for (String s : new String[]{"SG:" + code, "sg: " + code, code, " " + code + "\n", code + "x", "x" + code,
                    code + "8", "{\"cid\":\"" + code + "\"}", "SK:" + code}) {
                assertThat(QrPayload.maskiert(s)).as(s).contains("***")
                        .doesNotContain(code.substring(1, code.length() - 1));
            }
        }
        // Echte Kennungen bleiben lesbar, auch die langen der Guthabenkarte (CC- + 20).
        for (String s : new String[]{"SK:CC-1A2B3C4D", "SK:CC-ABCDEF2345ABCDEF2345",
                "{\"cid\":\"CUST-" + java.util.UUID.randomUUID().toString().toUpperCase() + "\",\"cardId\":\"CARD-1A2B3C4D\"}"}) {
            assertThat(QrPayload.maskiert(s)).isEqualTo(s);
        }
    }

    /** Der Grund fuer das neue Format: QR-Version mit ZXing ausgerechnet. */
    @Test
    void qrCode_kleiner_neuAlphanumerisch() throws Exception {
        String neu = QrPayload.fuerGuthaben(ZahlCode.neu()), alt = QrPayload.fuerGuthaben(GutscheinToken.neu());
        assertThat(neu).hasSize(29);
        assertThat(alt).hasSize(46);
        StringBuilder bericht = new StringBuilder();
        for (ErrorCorrectionLevel stufe : ErrorCorrectionLevel.values()) {
            QRCode n = Encoder.encode(neu, stufe), a = Encoder.encode(alt, stufe);
            assertThat(n.getMode()).isEqualTo(Mode.ALPHANUMERIC);
            assertThat(a.getMode()).isEqualTo(Mode.BYTE);
            assertThat(n.getVersion().getVersionNumber()).isLessThan(a.getVersion().getVersionNumber());
            bericht.append(stufe).append(": alt ").append(a.getVersion().getVersionNumber())
                    .append(", neu ").append(n.getVersion().getVersionNumber()).append("; ");
        }
        assertThat(Encoder.encode(neu, ErrorCorrectionLevel.M).getVersion().getVersionNumber()).isEqualTo(2);
        assertThat(Encoder.encode(alt, ErrorCorrectionLevel.M).getVersion().getVersionNumber()).isEqualTo(4);
        System.out.println("[QR-VERSION] " + bericht);
    }
}
