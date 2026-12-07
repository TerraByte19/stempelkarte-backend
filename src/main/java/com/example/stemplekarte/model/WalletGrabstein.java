package com.example.stemplekarte.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

/**
 * Grabstein einer geloeschten Kundenkarte, nur fuer Apple Wallet.
 *
 * <p>Warum: wird eine Kundenkarte geloescht (Laden geloescht, DSGVO-Loeschung
 * des Kunden), bleibt der Pass auf dem iPhone liegen und sieht aus wie
 * immer. Damit das iPhone einen letzten, "ungueltigen" Stand (voided) holen
 * kann, muss der Wallet-Webdienst die Karte noch kennen: Anmeldung pruefen
 * (authToken), in der Poll-Liste melden und den Pass bauen. Dafuer reicht
 * dieser Grabstein - die Kundenkarte selbst ist weg.
 *
 * <p>Datenschutz: kein Name, keine E-Mail, keine Kunden-ID, keine Stempel.
 * Nur die Seriennummer (zufaellige Kartennummer), der SHA-256 des
 * authTokens (der Token selbst steht nicht hier; das iPhone schickt ihn bei
 * jedem Aufruf mit), die Sprache des Kunden fuer den Hinweistext, Laden- und
 * Kartenname, damit der Kunde erkennt, welche Karte gemeint ist. Nach der
 * Frist loescht das Aufraeumen (WalletEntwertung) den Grabstein und die
 * zugehoerigen Geraete-Registrierungen: 90 Tage nach dem Loeschen eines
 * Ladens, 30 Tage nach einer DSGVO-Loeschung des Kunden (dsgvo=true,
 * Inhaber-Entscheidung - die Registrierung mit Push-Token haengt an einer
 * Person, die ausdruecklich die Loeschung verlangt hat).
 */
@Entity
@Table(name = "wallet_grabsteine")
public class WalletGrabstein {

    @Id
    @Column(name = "serial_number", length = 64)
    private String serialNumber;

    @Column(name = "auth_token_hash", nullable = false, length = 64)
    private String authTokenHash;

    @Column(name = "sprache", length = 8)
    private String sprache;

    @Column(name = "laden_name", length = 255)
    private String ladenName;

    @Column(name = "karten_name", length = 255)
    private String kartenName;

    // Stand fuer die Poll-Liste. Nach dem Commit der Loeschung noch einmal
    // auf "jetzt" gesetzt (WalletEntwertung#loeschzeitNachCommit).
    @Column(name = "geloescht_am", nullable = false)
    private Instant geloeschtAm;

    // Aus einer DSGVO-Loeschung: kuerzere Frist (stempelkarte.wallet.grabstein-tage-dsgvo).
    @Column(name = "dsgvo", nullable = false, columnDefinition = "boolean default false")
    private boolean dsgvo;

    protected WalletGrabstein() {}

    public static WalletGrabstein create(String serial, String authToken, String sprache,
                                         String ladenName, String kartenName, Instant geloeschtAm) {
        return create(serial, authToken, sprache, ladenName, kartenName, geloeschtAm, false);
    }

    public static WalletGrabstein create(String serial, String authToken, String sprache,
                                         String ladenName, String kartenName, Instant geloeschtAm,
                                         boolean dsgvo) {
        WalletGrabstein g = new WalletGrabstein();
        g.dsgvo = dsgvo;
        g.serialNumber = serial;
        g.authTokenHash = hash(authToken);
        g.sprache = sprache;
        g.ladenName = kuerze(ladenName);
        g.kartenName = kuerze(kartenName);
        g.geloeschtAm = geloeschtAm;
        return g;
    }

    /** Passt der vom iPhone geschickte Token? Vergleich in konstanter Zeit. */
    public boolean tokenPasst(String token) {
        if (token == null || authTokenHash == null) return false;
        return MessageDigest.isEqual(
                hash(token).getBytes(StandardCharsets.US_ASCII),
                authTokenHash.getBytes(StandardCharsets.US_ASCII));
    }

    static String hash(String token) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(
                    (token == null ? "" : token).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String kuerze(String s) {
        if (s == null) return null;
        return s.length() <= 255 ? s : s.substring(0, 255);
    }

    public String getSerialNumber() { return serialNumber; }
    public String getSprache() { return sprache; }
    public String getLadenName() { return ladenName; }
    public String getKartenName() { return kartenName; }
    public Instant getGeloeschtAm() { return geloeschtAm; }
    public boolean isDsgvo() { return dsgvo; }
}
