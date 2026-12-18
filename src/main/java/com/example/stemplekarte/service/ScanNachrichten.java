package com.example.stemplekarte.service;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Card;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Nachrichten nach einem Selbst-Scan: am Scan-Display und auf der Seite, die
 * der Kunde auf dem Handy sieht. Vier Momente, jeder mit Ueberschrift und
 * Text. Der Laden kann jeden Text im Karten-Editor selbst schreiben
 * (Card.scan_*); leer = Standardtext in der Sprache des Kunden.
 *
 * <p>{praemie} in einem Text wird zur Praemie der Karte. Eigene Texte gelten
 * in allen Sprachen gleich (der Laden schreibt sie in seiner Sprache).
 */
public final class ScanNachrichten {

    private ScanNachrichten() {}

    public static final int TITEL_MAX = 60;
    public static final int TEXT_MAX = 160;
    public static final String PLATZHALTER = "{praemie}";

    /** Die vier Momente; index = Lage in Card#getScanNachrichten (titel = 2*index, text = 2*index+1). */
    public enum Moment {
        NOCH_ZWEI("noch2", "selbst.n2"),
        NOCH_EINS("noch1", "selbst.n1"),
        VOLL("voll", "selbst.voll"),
        EINGELOEST("eingeloest", "selbst.einl");

        final String feld;
        final String key;

        Moment(String feld, String key) {
            this.feld = feld;
            this.key = key;
        }
    }

    public record Nachricht(String titel, String text) {}

    /** Feldnamen der API: noch2Titel, noch2Text, ... eingeloestText - in der Reihenfolge der Card. */
    public static final String[] FELDER = {
            "noch2Titel", "noch2Text", "noch1Titel", "noch1Text",
            "vollTitel", "vollText", "eingeloestTitel", "eingeloestText"};

    /**
     * Welcher Moment nach einem Stempel gilt, oder null (weiter weg). Noch 2
     * nur, wenn die Karte mehr als 2 Felder hat - sonst waere es die ganze Karte.
     */
    public static Moment nachStempel(int stempel, int ziel, boolean voll, boolean eingeloest) {
        if (eingeloest) return Moment.EINGELOEST;
        if (voll) return Moment.VOLL;
        int fehlen = ziel - stempel;
        if (fehlen == 1) return Moment.NOCH_EINS;
        if (fehlen == 2 && ziel > 2) return Moment.NOCH_ZWEI;
        return null;
    }

    /** Eigener Text der Karte, sonst Standard; {praemie} ersetzt. */
    public static Nachricht fuer(Card card, Moment m, String lang) {
        String[] eigen = eigene(card);
        String titel = eigen[m.ordinal() * 2];
        String text = eigen[m.ordinal() * 2 + 1];
        if (titel == null) titel = Texts.t(lang, m.key + "_titel");
        if (text == null) text = Texts.t(lang, m.key + "_text");
        String praemie = card.getRewardText() != null && !card.getRewardText().isBlank()
                ? card.getRewardText() : Texts.t(lang, "selbst.praemie_wort");
        return new Nachricht(titel.replace(PLATZHALTER, praemie), text.replace(PLATZHALTER, praemie));
    }

    private static String[] eigene(Card card) {
        String[] e = card.getScanNachrichten();
        return e != null && e.length == FELDER.length ? e : new String[FELDER.length];
    }

    /** Eigene Texte der Karte als Map (null = Standard), fuer Display und Editor. */
    public static Map<String, Object> alsMap(Card card) {
        String[] eigen = eigene(card);
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < FELDER.length; i++) m.put(FELDER[i], eigen[i]);
        return m;
    }

    /**
     * Bereinigt 8 Eingaben (Reihenfolge wie FELDER): Steuerzeichen raus,
     * Leerraum zusammen, leer = null. Zu lang: IllegalArgumentException mit
     * einem Satz fuer den Laden (GlobalExceptionHandler macht 400 daraus).
     */
    public static String[] pruefe(String[] eingaben) {
        if (eingaben == null || eingaben.length != FELDER.length) {
            throw new IllegalArgumentException("Ungültige Eingabe");
        }
        String[] aus = new String[FELDER.length];
        for (int i = 0; i < FELDER.length; i++) {
            String v = eingaben[i];
            if (v != null) {
                v = v.replaceAll("[\\p{Cntrl}\\p{Cf}&&[^\\u200D\\u200E\\u200F]]", " ").replaceAll("\\s+", " ").strip();
            }
            if (v == null || v.isEmpty()) continue;
            int max = i % 2 == 0 ? TITEL_MAX : TEXT_MAX;
            if (v.codePointCount(0, v.length()) > max) {
                throw new IllegalArgumentException(i % 2 == 0
                        ? "Eine Überschrift darf höchstens " + TITEL_MAX + " Zeichen haben."
                        : "Ein Text darf höchstens " + TEXT_MAX + " Zeichen haben.");
            }
            aus[i] = v;
        }
        return aus;
    }
}
