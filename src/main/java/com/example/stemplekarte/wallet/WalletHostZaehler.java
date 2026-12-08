package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashSet;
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
 * Gezaehlt wird erst NACH erfolgreicher Pruefung (gueltiger authToken bzw.
 * bekanntes Geraet) - ein Scanner, der /wallet/v1/... mit Fantasie-Hosts
 * abklopft, verfaelscht die Zahlen nicht.
 *
 * Grundlage ist allein der Host-Header. X-Forwarded-Host wird nur
 * mitgeloggt: Render dokumentiert nicht, was es dort setzt, und aus der
 * Render-Community gibt es Berichte von onrender.com im X-Forwarded-Host trotz
 * eigener Domain. Den Host-Header schickt das iPhone selbst, und Render
 * ordnet eigene Domains ueber genau diesen Header zu. Die erste Logzeile des
 * Tages zeigt beide Werte - weichen sie ab, sieht man es dort.
 *
 * Knapp gehalten, damit kein Log-Spam entsteht: je Tag, Art und Host genau
 * EINE Logzeile beim ersten Aufruf ("[WALLET-HOST] ERSTER-AUFRUF-HEUTE").
 * Die laufenden Zahlen gibt es ueber GET /api/admin/wallet/hosts.
 *
 * Bekannte Hosts (onrender.com, Host aus base-url, stempelkarte.wallet-hosts)
 * werden immer einzeln gefuehrt. Fuer alle anderen gibt es hoechstens
 * MAX_FREMDE Plaetze, danach "(andere)" - so kann niemand die bekannten
 * verdraengen oder den Speicher fuellen.
 *
 * In-Memory wie WalletDiagnose: ueberlebt keinen Neustart, reicht fuer die
 * Kontrolle.
 */
@Component
public class WalletHostZaehler {

    private static final Logger log = LoggerFactory.getLogger(WalletHostZaehler.class);

    public enum Art { REGISTER, POLL, PASS }

    static final String RENDER_HOST = "stempelkarte-backend.onrender.com";
    static final int MAX_FREMDE = 20;
    static final String ANDERE = "(andere)";

    private final Set<String> bekannt;
    private final Map<String, Map<Art, AtomicLong>> zaehler = new ConcurrentHashMap<>();
    private final Set<String> fremde = ConcurrentHashMap.newKeySet();
    private final Set<String> heuteGeloggt = ConcurrentHashMap.newKeySet();
    private volatile LocalDate logTag = LocalDate.now(ZoneOffset.UTC);
    private final Instant seit = Instant.now();

    @Autowired
    public WalletHostZaehler(AppProperties props, @Value("${stempelkarte.wallet-hosts:}") String weitere) {
        this(bekannteHosts(props != null ? props.baseUrl() : null, weitere));
    }

    WalletHostZaehler(Collection<String> bekannt) {
        Set<String> s = new LinkedHashSet<>();
        for (String h : bekannt) if (h != null && !h.isBlank()) s.add(normalisiere(h));
        this.bekannt = Set.copyOf(s);
    }

    static Set<String> bekannteHosts(String baseUrl, String weitere) {
        Set<String> s = new LinkedHashSet<>();
        s.add(RENDER_HOST);
        if (baseUrl != null && !baseUrl.isBlank()) {
            try {
                String h = URI.create(baseUrl.trim()).getHost();
                if (h != null) s.add(h);
            } catch (IllegalArgumentException ignored) {
                // kaputte base-url: dann eben ohne
            }
        }
        if (weitere != null) {
            for (String h : weitere.split(",")) if (!h.isBlank()) s.add(h.trim());
        }
        return s;
    }

    /** Nur der Host aus dem Host-Header, fuer Logzeilen - zaehlt nichts. */
    public static String host(HttpServletRequest request) {
        String h = request.getHeader("Host");
        if (h == null || h.isBlank()) return "(ohne)";
        return normalisiere(h);
    }

    /** Zaehlt einen GEPRUEFTEN Aufruf. Aufrufer ruft das erst nach erfolgreicher Auth. */
    public void zaehle(Art art, HttpServletRequest request) {
        String host = host(request);
        String schluessel = host;
        if (!bekannt.contains(host) && !fremde.contains(host)) {
            if (fremde.size() < MAX_FREMDE) fremde.add(host);
            else schluessel = ANDERE;
        }
        zaehler.computeIfAbsent(schluessel, h -> new ConcurrentHashMap<>())
                .computeIfAbsent(art, a -> new AtomicLong())
                .incrementAndGet();

        LocalDate heute = LocalDate.now(ZoneOffset.UTC);
        if (!heute.equals(logTag)) {
            logTag = heute;
            heuteGeloggt.clear();
        }
        if (heuteGeloggt.add(art + "|" + schluessel)) {
            String xfh = request.getHeader("X-Forwarded-Host");
            log.info("[WALLET-HOST] ERSTER-AUFRUF-HEUTE art={} host={} xForwardedHost={}",
                    art, schluessel, xfh == null ? "-" : kurz(xfh));
        }
    }

    /** Host -> Art -> Anzahl seit dem Start, sortiert. Bekannte Hosts stehen immer drin. */
    public Map<String, Object> stand() {
        Map<String, Object> hosts = new TreeMap<>();
        for (String b : bekannt) hosts.put(b, new TreeMap<String, Long>());
        zaehler.forEach((host, proArt) -> {
            Map<String, Long> m = new TreeMap<>();
            proArt.forEach((a, n) -> m.put(a.name(), n.get()));
            hosts.put(host, m);
        });
        return Map.of("seit", seit.toString(), "bekannt", bekannt, "hosts", hosts);
    }

    /** Ohne Port, klein, hoechstens 100 Zeichen. */
    static String normalisiere(String roh) {
        String h = roh.split(",")[0].trim().toLowerCase(Locale.ROOT);
        int doppelpunkt = h.lastIndexOf(':');
        if (doppelpunkt > 0 && h.indexOf(']') < doppelpunkt) h = h.substring(0, doppelpunkt);
        return kurz(h);
    }

    private static String kurz(String s) {
        return s.length() > 100 ? s.substring(0, 100) : s;
    }
}
