package com.example.stemplekarte.wallet;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Zaehlt, unter welcher Adresse (Host) die iPhones den Wallet-Dienst
 * aufrufen. Fuer den Umzug auf eine eigene Domain: solange hier die alte
 * onrender.com-Adresse auftaucht, haben noch Geraete den alten Pass mit der
 * alten webServiceURL.
 *
 * Knapp gehalten, damit kein Log-Spam entsteht: je Tag, Art und Host genau
 * EINE Logzeile beim ersten Aufruf ("[WALLET-HOST] ERSTER-AUFRUF-HEUTE").
 * Die laufenden Zahlen gibt es ueber GET /api/admin/wallet/hosts.
 *
 * In-Memory wie WalletDiagnose: ueberlebt keinen Neustart, reicht fuer die
 * Kontrolle. Hoechstens MAX_HOSTS verschiedene Hosts - der Host-Header kommt
 * vom Aufrufer, ein Scanner mit Fantasie-Hosts soll den Speicher nicht fuellen.
 */
@Component
public class WalletHostZaehler {

    private static final Logger log = LoggerFactory.getLogger(WalletHostZaehler.class);

    public enum Art { REGISTER, POLL, PASS }

    static final int MAX_HOSTS = 20;
    static final String ANDERE = "(andere)";

    private final Map<String, Map<Art, AtomicLong>> zaehler = new ConcurrentHashMap<>();
    private final Set<String> heuteGeloggt = ConcurrentHashMap.newKeySet();
    private volatile LocalDate logTag = LocalDate.now(ZoneOffset.UTC);
    private final Instant seit = Instant.now();

    /** Zaehlt den Aufruf und gibt den erkannten Host zurueck (fuer die bestehende Logzeile). */
    public String zaehle(Art art, HttpServletRequest request) {
        String host = host(request);
        String schluessel = host;
        if (!zaehler.containsKey(schluessel) && zaehler.size() >= MAX_HOSTS) schluessel = ANDERE;
        zaehler.computeIfAbsent(schluessel, h -> new ConcurrentHashMap<>())
                .computeIfAbsent(art, a -> new AtomicLong())
                .incrementAndGet();

        LocalDate heute = LocalDate.now(ZoneOffset.UTC);
        if (!heute.equals(logTag)) {
            logTag = heute;
            heuteGeloggt.clear();
        }
        if (heuteGeloggt.size() < MAX_HOSTS * Art.values().length
                && heuteGeloggt.add(art + "|" + schluessel)) {
            log.info("[WALLET-HOST] ERSTER-AUFRUF-HEUTE art={} host={}", art, schluessel);
        }
        return host;
    }

    /** Host -> Art -> Anzahl seit dem Start, sortiert. */
    public Map<String, Object> stand() {
        Map<String, Object> hosts = new TreeMap<>();
        zaehler.forEach((host, proArt) -> {
            Map<String, Long> m = new TreeMap<>();
            proArt.forEach((a, n) -> m.put(a.name(), n.get()));
            hosts.put(host, m);
        });
        return Map.of("seit", seit.toString(), "hosts", hosts);
    }

    /**
     * Hinter Render kommt der vom iPhone angesprochene Name im Host-Header an;
     * X-Forwarded-Host hat Vorrang, falls ein Proxy ihn setzt. Ohne Port,
     * klein, hoechstens 100 Zeichen.
     */
    static String host(HttpServletRequest request) {
        String h = request.getHeader("X-Forwarded-Host");
        if (h == null || h.isBlank()) h = request.getHeader("Host");
        if (h == null || h.isBlank()) return "(ohne)";
        h = h.split(",")[0].trim().toLowerCase(Locale.ROOT);
        int doppelpunkt = h.lastIndexOf(':');
        if (doppelpunkt > 0 && h.indexOf(']') < doppelpunkt) h = h.substring(0, doppelpunkt);
        return h.length() > 100 ? h.substring(0, 100) : h;
    }
}
