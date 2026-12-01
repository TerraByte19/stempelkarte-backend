package com.example.stemplekarte.service;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class StripeSignaturTest {

    private static final String GEHEIM = "whsec_test_geheimnis";
    private static final byte[] TEXT = "{\"id\":\"evt_1\",\"name\":\"Café\"}".getBytes(StandardCharsets.UTF_8);
    private static final long JETZT = 1_800_000_000L;

    @Test
    void richtigeSignatur_gilt() {
        String kopf = StripeSignatur.kopf(TEXT, GEHEIM, JETZT);
        assertThat(StripeSignatur.gueltig(TEXT, kopf, GEHEIM, JETZT)).isTrue();
        assertThat(StripeSignatur.gueltig(TEXT, kopf, GEHEIM, JETZT + 299)).isTrue();
    }

    @Test
    void fremdeSignatur_giltNicht() {
        String kopf = "t=" + JETZT + ",v1=" + "00".repeat(32);
        assertThat(StripeSignatur.gueltig(TEXT, kopf, GEHEIM, JETZT)).isFalse();
    }

    @Test
    void kopf_hatDasFormatVonStripe() throws Exception {
        // Gegenprobe mit javax.crypto: signiert ist "<Zeit>.<Inhalt>".
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(GEHEIM.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((JETZT + ".").getBytes(StandardCharsets.UTF_8));
        String erwartet = java.util.HexFormat.of().formatHex(mac.doFinal(TEXT));
        assertThat(StripeSignatur.kopf(TEXT, GEHEIM, JETZT)).isEqualTo("t=" + JETZT + ",v1=" + erwartet);
    }

    @Test
    void geaenderterText_giltNicht() {
        String kopf = StripeSignatur.kopf(TEXT, GEHEIM, JETZT);
        byte[] anders = "{\"id\":\"evt_2\",\"name\":\"Café\"}".getBytes(StandardCharsets.UTF_8);
        assertThat(StripeSignatur.gueltig(anders, kopf, GEHEIM, JETZT)).isFalse();
    }

    @Test
    void falschesGeheimnis_giltNicht() {
        String kopf = StripeSignatur.kopf(TEXT, "whsec_anderes", JETZT);
        assertThat(StripeSignatur.gueltig(TEXT, kopf, GEHEIM, JETZT)).isFalse();
    }

    @Test
    void zuAlt_oderAusDerZukunft_giltNicht() {
        String kopf = StripeSignatur.kopf(TEXT, GEHEIM, JETZT);
        assertThat(StripeSignatur.gueltig(TEXT, kopf, GEHEIM, JETZT + 301)).isFalse();
        assertThat(StripeSignatur.gueltig(TEXT, kopf, GEHEIM, JETZT - 301)).isFalse();
    }

    @Test
    void mehrereSignaturen_eineReicht() {
        String echt = StripeSignatur.kopf(TEXT, GEHEIM, JETZT);
        String kopf = "t=" + JETZT + ",v1=" + "ab".repeat(32) + "," + echt.substring(echt.indexOf("v1=")) + ",v0=alt";
        assertThat(StripeSignatur.gueltig(TEXT, kopf, GEHEIM, JETZT)).isTrue();
    }

    @Test
    void kaputterKopf_oderKeinGeheimnis_giltNicht() {
        assertThat(StripeSignatur.gueltig(TEXT, null, GEHEIM, JETZT)).isFalse();
        assertThat(StripeSignatur.gueltig(TEXT, "", GEHEIM, JETZT)).isFalse();
        assertThat(StripeSignatur.gueltig(TEXT, "t=abc,v1=zz", GEHEIM, JETZT)).isFalse();
        assertThat(StripeSignatur.gueltig(TEXT, "v1=" + "00".repeat(32), GEHEIM, JETZT)).isFalse();
        assertThat(StripeSignatur.gueltig(TEXT, StripeSignatur.kopf(TEXT, GEHEIM, JETZT), "", JETZT)).isFalse();
    }
}
