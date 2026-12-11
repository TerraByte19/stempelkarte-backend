package com.example.stemplekarte.wallet;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hoechstens 5 Anfragen je Sekunde an Google fuer die Aufraeum-Laeufe
 * (GoogleLoeschungen, GoogleNamenLauf), zusammen gezaehlt. Google erlaubt 20
 * je Sekunde fuer alles - der Rest bleibt den Stempeln an der Kasse.
 */
@Component
public class GoogleTakt {

    static final long ABSTAND_MS = 200;

    private long naechste = Long.MIN_VALUE;

    /** Vor jeder Anfrage aufrufen; wartet, bis sie dran ist. */
    public synchronized void warte() {
        long jetzt = jetztMs();
        if (naechste > jetzt) {
            schlafe(naechste - jetzt);
            jetzt = naechste;
        }
        naechste = jetzt + ABSTAND_MS;
    }

    /**
     * Langen Lauf neben dem Scheduler starten: der hat nur einen Thread, und
     * bei 5 Anfragen je Sekunde stuenden sonst minutenlang alle anderen
     * geplanten Aufgaben. Laeuft der vorige noch, passiert nichts.
     */
    static void imHintergrund(String name, AtomicBoolean laeuft, Runnable lauf) {
        if (!laeuft.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> {
            try {
                lauf.run();
            } finally {
                laeuft.set(false);
            }
        }, name);
        t.setDaemon(true);
        t.start();
    }

    // Im Test ueberschrieben.
    long jetztMs() { return System.nanoTime() / 1_000_000; }

    void schlafe(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Abgebrochen (Server faehrt herunter)");
        }
    }
}
