package com.example.stemplekarte.service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.regex.Pattern;

/** Grenzen und Fristen der Guthabenkarte, an einer Stelle. Alles in Cent und Berliner Zeit. */
public final class GuthabenRegeln {

    public static final ZoneId ZONE = ZoneId.of("Europe/Berlin");

    /** Hoechststand je Karte. */
    public static final long MAX_STAND_CENTS = 25_000;
    /** Hoechstens so viel Aufladung je Karte und Kalendermonat. */
    public static final long MAX_MONAT_CENTS = 25_000;
    public static final long GUTSCHEIN_MIN_CENTS = 100;
    public static final long GUTSCHEIN_MAX_CENTS = 25_000;

    /** So lange laesst sich die letzte Buchung zuruecknehmen. */
    public static final Duration STORNO_FRIST = Duration.ofHours(24);
    /** So lange gilt der QR-Code vom Scanner. */
    public static final Duration KASSEN_CODE_FRIST = Duration.ofHours(24);
    /**
     * So lange holt das verkaufende Geraet einen neuen Code fuer einen offenen
     * Gutschein. Danach nur der Inhaber: ein neuer Code macht den alten tot, und
     * wer den Gutschein spaeter neu ausstellt, koennte das Geld selbst einloesen.
     */
    public static final Duration NEUER_CODE_FRIST = Duration.ofMinutes(30);
    /** So lange holt sich der Browser ein verlorenes Ergebnis noch einmal, ab dem ersten Mal. */
    public static final Duration WIEDERHOL_FRIST = Duration.ofHours(24);

    public static final String KASSEN_HINWEIS = "Bitte auch in deiner Kasse buchen.";
    /**
     * 403 fuer die Aushilfe auf den Guthaben-Wegen. Nicht StaffToken.NUR_MITARBEITER_TEXT
     * ("darf nur stempeln"): beim Guthaben darf die Aushilfe auch Stand sehen und abbuchen.
     */
    public static final String NUR_ABBUCHEN_TEXT =
            "Dieser Zugang darf nur stempeln und Guthaben abbuchen. Alles andere braucht einen Mitarbeiter-Zugang.";
    /** Jeder Stempelweg, auch aus alten Laden-Apps: 400 mit diesem Text. */
    public static final String NICHT_STEMPELN =
            "Das ist eine Guthabenkarte. Bitte Scanner oder App neu laden.";
    public static final String NUR_AN_DER_KASSE = "Diese Karte bekommst du an der Kasse.";
    /** QR-Code mit Kartennummer statt Zahlcode: damit laesst sich nicht bezahlen. */
    public static final String KEIN_ZAHLCODE =
            "Mit diesem QR-Code lässt sich nicht bezahlen. Bitte den Code auf der Wallet-Karte scannen.";

    public static final DateTimeFormatter DATUM = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9-]{16,64}");

    private GuthabenRegeln() {}

    public static LocalDate tag(Instant i) { return i.atZone(ZONE).toLocalDate(); }

    /** Beginn des Tages in Berlin. */
    public static Instant tagesanfang(Instant i) { return tag(i).atStartOfDay(ZONE).toInstant(); }

    /** Beginn des Kalendermonats in Berlin. */
    public static Instant monatsanfang(Instant i) {
        return tag(i).withDayOfMonth(1).atStartOfDay(ZONE).toInstant();
    }

    /** 31.12. des dritten Jahres nach der Aufladung oder dem Verkauf. */
    public static LocalDate gueltigBis(Instant i) {
        return LocalDate.of(tag(i).getYear() + 3, 12, 31);
    }

    /**
     * Der Schluessel eines Vorgangs kommt vom Scanner (UUID). Pflicht: ohne
     * ihn liesse sich eine nach einem Netzfehler wiederholte Anfrage nicht
     * von einer zweiten Buchung unterscheiden.
     */
    static String pruefeKey(String key) {
        String k = key == null ? "" : key.trim();
        if (!KEY.matcher(k).matches()) {
            throw new IllegalArgumentException("Es fehlt die Vorgangsnummer. Bitte Scanner oder App neu laden.");
        }
        return k;
    }
}
