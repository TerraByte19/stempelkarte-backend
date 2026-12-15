package com.example.stemplekarte.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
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

    // ── Login (AuthController, AdminController) ─────────────────────────
    // ip ist hier immer ClientIp.schluessel: bei IPv6 das Netz, nicht die einzelne Adresse.

    static final int MAX_JE_KONTO = 10;
    static final int MAX_JE_IP = 30;
    static final long FENSTER_MS = 10 * 60_000L;

    /**
     * Grenzen einer Login-Art.
     *
     * @param jeAdresse  Versuche je Adresse und Konto im Fenster
     * @param fensterMs  Laenge des Fensters
     * @param unterDruck dasselbe fuer fremde Adressen, waehrend das Konto unter Druck steht
     * @param frei       Fehlversuche je Konto ueber alle Adressen, ab denen gewartet wird
     * @param maxWarteMs laengste Wartezeit zwischen zwei Versuchen
     */
    record Regel(int jeAdresse, long fensterMs, int unterDruck, int frei, long maxWarteMs) {}

    /**
     * Die laengste Wartezeit entspricht dem, was vorher EINE Adresse durfte
     * (Laden 10 je 10 Min, Admin 5 je 15 Min): tausend Adressen zusammen raten
     * jetzt nicht mehr schneller als frueher eine.
     */
    static final Regel LADEN = new Regel(MAX_JE_KONTO, FENSTER_MS, 3, 20, 60_000L);
    static final Regel ADMIN = new Regel(5, 15 * 60_000L, 2, 10, 180_000L);

    /** Gross geschrieben: Konten sind immer klein, ein Filial-Login "admin" ist also etwas anderes. */
    private static final String ADMIN_KONTO = "ADMIN";

    /** So lange ohne Fehlversuch, dann ist der Zaehler eines Kontos weg. */
    static final long RUHE_MS = 60 * 60_000L;
    static final long ERSTE_WARTEZEIT_MS = 2_000L;
    /** Ab so vielen Fehlversuchen am Admin-Login bekommt der Betreiber einen Hinweis. */
    static final int ADMIN_HINWEIS_AB = 20;
    static final int MAX_EINTRAEGE = 20_000;
    /**
     * So lange nach der letzten erfolgreichen Anmeldung gilt eine Adresse noch
     * als bekannt. Die Zahl steht in der Datenschutzerklaerung - nur zusammen aendern.
     */
    static final long BEKANNT_MS = 30 * 24 * 60 * 60_000L;

    private record Fenster(int anzahl, long endet) {}

    /** Fehlversuche auf ein Konto ueber alle Adressen. freiAb: vorher kein Versuch von fremden Adressen. */
    private record Druck(int fehler, long zuletzt, long freiAb) {}

    private final Map<String, Fenster> logins = begrenzt();
    private final Map<String, Druck> druck = begrenzt();
    /** Konto + Adresse, von der das Passwort schon einmal stimmte. Nur im Speicher: Adressen sind Personendaten. */
    private final Map<Bekannt, Long> bekannt = begrenzt();

    /** Wert in der Map: Zeitpunkt der letzten erfolgreichen Anmeldung. */
    private record Bekannt(String netz, String konto) {}

    /**
     * Feste Obergrenze, der am laengsten unbenutzte Eintrag fliegt raus. Ein
     * Konto, das gerade angegriffen wird, wird staendig benutzt und bleibt
     * deshalb - wer es hinausdraengen will, braucht zehntausende Versuche.
     */
    private static <K, V> Map<K, V> begrenzt() {
        return new java.util.LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> aeltester) {
                return size() > MAX_EINTRAEGE;
            }
        };
    }

    /**
     * Login-Versuch anmelden, VOR der Passwort-Pruefung. false = jetzt nicht,
     * wie lange sagt wartenSekunden.
     *
     * <p>Zwei Grenzen je 10 Minuten: je Adresse und Konto, und je Adresse ueber
     * alle Konten. Vorher gab es nur einen Zaehler je IP, und jeder erfolgreiche
     * Login loeschte ihn: wer selbst ein Konto hat, meldete sich nach neun
     * geratenen Passwoertern kurz dort an und riet weiter.
     *
     * <p>Gezaehlt wird sofort, nicht erst nach dem Fehler: sonst kaemen viele
     * gleichzeitige Anfragen alle an der Sperre vorbei.
     *
     * <p>Bewusst keine SPERRE je Konto ueber alle Adressen - damit koennte
     * jeder einen fremden Laden aussperren. Dafuer eine Wartezeit, gegen viele
     * Adressen zusammen: ab LADEN.frei Fehlversuchen liegt zwischen zwei
     * Versuchen auf dasselbe Konto eine Pause, die sich verdoppelt, hoechstens
     * maxWarteMs. Zwei Dinge halten den echten Inhaber drin:
     * <ul>
     *   <li>Eine Adresse, von der das Passwort schon einmal stimmte, wartet
     *       nicht. Ihre eigene Grenze gilt weiter, also taugt auch das
     *       Laden-WLAN nicht zum Raten.</li>
     *   <li>Fremde Adressen haben in dieser Zeit weniger Versuche
     *       (unterDruck). Sonst belegte ein einziger Angreifer jeden freien
     *       Platz und der Inhaber kaeme von unterwegs nie dran.</li>
     * </ul>
     * Wer sehr viele Adressen gleichzeitig einsetzt, kann einen Login von einer
     * NEUEN Adresse weiter verzoegern. Das laesst sich ohne Merkmal vom Geraet
     * nicht unterscheiden.
     *
     * <p>Niemand wartet im Server: die Antwort ist sofort 429 mit Retry-After.
     */
    public boolean versuchBeginnen(String ip, String konto) {
        return versuchBeginnen(ip, konto, System.currentTimeMillis());
    }

    synchronized boolean versuchBeginnen(String ip, String konto, long jetzt) {
        return beginnen(LADEN, ip, sauber(konto), jetzt);
    }

    /** Sekunden bis zum naechsten erlaubten Versuch, mindestens 1. Fuer Retry-After. */
    public synchronized long wartenSekunden(String ip, String konto) {
        return sekunden(wartenMs(LADEN, ip, sauber(konto), System.currentTimeMillis()));
    }

    /** Passwort stimmte: Zaehler dieses Kontos weg, bei der IP nur dieser eine Versuch. */
    public void versuchErfolgreich(String ip, String konto) {
        versuchErfolgreich(ip, konto, System.currentTimeMillis());
    }

    synchronized void versuchErfolgreich(String ip, String konto, long jetzt) {
        erfolgreich(ip, sauber(konto), jetzt);
    }

    /**
     * Neues Passwort: wer das alte kannte, gilt nicht mehr als bekannt. Erst
     * aufrufen, wenn das neue gespeichert ist - sonst macht sich eine Anmeldung
     * mit dem alten gleich wieder bekannt.
     */
    public synchronized void passwortGeaendert(String konto) {
        String k = sauber(konto);
        bekannt.keySet().removeIf(b -> b.konto().equals(k));
    }

    /**
     * Abgelaufenes regelmaessig wegwerfen. Gueltig ist es schon vorher nicht
     * mehr, aber Adressen sind Personendaten und sollen nicht liegen bleiben,
     * bis zufaellig wieder jemand danach fragt. Hoechstens ein paar zehntausend
     * Eintraege im Speicher: der Login wartet darauf nur Millisekunden.
     */
    @Scheduled(fixedDelay = 15 * 60_000, initialDelay = 15 * 60_000)
    public void aufraeumen() {
        aufraeumen(System.currentTimeMillis());
    }

    synchronized void aufraeumen(long jetzt) {
        logins.values().removeIf(f -> jetzt >= f.endet());
        druck.values().removeIf(d -> jetzt - d.zuletzt() >= RUHE_MS);
        bekannt.values().removeIf(seit -> jetzt - seit >= BEKANNT_MS);
        // "Konto loeschen": Sperre vorbei, oder eine Stunde nach dem ersten Fehler keine zehn erreicht.
        byIp.values().removeIf(a -> a.blockedUntil() > 0
                ? jetzt >= a.blockedUntil() : jetzt - a.firstAttempt() >= RUHE_MS);
    }

    // Admin-Login: ein Konto, eigene Regel, keine gemeinsame Grenze mit den Laeden.

    /** 0 = Passwort pruefen, sonst so viele Sekunden warten. */
    public long adminVersuchBeginnen(String ip) {
        return adminVersuchBeginnen(ip, System.currentTimeMillis());
    }

    synchronized long adminVersuchBeginnen(String ip, long jetzt) {
        if (beginnen(ADMIN, ip, ADMIN_KONTO, jetzt)) return 0;
        return sekunden(wartenMs(ADMIN, ip, ADMIN_KONTO, jetzt));
    }

    public synchronized void adminErfolgreich(String ip) {
        erfolgreich(ip, ADMIN_KONTO, System.currentTimeMillis());
    }

    /** Wie viele Versuche diese Adresse noch hat. */
    public synchronized int adminVersucheUebrig(String ip) {
        long jetzt = System.currentTimeMillis();
        return Math.max(0, erlaubt(ADMIN, ip, ADMIN_KONTO, jetzt)
                - anzahl(kontoSchluessel(ip, ADMIN_KONTO), jetzt));
    }

    /** Fehlversuche am Admin-Login ueber alle Adressen, seit es zuletzt eine Stunde ruhig war. */
    public synchronized int adminFehlversuche() {
        Druck d = druckAuf(ADMIN_KONTO, System.currentTimeMillis());
        return d == null ? 0 : d.fehler();
    }

    /** Auffaellig viele Fehlversuche am Admin-Login? */
    public boolean adminAuffaellig() {
        return adminFehlversuche() >= ADMIN_HINWEIS_AB;
    }

    /** "45 Sekunden", "1 Minute", "12 Minuten" - fuer die Meldung am Login. */
    public static String dauerText(long sekunden) {
        if (sekunden < 60) return sekunden == 1 ? "1 Sekunde" : sekunden + " Sekunden";
        long min = (sekunden + 59) / 60;
        return min == 1 ? "1 Minute" : min + " Minuten";
    }

    private boolean beginnen(Regel r, String netz, String konto, long jetzt) {
        if (wartenMs(r, netz, konto, jetzt) > 0) return false;
        zaehle(kontoSchluessel(netz, konto), r.jeAdresse(), r.fensterMs(), netz, jetzt);
        if (r == LADEN) zaehle(ipSchluessel(netz), MAX_JE_IP, r.fensterMs(), netz, jetzt);

        Druck d = druckAuf(konto, jetzt);
        int fehler = d == null ? 1 : d.fehler() + 1;
        druck.put(konto, new Druck(fehler, jetzt, fehler < r.frei() ? 0 : jetzt + pause(r, fehler)));
        if (fehler == r.frei()) {
            log.warn("Login-Schutz: {} Fehlversuche auf ein {}-Konto ueber alle Adressen, ab jetzt mit Wartezeit",
                    fehler, r == ADMIN ? "Admin" : "Laden");
        }
        return true;
    }

    /** 2, 4, 8 ... Sekunden, hoechstens maxWarteMs. */
    private static long pause(Regel r, int fehler) {
        return Math.min(r.maxWarteMs(), ERSTE_WARTEZEIT_MS << Math.min(20, fehler - r.frei()));
    }

    /** 0 = Versuch erlaubt. Zaehlt nichts. */
    private long wartenMs(Regel r, String netz, String konto, long jetzt) {
        long warten = 0;
        String k = kontoSchluessel(netz, konto);
        if (anzahl(k, jetzt) >= erlaubt(r, netz, konto, jetzt)) warten = logins.get(k).endet() - jetzt;
        String i = ipSchluessel(netz);
        if (r == LADEN && anzahl(i, jetzt) >= MAX_JE_IP) warten = Math.max(warten, logins.get(i).endet() - jetzt);
        if (wartetMit(r, netz, konto, jetzt)) warten = Math.max(warten, druckAuf(konto, jetzt).freiAb() - jetzt);
        return warten;
    }

    private int erlaubt(Regel r, String netz, String konto, long jetzt) {
        return wartetMit(r, netz, konto, jetzt) ? r.unterDruck() : r.jeAdresse();
    }

    /** Konto unter Druck, und diese Adresse ist ihm fremd. */
    private boolean wartetMit(Regel r, String netz, String konto, long jetzt) {
        Druck d = druckAuf(konto, jetzt);
        return d != null && d.fehler() >= r.frei() && !istBekannt(netz, konto, jetzt);
    }

    private boolean istBekannt(String netz, String konto, long jetzt) {
        Long seit = bekannt.get(new Bekannt(netz, konto));
        return seit != null && jetzt - seit < BEKANNT_MS;
    }

    private Druck druckAuf(String konto, long jetzt) {
        Druck d = druck.get(konto);
        if (d != null && jetzt - d.zuletzt() >= RUHE_MS) {
            druck.remove(konto);
            return null;
        }
        return d;
    }

    /**
     * Der Versuch war keiner von denen, die zaehlen. Die uebrigen Fehlversuche
     * auf das Konto bleiben stehen: meldet sich der Inhaber mitten im Angriff
     * an, finge der Angreifer sonst wieder bei null an.
     */
    private void erfolgreich(String netz, String konto, long jetzt) {
        String k = kontoSchluessel(netz, konto);
        logins.remove(k);
        bekannt.put(new Bekannt(netz, konto), jetzt);
        logins.computeIfPresent(ipSchluessel(netz),
                (key, f) -> f.anzahl() <= 1 ? null : new Fenster(f.anzahl() - 1, f.endet()));
        Druck d = druckAuf(konto, jetzt);
        if (d == null) return;
        if (d.fehler() <= 1) druck.remove(konto);
        else druck.put(konto, new Druck(d.fehler() - 1, d.zuletzt(), 0));
    }

    private int anzahl(String schluessel, long jetzt) {
        Fenster f = logins.get(schluessel);
        return f == null || jetzt >= f.endet() ? 0 : f.anzahl();
    }

    private void zaehle(String schluessel, int max, long fensterMs, String netz, long jetzt) {
        int n = anzahl(schluessel, jetzt) + 1;
        logins.put(schluessel, new Fenster(n, n == 1 ? jetzt + fensterMs : logins.get(schluessel).endet()));
        if (n == max) {
            log.warn("Login-Brute-Force-Schutz: IP {} hat {} Versuche in {} Min verbraucht",
                    netz, max, fensterMs / 60_000);
        }
    }

    private static long sekunden(long ms) {
        return Math.max(1, (ms + 999) / 1000);
    }

    /** Nur fuer Tests. */
    synchronized int eintraege() { return Math.max(logins.size(), Math.max(druck.size(), bekannt.size())); }

    /** Nur fuer Tests: alles, was gerade im Speicher liegt. */
    synchronized int alleEintraege() { return logins.size() + druck.size() + bekannt.size() + byIp.size(); }

    private static String ipSchluessel(String netz) {
        return "ip|" + netz;
    }

    private static String kontoSchluessel(String netz, String konto) {
        return "konto|" + netz + "|" + konto;
    }

    /** trim wie ShopService.login: sonst waere "a@x.de" plus Steuerzeichen ein neuer Zaehler fuers selbe Konto. */
    private static String sauber(String konto) {
        return konto == null ? "" : konto.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
