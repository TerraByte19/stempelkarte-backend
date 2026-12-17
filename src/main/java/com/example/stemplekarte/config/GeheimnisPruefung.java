package com.example.stemplekarte.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Live startet der Server nicht mit den eingebauten Geheimnissen aus
 * application.yml. Die stehen im Quelltext: wer JWT_SECRET kennt, stellt sich
 * selbst einen Login fuer jeden Laden und fuer den Admin aus. Fehlt die
 * Variable bei Render, faellt das sonst niemandem auf, weil alles laeuft.
 *
 * Nur im Profil prod, lokal und in Tests bleiben die Standardwerte. Der Wert
 * steht nie in der Meldung, nur der Name der Variable.
 */
@Component
@Profile("prod")
public class GeheimnisPruefung {

    static final String JWT_STANDARD = "stempelkarte-super-secret-key-mindestens-32-zeichen-lang";
    static final String ADMIN_STANDARD = "admin-geheim-nur-lokal";

    public GeheimnisPruefung(@Value("${stempelkarte.jwt-secret:}") String jwtSecret,
                             @Value("${stempelkarte.admin-secret:}") String adminSecret) {
        pruefe("JWT_SECRET", jwtSecret, JWT_STANDARD);
        pruefe("ADMIN_SECRET", adminSecret, ADMIN_STANDARD);
    }

    private static void pruefe(String variable, String wert, String standard) {
        if (wert == null || wert.isBlank() || wert.trim().equals(standard)) {
            throw new IllegalStateException(variable + " ist nicht gesetzt oder steht auf dem Standardwert. "
                    + "Bitte bei Render einen eigenen Wert eintragen.");
        }
    }
}
