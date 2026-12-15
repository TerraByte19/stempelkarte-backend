package com.example.stemplekarte.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hoechstens n Versuche je Schluessel (meist die IP) in einem Zeitfenster.
 * Fuer offene Endpunkte, hinter denen eine teure Anfrage steckt (Google,
 * Apple). Im Speicher, je Instanz - reicht fuer einen Render-Dienst.
 */
public final class Drossel {

    public static final String TEXT = "Zu viele Versuche. Bitte in ein paar Minuten noch einmal.";

    /** Ab so vielen Schluesseln wird aufgeraeumt. */
    static final int MAX_SCHLUESSEL = 5000;

    private final int max;
    private final Duration fenster;
    private final Map<String, Deque<Instant>> versuche = new ConcurrentHashMap<>();

    public Drossel(int max, Duration fenster) {
        this.max = max;
        this.fenster = fenster;
    }

    /** Wirft IllegalArgumentException (400) bei zu vielen Versuchen. */
    public void pruefe(String key, Instant jetzt) {
        String k = (key == null || key.isBlank()) ? "?" : key;
        Deque<Instant> zeiten = versuche.computeIfAbsent(k, x -> new ArrayDeque<>());
        synchronized (zeiten) {
            Instant grenze = jetzt.minus(fenster);
            while (!zeiten.isEmpty() && zeiten.peekFirst().isBefore(grenze)) zeiten.pollFirst();
            if (zeiten.size() >= max) throw new IllegalArgumentException(TEXT);
            zeiten.addLast(jetzt);
        }
        if (versuche.size() > MAX_SCHLUESSEL) aufraeumen(jetzt);
    }

    /**
     * Nur nachsehen, nicht zaehlen: true = im Fenster sind schon max
     * Eintraege. Zusammen mit merke() fuer Faelle, in denen nur ein
     * GELUNGENER Vorgang zaehlen soll (Daten-Export: ein im Mobilnetz
     * abgebrochener Download soll nicht eine Stunde sperren).
     */
    public boolean voll(String key, Instant jetzt) {
        Deque<Instant> zeiten = versuche.get(schluessel(key));
        if (zeiten == null) return false;
        synchronized (zeiten) {
            Instant grenze = jetzt.minus(fenster);
            while (!zeiten.isEmpty() && zeiten.peekFirst().isBefore(grenze)) zeiten.pollFirst();
            return zeiten.size() >= max;
        }
    }

    /** Einen Vorgang zaehlen, ohne zu pruefen (siehe voll). */
    public void merke(String key, Instant jetzt) {
        Deque<Instant> zeiten = versuche.computeIfAbsent(schluessel(key), x -> new ArrayDeque<>());
        synchronized (zeiten) {
            zeiten.addLast(jetzt);
        }
        if (versuche.size() > MAX_SCHLUESSEL) aufraeumen(jetzt);
    }

    private static String schluessel(String key) {
        return (key == null || key.isBlank()) ? "?" : key;
    }

    /**
     * Alte Schluessel nicht ewig behalten. Frueher hiess das versuche.clear():
     * wer 5000 Schluessel erzeugte (erfundene IPs oder E-Mails), setzte damit
     * ALLE Zaehler auf null, auch den der E-Mail, die er gerade bombardierte.
     * Jetzt fliegt zuerst, was ausserhalb des Fensters liegt, und reicht das
     * nicht, der am laengsten ruhige Schluessel - die aktiven bleiben.
     */
    synchronized void aufraeumen(Instant jetzt) {
        if (versuche.size() <= MAX_SCHLUESSEL) return;
        Instant grenze = jetzt.minus(fenster);
        List<Map.Entry<String, Instant>> rest = new ArrayList<>();
        for (Map.Entry<String, Deque<Instant>> e : versuche.entrySet()) {
            Instant letzter;
            synchronized (e.getValue()) {
                letzter = e.getValue().peekLast();
            }
            if (letzter == null || letzter.isBefore(grenze)) {
                versuche.remove(e.getKey(), e.getValue());
            } else {
                rest.add(Map.entry(e.getKey(), letzter));
            }
        }
        // Auf 80 % herunter, damit nicht jede weitere Anfrage wieder aufraeumt.
        int zuViel = versuche.size() - MAX_SCHLUESSEL * 4 / 5;
        if (zuViel <= 0) return;
        rest.sort(Map.Entry.comparingByValue());
        for (int i = 0; i < zuViel && i < rest.size(); i++) versuche.remove(rest.get(i).getKey());
    }

    /** Fuer Tests: wie viele Schluessel gerade gezaehlt werden. */
    int schluessel() {
        return versuche.size();
    }
}
