package com.example.stemplekarte.service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * Prueft, dass eine Meldung wirklich von Stripe kommt. Stripe schickt im
 * Kopf "Stripe-Signature: t=<Zeit>,v1=<HMAC>"; signiert ist "<Zeit>.<Text>"
 * mit HMAC-SHA256 und dem Geheimnis des Webhook-Endpunkts.
 */
public final class StripeSignatur {

    private StripeSignatur() {}

    /** Aeltere Meldungen gelten nicht (Schutz gegen Wiedereinspielen). */
    public static final long TOLERANZ_SEKUNDEN = 300;

    public static boolean gueltig(byte[] text, String kopf, String geheimnis, long jetztSekunden) {
        if (text == null || kopf == null || geheimnis == null || geheimnis.isBlank()) return false;
        String zeit = null;
        java.util.List<String> signaturen = new java.util.ArrayList<>();
        for (String teil : kopf.split(",")) {
            int i = teil.indexOf('=');
            if (i <= 0) continue;
            String name = teil.substring(0, i).strip();
            String wert = teil.substring(i + 1).strip();
            if (name.equals("t")) zeit = wert;
            else if (name.equals("v1")) signaturen.add(wert);
        }
        if (zeit == null || signaturen.isEmpty()) return false;
        long t;
        try {
            t = Long.parseLong(zeit);
        } catch (NumberFormatException e) {
            return false;
        }
        if (Math.abs(jetztSekunden - t) > TOLERANZ_SEKUNDEN) return false;

        byte[] erwartet = hmac(geheimnis, zeit, text);
        for (String s : signaturen) {
            byte[] bekommen;
            try {
                bekommen = HexFormat.of().parseHex(s);
            } catch (IllegalArgumentException e) {
                continue;
            }
            // Vergleich in fester Zeit.
            if (MessageDigest.isEqual(erwartet, bekommen)) return true;
        }
        return false;
    }

    /** Der Kopf, den Stripe schicken wuerde - fuer Tests. */
    public static String kopf(byte[] text, String geheimnis, long zeitSekunden) {
        String zeit = Long.toString(zeitSekunden);
        return "t=" + zeit + ",v1=" + HexFormat.of().formatHex(hmac(geheimnis, zeit, text));
    }

    private static byte[] hmac(String geheimnis, String zeit, byte[] text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(geheimnis.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((zeit + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(text);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 fehlt", e);
        }
    }
}
