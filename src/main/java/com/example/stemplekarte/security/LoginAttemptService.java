package com.example.stemplekarte.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Schützt den Login vor Brute-Force-Angriffen (automatisiertes Durchprobieren
 * von Passwörtern). Zählt fehlgeschlagene Login-Versuche pro IP-Adresse und
 * sperrt eine IP nach zu vielen Fehlversuchen für eine bestimmte Zeit.
 *
 * - Nach MAX_ATTEMPTS Fehlversuchen → IP für BLOCK_MS gesperrt.
 * - Ein erfolgreicher Login setzt den Zähler für die IP zurück.
 *   (Gilt so nur noch fuer "Konto loeschen". Der Login selbst nutzt
 *   versuchBeginnen/versuchErfolgreich weiter unten.)
 * - Der Zähler liegt im Arbeitsspeicher; bei Server-Neustart (Render-Deploy)
 *   wird er zurückgesetzt (unkritisch).
 */
@Component
public class LoginAttemptService {

    private static final Logger log = LoggerFactory.getLogger(LoginAttemptService.class);

    private static final int MAX_ATTEMPTS = 10;          // erlaubte Fehlversuche
    private static final long BLOCK_MS = 10 * 60_000L;   // Sperrdauer: 10 Minuten

    private record Attempts(int count, long firstAttempt, long blockedUntil) {}

    private final Map<String, Attempts> byIp = new ConcurrentHashMap<>();

    /**
     * Prüft, ob eine IP aktuell gesperrt ist. Sollte VOR dem Login-Versuch
     * aufgerufen werden.
     */
    public boolean isBlocked(String ip) {
        Attempts a = byIp.get(ip);
        if (a == null) return false;
        if (a.blockedUntil() > System.currentTimeMillis()) {
            return true;
        }
        // Sperre abgelaufen → Eintrag aufräumen
        if (a.blockedUntil() > 0) {
            byIp.remove(ip);
        }
        return false;
    }

    /** Nach einem fehlgeschlagenen Login aufrufen. */
    public synchronized void loginFailed(String ip) {
        long now = System.currentTimeMillis();
        Attempts a = byIp.get(ip);

        if (a == null || a.blockedUntil() > 0) {
            // Neuer Zähler (oder nach abgelaufener Sperre neu starten)
            byIp.put(ip, new Attempts(1, now, 0));
            return;
        }

        int newCount = a.count() + 1;
        if (newCount >= MAX_ATTEMPTS) {
            // Limit erreicht → IP sperren
            byIp.put(ip, new Attempts(newCount, a.firstAttempt(), now + BLOCK_MS));
            log.warn("Login-Brute-Force-Schutz: IP {} nach {} Fehlversuchen für {} Min gesperrt",
                    ip, newCount, BLOCK_MS / 60_000);
        } else {
            byIp.put(ip, new Attempts(newCount, a.firstAttempt(), 0));
        }
    }

    /** Nach einem erfolgreichen Login aufrufen — setzt den Zähler zurück. */
    public void loginSucceeded(String ip) {
        byIp.remove(ip);
    }

    // ── Login (AuthController) ──────────────────────────────────────────

    static final int MAX_JE_KONTO = 10;
    static final int MAX_JE_IP = 30;
    static final long FENSTER_MS = 10 * 60_000L;
    private static final int AUFRAEUMEN_AB = 5000;

    private record Fenster(int anzahl, long beginn) {}

    private final Map<String, Fenster> logins = new java.util.HashMap<>();

    /**
     * Login-Versuch anmelden, VOR der Passwort-Pruefung. false = gesperrt.
     *
     * <p>Zwei Grenzen je 10 Minuten: je IP und Konto, und je IP ueber alle
     * Konten. Vorher gab es nur einen Zaehler je IP, und jeder erfolgreiche
     * Login loeschte ihn: wer selbst ein Konto hat, meldete sich nach neun
     * geratenen Passwoertern kurz dort an und riet weiter.
     *
     * <p>Gezaehlt wird sofort, nicht erst nach dem Fehler: sonst kaemen viele
     * gleichzeitige Anfragen alle an der Sperre vorbei.
     *
     * <p>Bewusst keine Grenze je Konto ueber alle IPs - damit koennte jeder
     * einen fremden Laden aussperren.
     */
    public boolean versuchBeginnen(String ip, String konto) {
        return versuchBeginnen(ip, konto, System.currentTimeMillis());
    }

    synchronized boolean versuchBeginnen(String ip, String konto, long jetzt) {
        if (logins.size() > AUFRAEUMEN_AB) {
            logins.values().removeIf(f -> jetzt - f.beginn() >= FENSTER_MS);
        }
        String k = kontoSchluessel(ip, konto);
        String i = ipSchluessel(ip);
        if (anzahl(k, jetzt) >= MAX_JE_KONTO || anzahl(i, jetzt) >= MAX_JE_IP) return false;
        zaehle(k, MAX_JE_KONTO, ip, jetzt);
        zaehle(i, MAX_JE_IP, ip, jetzt);
        return true;
    }

    /** Passwort stimmte: Zaehler dieses Kontos weg, bei der IP nur dieser eine Versuch. */
    public synchronized void versuchErfolgreich(String ip, String konto) {
        logins.remove(kontoSchluessel(ip, konto));
        logins.computeIfPresent(ipSchluessel(ip),
                (key, f) -> f.anzahl() <= 1 ? null : new Fenster(f.anzahl() - 1, f.beginn()));
    }

    private int anzahl(String schluessel, long jetzt) {
        Fenster f = logins.get(schluessel);
        return f == null || jetzt - f.beginn() >= FENSTER_MS ? 0 : f.anzahl();
    }

    private void zaehle(String schluessel, int max, String ip, long jetzt) {
        int n = anzahl(schluessel, jetzt) + 1;
        logins.put(schluessel, new Fenster(n, n == 1 ? jetzt : logins.get(schluessel).beginn()));
        if (n == max) {
            log.warn("Login-Brute-Force-Schutz: IP {} hat {} Versuche in {} Min verbraucht",
                    ip, max, FENSTER_MS / 60_000);
        }
    }

    private static String ipSchluessel(String ip) {
        return "ip|" + ip;
    }

    /** trim wie ShopService.login: sonst waere "a@x.de" plus Steuerzeichen ein neuer Zaehler fuers selbe Konto. */
    private static String kontoSchluessel(String ip, String konto) {
        return "konto|" + ip + "|" + (konto == null ? "" : konto.trim().toLowerCase(java.util.Locale.ROOT));
    }
}
