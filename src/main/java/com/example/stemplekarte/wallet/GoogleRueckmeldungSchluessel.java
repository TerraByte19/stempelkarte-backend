package com.example.stemplekarte.wallet;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/**
 * Googles Wurzelschluessel fuer die Rueckmeldungen (GoogleRueckmeldungSignatur),
 * von https://pay.google.com/gp/m/issuer/keys. Google erlaubt dort 4 Tage
 * Zwischenspeicher; hier wird nach 12 Stunden neu geholt. Passt kein
 * Schluessel (Google hat gewechselt), darf neuLaden() frueher holen, aber
 * hoechstens alle 5 Minuten - sonst koennte jeder mit falschen Nachrichten
 * unseren Server Google bombardieren lassen.
 */
@Component
public class GoogleRueckmeldungSchluessel {

    private static final Logger log = LoggerFactory.getLogger(GoogleRueckmeldungSchluessel.class);
    static final Duration HALTEN = Duration.ofHours(12);
    static final Duration MINDESTABSTAND = Duration.ofMinutes(5);

    private final String url;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private List<GoogleRueckmeldungSignatur.Schluessel> schluessel = List.of();
    private long geholtUm = Long.MIN_VALUE / 2;   // letztes erfolgreiches Holen
    private long versuchUm = Long.MIN_VALUE / 2;  // letzter Versuch, ob erfolgreich oder nicht

    public GoogleRueckmeldungSchluessel(
            @Value("${stempelkarte.google-rueckmeldung.schluessel-url:https://pay.google.com/gp/m/issuer/keys}") String url) {
        this.url = url;
    }

    /** Die aktuellen Schluessel, bei Bedarf frisch geholt. Leer, wenn Google nicht erreichbar war. */
    public synchronized List<GoogleRueckmeldungSignatur.Schluessel> aktuelle() {
        long jetzt = jetzt();
        if (jetzt - geholtUm > HALTEN.toMillis() && jetzt - versuchUm >= MINDESTABSTAND.toMillis()) holen();
        return schluessel;
    }

    /**
     * Neu holen, weil kein Schluessel passte. true = es wurde geholt (dann
     * lohnt ein zweiter Versuch), false = zu kurz nach dem letzten Holen.
     */
    public synchronized boolean neuLaden() {
        if (jetzt() - versuchUm < MINDESTABSTAND.toMillis()) return false;
        holen();
        return true;
    }

    private void holen() {
        versuchUm = jetzt();
        try {
            List<GoogleRueckmeldungSignatur.Schluessel> neu =
                    GoogleRueckmeldungSignatur.wurzelnAusJson(laden(), mapper);
            if (neu.isEmpty()) {
                log.warn("[GOOGLE-RUECKMELDUNG] keine passenden Schluessel bei Google gefunden");
                return;
            }
            schluessel = neu;
            geholtUm = versuchUm;
        } catch (Exception e) {
            log.warn("[GOOGLE-RUECKMELDUNG] Schluessel nicht geholt: {}", e.getClass().getSimpleName());
        }
        // Fehlgeschlagen: die alten Schluessel (falls vorhanden) gelten weiter,
        // neuer Versuch fruehestens nach MINDESTABSTAND.
    }

    /** Der rohe Inhalt von Googles Schluesselliste. Fuer Tests ueberschreibbar. */
    protected String laden() throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(10)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() != 200) throw new IllegalStateException("HTTP " + r.statusCode());
        return r.body();
    }

    protected long jetzt() {
        return System.currentTimeMillis();
    }
}
