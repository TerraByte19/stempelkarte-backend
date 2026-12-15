package com.example.stemplekarte.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Live-Push des Stempelstands an die offene Kunden-Kartenseite (/karte/...).
 *
 * Der Scan laeuft auf dem Personal-Geraet, die Kartenseite haengt beim Gast.
 * Bisher aktualisierte sie sich nur per Polling (alle paar Sekunden) - der
 * Gast sah den neuen Stempel also mit Verzoegerung. Hier haelt jede offene
 * Kartenseite eine SSE-Verbindung; nach dem Scan wird der neue Stand sofort
 * gepusht.
 *
 * In-Memory, ein Prozess. Laeuft nur solange EINE Render-Instanz aktiv ist
 * (aktuell der Fall). Bei mehreren Instanzen muesste das ueber einen
 * gemeinsamen Bus laufen - dann faellt es einfach auf das Polling zurueck.
 */
@Service
public class CardEventHub {

    private static final Logger log = LoggerFactory.getLogger(CardEventHub.class);

    // Schluessel = customerCard-ID (CC-...). Mehrere offene Tabs pro Karte moeglich.
    private final Map<String, List<SseEmitter>> emitters = new ConcurrentHashMap<>();

    private static final long TIMEOUT_MS = 30 * 60 * 1000L; // 30 Min, dann reconnectet der Browser

    public SseEmitter subscribe(String customerCardId) {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        List<SseEmitter> list = emitters.computeIfAbsent(customerCardId, k -> new CopyOnWriteArrayList<>());
        list.add(emitter);

        emitter.onCompletion(() -> remove(customerCardId, emitter));
        emitter.onTimeout(() -> remove(customerCardId, emitter));
        // Kunde hat die Seite geschlossen (Tomcat meldet das als Fehler): normal.
        emitter.onError(e -> {
            log.debug("SSE-Verbindung fuer {} vom Browser getrennt: {}", customerCardId, e.toString());
            remove(customerCardId, emitter);
        });

        senden(customerCardId, emitter, SseEmitter.event().name("hello").data("ok"));
        return emitter;
    }

    /** Neuen Stempelstand an alle offenen Kartenseiten dieser Karte pushen. */
    public void publishStamps(String customerCardId, int stamps, int totalRewards, int threshold) {
        List<SseEmitter> list = emitters.get(customerCardId);
        if (list == null || list.isEmpty()) return;

        String json = String.format(
                "{\"stamps\":%d,\"totalRewards\":%d,\"threshold\":%d}",
                stamps, totalRewards, threshold);

        for (SseEmitter emitter : list) {
            senden(customerCardId, emitter, SseEmitter.event().name("stamps").data(json));
        }
        log.debug("SSE-Push stamps={} an {} Verbindung(en) fuer {}", stamps, list.size(), customerCardId);
    }

    /** Neuen Stand einer Guthabenkarte an alle offenen Kartenseiten pushen (Ereignis "balance"). */
    public void publishBalance(String customerCardId, long standCents) {
        List<SseEmitter> list = emitters.get(customerCardId);
        if (list == null || list.isEmpty()) return;
        String json = "{\"standCents\":" + standCents + "}";
        for (SseEmitter emitter : list) {
            senden(customerCardId, emitter, SseEmitter.event().name("balance").data(json));
        }
    }

    /** Guthabenkarte ersetzt: alle offenen Seiten der alten Karte trennen. Beim Neuverbinden gibt es 404. */
    public void beende(String customerCardId) {
        List<SseEmitter> list = emitters.remove(customerCardId);
        if (list != null) list.forEach(SseEmitter::complete);
    }

    /**
     * Neuen Punktestand an alle offenen Kartenseiten dieser Karte pushen.
     *
     * Eigenes Ereignis statt publishStamps mitzubenutzen: die Kundenseite
     * zeichnet fuer Punkte etwas anderes als ein Stempelraster, und ein
     * gemeinsames Ereignis mit halb gefuellten Feldern waere auf beiden
     * Seiten eine Fallunterscheidung.
     *
     * zielName darf null sein - dann hat die Karte keinen Katalog.
     */
    public void publishPoints(String customerCardId, long pointsX100,
                              String zielName, long fehlendX100) {
        List<SseEmitter> list = emitters.get(customerCardId);
        if (list == null || list.isEmpty()) return;

        String json = String.format(
                "{\"pointsX100\":%d,\"zielName\":%s,\"fehlendX100\":%d}",
                pointsX100,
                zielName == null ? "null" : "\"" + zielName.replace("\"", "\\\"") + "\"",
                fehlendX100);

        for (SseEmitter emitter : list) {
            senden(customerCardId, emitter, SseEmitter.event().name("points").data(json));
        }
        log.debug("SSE-Push points={} an {} Verbindung(en) fuer {}",
                pointsX100, list.size(), customerCardId);
    }

    /**
     * Ein Ereignis an eine Kartenseite. Scheitert es, ist die Seite fast immer
     * einfach zu (Broken pipe, Emitter schon beendet) - das ist kein Fehler,
     * also nur DEBUG und die Verbindung austragen. Das Polling der Seite
     * bleibt ohnehin als Rueckfall.
     */
    private void senden(String customerCardId, SseEmitter emitter, SseEmitter.SseEventBuilder event) {
        try {
            emitter.send(event);
        } catch (Exception e) {
            log.debug("SSE-Verbindung fuer {} weg, ausgetragen: {}", customerCardId, e.toString());
            remove(customerCardId, emitter);
        }
    }

    /** Offene Live-Verbindungen fuer eine Karte (fuer Tests). */
    public int offeneVerbindungen(String customerCardId) {
        List<SseEmitter> list = emitters.get(customerCardId);
        return list == null ? 0 : list.size();
    }

    private void remove(String customerCardId, SseEmitter emitter) {
        List<SseEmitter> list = emitters.get(customerCardId);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) emitters.remove(customerCardId);
        }
    }

    /** Heartbeat, damit Proxys (Render) die Leerlauf-Verbindung nicht kappen. */
    @Scheduled(fixedRate = 20_000)
    public void heartbeat() {
        emitters.forEach((key, list) -> {
            for (SseEmitter emitter : list) {
                senden(key, emitter, SseEmitter.event().comment("ping"));
            }
        });
    }
}
