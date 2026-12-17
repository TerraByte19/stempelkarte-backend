package com.example.stemplekarte.service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

/**
 * Der wechselnde Code des Scan-Displays (Selbst-Scan, Spec
 * docs/specs/2026-12-17-selbst-scan-design.md).
 *
 * <p>Inhalt: Laden, Kennung des Zugangs, Karte und Zeitfenster, dazu ein
 * HMAC-SHA256. Der Schluessel kommt aus SELBST_SCAN_SECRET, ohne diesen aus
 * NFC_COOKIE_SECRET (AppProperties.Nfc.selbstScanGeheimwert), mit eigenem
 * Praefix, damit ein Kunden-Cookie nie als Code durchgeht, und verlaesst den
 * Server nie. Gueltig sind das Fenster, in dem der Code entstand, und das
 * folgende: mindestens 60, hoechstens 120 Sekunden.
 *
 * <p>Der Code sagt nur "von diesem Display, gerade eben". Ob es den Zugang
 * noch gibt und ob er noch ANZEIGE ist, prueft der SelbstScanController.
 */
public final class SelbstScanCode {

    /** Laenge eines Zeitfensters in Sekunden. */
    public static final long FENSTER = 60;
    private static final int MAX_LAENGE = 400;
    private static final Base64.Encoder AUS = Base64.getUrlEncoder().withoutPadding();

    public record Inhalt(String shopId, String kennung, String cardId) {}

    private SelbstScanCode() {}

    public static String erzeugen(Inhalt i, String geheim, Instant jetzt) {
        if (geheim == null || geheim.isBlank()) throw new IllegalStateException("Kein Geheimwert");
        String roh = String.join("|", i.shopId(), i.kennung(), i.cardId(),
                Long.toString(Math.floorDiv(jetzt.getEpochSecond(), FENSTER)));
        byte[] b = roh.getBytes(StandardCharsets.UTF_8);
        return AUS.encodeToString(b) + "." + AUS.encodeToString(hmac(b, geheim));
    }

    /** Leer bei jedem Fehler: gefaelscht, abgelaufen, aus der Zukunft, kaputt, ohne Geheimwert. */
    public static Optional<Inhalt> pruefen(String code, String geheim, Instant jetzt) {
        if (code == null || code.length() > MAX_LAENGE || geheim == null || geheim.isBlank()) {
            return Optional.empty();
        }
        String[] t = code.split("\\.", -1);
        if (t.length != 2 || t[0].isEmpty() || t[1].isEmpty()) return Optional.empty();
        try {
            byte[] b = Base64.getUrlDecoder().decode(t[0]);
            byte[] sig = Base64.getUrlDecoder().decode(t[1]);
            if (!MessageDigest.isEqual(hmac(b, geheim), sig)) return Optional.empty();
            String[] f = new String(b, StandardCharsets.UTF_8).split("\\|", -1);
            if (f.length != 4) return Optional.empty();
            long alter = Math.floorDiv(jetzt.getEpochSecond(), FENSTER) - Long.parseLong(f[3]);
            if (alter < 0 || alter > 1) return Optional.empty();
            return Optional.of(new Inhalt(f[0], f[1], f[2]));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** Sekunden bis zum naechsten Fenster (1 bis 60). */
    public static long restSekunden(Instant jetzt) {
        return FENSTER - Math.floorMod(jetzt.getEpochSecond(), FENSTER);
    }

    private static byte[] hmac(byte[] daten, String geheim) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(("selbstscan:" + geheim).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return m.doFinal(daten);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
