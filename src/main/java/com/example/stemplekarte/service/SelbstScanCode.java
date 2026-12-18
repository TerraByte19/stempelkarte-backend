package com.example.stemplekarte.service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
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
 *
 * <p>Zwei Formate. Das kurze (seit 2026-12-17, {@link #kurz}) haelt den
 * QR-Code am Display klein und grob: 29 Zeichen Base32 (A-Z, 2-7) aus
 * Karten-ID (4 Byte), Anfang der Zugangs-Kennung (4 Byte) und 10 Byte HMAC
 * ueber beides plus Zeitfenster. Das Fenster steht nicht im Code, der Server
 * probiert das aktuelle und das vorige. Nur Grossbuchstaben und Ziffern -
 * damit nimmt der QR-Encoder den Alphanumerik-Modus. Das lange Format
 * ({@link #erzeugen}) bleibt fuer Karten-IDs ausserhalb von CARD-XXXXXXXX und
 * wird weiter angenommen.
 */
public final class SelbstScanCode {

    /** Laenge eines Zeitfensters in Sekunden. */
    public static final long FENSTER = 60;
    private static final int MAX_LAENGE = 400;
    private static final Base64.Encoder AUS = Base64.getUrlEncoder().withoutPadding();

    /** Laenge des kurzen Codes: 18 Byte = 144 Bit, in Base32 29 Zeichen. */
    public static final int KURZ_LAENGE = 29;
    private static final int KURZ_SIG = 10;
    private static final byte KURZ_FORMAT = 2;
    private static final String B32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    public record Inhalt(String shopId, String kennung, String cardId) {}

    /**
     * Was ein gueltiger Code (beider Formate) nennt. Im kurzen Format fehlt
     * der Laden (kommt ueber die Karte) und von der Kennung steht nur der
     * Anfang drin: {@link #passt} sagt, ob ein Zugang gemeint ist.
     */
    public record Ziel(String shopId, String cardId, String kennung) {
        public boolean passt(String kennungDesZugangs) {
            if (kennungDesZugangs == null) return false;
            return shopId == null ? kennungDesZugangs.startsWith(kennung) : kennungDesZugangs.equals(kennung);
        }
    }

    private SelbstScanCode() {}

    /**
     * Kurzer Code fuer den QR des Displays. Leer, wenn die Karten-ID nicht
     * die uebliche Form CARD-XXXXXXXX (8 Hex-Zeichen) hat oder die Kennung
     * nicht 16 Hex-Zeichen ist - dann nimmt der Aufrufer das lange Format.
     */
    public static Optional<String> kurz(String cardId, String kennung, String geheim, Instant jetzt) {
        if (geheim == null || geheim.isBlank()) throw new IllegalStateException("Kein Geheimwert");
        if (cardId == null || !cardId.matches("CARD-[0-9A-F]{8}")
                || kennung == null || !kennung.matches("[0-9a-f]{16}")) {
            return Optional.empty();
        }
        byte[] ziel = new byte[8];
        System.arraycopy(HexFormat.of().parseHex(cardId.substring(5)), 0, ziel, 0, 4);
        System.arraycopy(HexFormat.of().parseHex(kennung.substring(0, 8)), 0, ziel, 4, 4);
        byte[] alles = Arrays.copyOf(ziel, 8 + KURZ_SIG);
        System.arraycopy(kurzSig(ziel, fenster(jetzt), geheim), 0, alles, 8, KURZ_SIG);
        return Optional.of(base32(alles));
    }

    /**
     * Prueft einen Code beider Formate. Leer bei jedem Fehler. Das kurze
     * Format ist unabhaengig von Gross-/Kleinschreibung.
     */
    public static Optional<Ziel> lesen(String code, String geheim, Instant jetzt) {
        if (code != null && code.length() == KURZ_LAENGE && code.indexOf('.') < 0) {
            return pruefenKurz(code, geheim, jetzt);
        }
        return pruefen(code, geheim, jetzt).map(i -> new Ziel(i.shopId(), i.cardId(), i.kennung()));
    }

    /**
     * Ab wann der Code gilt (Anfang seines Fensters). Leer bei jedem Fehler.
     * Damit gibt ein Code einer Karte nur einen Stempel: Neuladen der Seite
     * zaehlt nicht, der naechste Code des Displays schon.
     */
    public static Optional<Instant> beginn(String code, String geheim, Instant jetzt) {
        if (lesen(code, geheim, jetzt).isEmpty()) return Optional.empty();
        long f = fenster(jetzt);
        if (code.length() == KURZ_LAENGE && code.indexOf('.') < 0) {
            byte[] b = base32Lesen(code);
            byte[] ziel = Arrays.copyOf(b, 8);
            byte[] sig = Arrays.copyOfRange(b, 8, 8 + KURZ_SIG);
            if (!MessageDigest.isEqual(kurzSig(ziel, f, geheim), sig)) f = f - 1;
        } else {
            String[] t = new String(Base64.getUrlDecoder().decode(code.split("\\.", -1)[0]),
                    StandardCharsets.UTF_8).split("\\|", -1);
            f = Long.parseLong(t[3]);
        }
        return Optional.of(Instant.ofEpochSecond(f * FENSTER));
    }

    static Optional<Ziel> pruefenKurz(String code, String geheim, Instant jetzt) {
        if (code == null || code.length() != KURZ_LAENGE || geheim == null || geheim.isBlank()) {
            return Optional.empty();
        }
        byte[] b = base32Lesen(code);
        if (b == null) return Optional.empty();
        byte[] ziel = Arrays.copyOf(b, 8);
        byte[] sig = Arrays.copyOfRange(b, 8, 8 + KURZ_SIG);
        long jetztFenster = fenster(jetzt);
        // Beide Fenster immer rechnen: die Antwortzeit verraet nicht, welches passt.
        boolean aktuell = MessageDigest.isEqual(kurzSig(ziel, jetztFenster, geheim), sig);
        boolean vorig = MessageDigest.isEqual(kurzSig(ziel, jetztFenster - 1, geheim), sig);
        if (!(aktuell | vorig)) return Optional.empty();
        HexFormat hex = HexFormat.of();
        return Optional.of(new Ziel(null,
                "CARD-" + hex.withUpperCase().formatHex(ziel, 0, 4),
                hex.formatHex(ziel, 4, 8)));
    }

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

    private static long fenster(Instant jetzt) {
        return Math.floorDiv(jetzt.getEpochSecond(), FENSTER);
    }

    /** HMAC ueber Formatbyte, Ziel und Fenster, auf 10 Byte (80 Bit) gekuerzt. */
    private static byte[] kurzSig(byte[] ziel, long fenster, String geheim) {
        // Das Formatbyte trennt vom langen Format (das beginnt mit "SHOP-").
        byte[] daten = ByteBuffer.allocate(1 + ziel.length + 8).put(KURZ_FORMAT).put(ziel).putLong(fenster).array();
        return Arrays.copyOf(hmac(daten, geheim), KURZ_SIG);
    }

    /** Base32 nach RFC 4648, ohne Fuellzeichen. */
    static String base32(byte[] b) {
        StringBuilder sb = new StringBuilder((b.length * 8 + 4) / 5);
        int puffer = 0;
        int bits = 0;
        for (byte x : b) {
            puffer = (puffer << 8) | (x & 0xFF);
            bits += 8;
            while (bits >= 5) {
                sb.append(B32.charAt((puffer >>> (bits - 5)) & 31));
                bits -= 5;
            }
        }
        if (bits > 0) sb.append(B32.charAt((puffer << (5 - bits)) & 31));
        return sb.toString();
    }

    /** Gegenstueck zu base32, Gross/Klein egal. Null bei fremden Zeichen oder Restbits ungleich 0. */
    static byte[] base32Lesen(String s) {
        byte[] out = new byte[s.length() * 5 / 8];
        int puffer = 0;
        int bits = 0;
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'a' && c <= 'z') c = (char) (c - 'a' + 'A');
            int v = B32.indexOf(c);
            if (v < 0) return null;
            puffer = (puffer << 5) | v;
            bits += 5;
            if (bits >= 8) {
                out[n++] = (byte) (puffer >>> (bits - 8));
                bits -= 8;
            }
            puffer &= (1 << bits) - 1;
        }
        // Nur eine Schreibweise je Code: uebrige Bits muessen 0 sein.
        return puffer == 0 ? out : null;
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
