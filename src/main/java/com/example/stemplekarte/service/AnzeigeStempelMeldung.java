package com.example.stemplekarte.service;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Letzter erfolgreicher Selbst-Scan je Scan-Display und Karte, damit das
 * Display kurz die Stempel des Kunden zeigt ("5 von 8"). Der
 * SelbstScanController merkt sich den Stempel, das Display fragt ueber
 * GET /api/anzeige/stempel nach (AnzeigeController).
 *
 * <p>Nur im Speicher, keine Datenbank: die Meldung ist nach
 * {@link #HALTBAR} wertlos, ein Neustart verliert hoechstens eine Anzeige.
 * Bewusst ohne Kunde und Namen - nur Zahlen, die der Kunde ohnehin auf
 * seinem Handy sieht.
 *
 * <p>Schluessel: Laden + Kennung des Zugangs + Karte. Laden und Kennung
 * kommen beim Lesen aus dem Token des Displays, ein anderes Display oder ein
 * anderer Laden trifft also nie eine fremde Meldung.
 *
 * <p>Laeuft der Server mit mehreren Instanzen, sieht das Display nur
 * Stempel, die auf seiner Instanz gefallen sind (kein gemeinsamer Speicher).
 */
@Component
public class AnzeigeStempelMeldung {

    /** So lange gilt eine Meldung; aeltere werden nicht mehr ausgegeben. */
    public static final Duration HALTBAR = Duration.ofSeconds(30);

    /**
     * Was das Display zeigt. nr steigt mit jedem Stempel (auch ueber einen
     * Neustart hinweg, Start = Uhrzeit in ms): daran erkennt das Display
     * einen neuen Stempel.
     */
    public record Meldung(long nr, int stempel, int von, boolean voll, boolean eingeloest, Instant wann) {}

    private final ConcurrentHashMap<String, Meldung> meldungen = new ConcurrentHashMap<>();
    private final AtomicLong zaehler = new AtomicLong(System.currentTimeMillis());

    /** Stempel gefallen. Volle Karte: stempel = von, egal ob sie schon neu angefangen hat. */
    public void merken(String shopId, String kennung, String cardId,
                       int stempel, int von, boolean voll, Instant jetzt) {
        merken(shopId, kennung, cardId, stempel, von, voll, false, jetzt);
    }

    /** Wie oben; eingeloest = Praemie gerade am Display eingeloest (zaehlt auch als voll). */
    public void merken(String shopId, String kennung, String cardId,
                       int stempel, int von, boolean voll, boolean eingeloest, Instant jetzt) {
        if (shopId == null || kennung == null || cardId == null || jetzt == null) return;
        aufraeumen(jetzt);
        int ziel = Math.max(von, 0);
        boolean ganz = voll || eingeloest;
        int s = ganz ? ziel : Math.max(0, Math.min(stempel, ziel));
        meldungen.put(schluessel(shopId, kennung, cardId),
                new Meldung(zaehler.incrementAndGet(), s, ziel, ganz, eingeloest, jetzt));
    }

    /** Juengster Stempel an diesem Display fuer diese Karte, wenn nicht aelter als HALTBAR. */
    public Optional<Meldung> lesen(String shopId, String kennung, String cardId, Instant jetzt) {
        if (shopId == null || kennung == null || cardId == null || jetzt == null) return Optional.empty();
        Meldung m = meldungen.get(schluessel(shopId, kennung, cardId));
        if (m == null) return Optional.empty();
        if (abgelaufen(m, jetzt)) {
            meldungen.remove(schluessel(shopId, kennung, cardId), m);
            return Optional.empty();
        }
        return Optional.of(m);
    }

    /** Alte Eintraege weg: die Karte bleibt so klein wie die Zahl der Displays mit Stempel in den letzten 30 s. */
    private void aufraeumen(Instant jetzt) {
        meldungen.values().removeIf(m -> abgelaufen(m, jetzt));
    }

    private static boolean abgelaufen(Meldung m, Instant jetzt) {
        return m.wann().plus(HALTBAR).isBefore(jetzt);
    }

    private static String schluessel(String shopId, String kennung, String cardId) {
        return shopId + '|' + kennung + '|' + cardId;
    }

    /** Fuer Tests. */
    int anzahl() {
        return meldungen.size();
    }
}
