package com.example.stemplekarte.service;

import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Wohin Stripe den Laden zurueckschickt (Bezahlseite, Kundenportal).
 *
 * <p>Der Login der App steckt im localStorage, und der gilt nur fuer genau
 * eine Origin. Startet der Laden auf www.stampit-app.de und kommt auf einer
 * anderen Adresse an (frueher immer die erste aus FRONTEND_URL), ist er dort
 * abgemeldet. Deshalb: zurueck auf die Origin des Aufrufs - aber nur, wenn
 * sie eine bekannte Adresse der App ist (FRONTEND_URL oder die Website mit
 * und ohne www). Alles andere bekommt die erste Adresse aus FRONTEND_URL,
 * sonst waere das eine offene Weiterleitung.
 *
 * <p>Nur fuer die Rueckkehr von Stripe. Links in Mails bleiben bei der
 * ersten Adresse aus FRONTEND_URL.
 */
public class RueckkehrAdresse {

    /** Die Website liefert die App unter beiden Adressen aus (Frontend: adressen.js WEBSITE_HOSTS). */
    static final Set<String> WEBSITE = Set.of("https://stampit-app.de", "https://www.stampit-app.de");

    private final String kanonisch;
    private final Set<String> erlaubt;

    /** frontendUrl: FRONTEND_URL, eine Adresse oder eine Liste mit Kommas; die erste ist die App. */
    public RueckkehrAdresse(String frontendUrl) {
        String[] liste = (frontendUrl == null ? "" : frontendUrl).split(",");
        String erste = liste[0].strip();
        this.kanonisch = erste.endsWith("/") ? erste.substring(0, erste.length() - 1) : erste;
        Set<String> e = new LinkedHashSet<>(WEBSITE);
        Arrays.stream(liste).map(RueckkehrAdresse::origin).filter(o -> o != null).forEach(e::add);
        this.erlaubt = Set.copyOf(e);
    }

    /** Erste Adresse aus FRONTEND_URL, ohne Schraegstrich am Ende. */
    public String kanonisch() {
        return kanonisch;
    }

    /**
     * Basis der Rueckkehr-Adresse fuer einen Aufruf: seine Origin, wenn sie
     * erlaubt ist. Fehlt die Origin, zaehlt der Referer. Sonst kanonisch().
     */
    public String basis(String origin, String referer) {
        if (origin != null && !origin.isBlank() && !"null".equals(origin.strip())) {
            String o = origin(origin);
            return o != null && erlaubt.contains(o) ? o : kanonisch;
        }
        String r = origin(referer);
        return r != null && erlaubt.contains(r) ? r : kanonisch;
    }

    /**
     * "https://host[:port]" in Kleinbuchstaben, nur http/https, ohne
     * Benutzer, Pfad und Rest. null bei allem, was keine solche Adresse ist.
     */
    static String origin(String adresse) {
        if (adresse == null || adresse.isBlank()) return null;
        URI uri;
        try {
            uri = new URI(adresse.strip());
        } catch (Exception e) {
            return null;
        }
        String schema = uri.getScheme();
        String host = uri.getHost();
        if (schema == null || host == null || uri.getRawUserInfo() != null) return null;
        schema = schema.toLowerCase(Locale.ROOT);
        if (!schema.equals("https") && !schema.equals("http")) return null;
        String o = schema + "://" + host.toLowerCase(Locale.ROOT);
        return uri.getPort() == -1 ? o : o + ":" + uri.getPort();
    }
}
