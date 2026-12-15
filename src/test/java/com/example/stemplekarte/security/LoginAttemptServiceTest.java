package com.example.stemplekarte.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests für den Login-Brute-Force-Schutz.
 * Prüft: Sperre nach 10 Fehlversuchen, Reset bei Erfolg, IP-Trennung.
 */
class LoginAttemptServiceTest {

    @Test
    void neueIp_istNichtGesperrt() {
        LoginAttemptService service = new LoginAttemptService();
        assertThat(service.isBlocked("1.2.3.4")).isFalse();
    }

    @Test
    void wenigeFehlversuche_sperrenNicht() {
        LoginAttemptService service = new LoginAttemptService();
        String ip = "1.2.3.4";
        // 9 Fehlversuche — noch unter dem Limit von 10
        for (int i = 0; i < 9; i++) {
            service.loginFailed(ip);
        }
        assertThat(service.isBlocked(ip)).isFalse();
    }

    @Test
    void zehnFehlversuche_sperrenDieIp() {
        LoginAttemptService service = new LoginAttemptService();
        String ip = "1.2.3.4";
        // 10 Fehlversuche — Limit erreicht
        for (int i = 0; i < 10; i++) {
            service.loginFailed(ip);
        }
        assertThat(service.isBlocked(ip)).isTrue();
    }

    @Test
    void erfolgreicherLogin_setztZaehlerZurueck() {
        LoginAttemptService service = new LoginAttemptService();
        String ip = "1.2.3.4";
        // 9 Fehlversuche, dann Erfolg
        for (int i = 0; i < 9; i++) {
            service.loginFailed(ip);
        }
        service.loginSucceeded(ip);
        // Nach Reset darf man wieder 9 Fehlversuche machen, ohne gesperrt zu sein
        for (int i = 0; i < 9; i++) {
            service.loginFailed(ip);
        }
        assertThat(service.isBlocked(ip)).isFalse();
    }

    @Test
    void verschiedeneIps_sindUnabhaengig() {
        LoginAttemptService service = new LoginAttemptService();
        String angreifer = "9.9.9.9";
        String echterNutzer = "1.1.1.1";

        // Angreifer-IP wird gesperrt
        for (int i = 0; i < 10; i++) {
            service.loginFailed(angreifer);
        }

        // Die IP des echten Nutzers ist davon NICHT betroffen
        assertThat(service.isBlocked(angreifer)).isTrue();
        assertThat(service.isBlocked(echterNutzer)).isFalse();
    }

    // ── Login: versuchBeginnen / versuchErfolgreich ─────────────────────

    private static final long T0 = 1_000_000L;

    private static int erlaubt(LoginAttemptService s, String ip, String konto, int versuche, long jetzt) {
        int n = 0;
        for (int i = 0; i < versuche; i++) if (s.versuchBeginnen(ip, konto, jetzt)) n++;
        return n;
    }

    /** Vorher: neunmal raten, einmal ins eigene Konto, Zaehler auf null, weiter raten. */
    @Test
    void eigenesKonto_setztDenZaehlerDesOpfersNichtZurueck() {
        LoginAttemptService s = new LoginAttemptService();
        int geraten = 0;
        for (int runde = 0; runde < 5; runde++) {
            geraten += erlaubt(s, "9.9.9.9", "opfer@x.de", 9, T0);
            if (s.versuchBeginnen("9.9.9.9", "ich@x.de", T0)) s.versuchErfolgreich("9.9.9.9", "ich@x.de");
        }
        assertThat(geraten).isEqualTo(LoginAttemptService.MAX_JE_KONTO);
        // Andere Schreibweise ist dasselbe Konto.
        assertThat(s.versuchBeginnen("9.9.9.9", " Opfer@X.de ", T0)).isFalse();
        assertThat(s.versuchBeginnen("9.9.9.9", "opfer@x.de\u0001", T0)).isFalse();
    }

    @Test
    void vieleKonten_vonEinerIp_sindBegrenzt() {
        LoginAttemptService s = new LoginAttemptService();
        int geraten = 0;
        for (int i = 0; i < 100; i++) geraten += erlaubt(s, "9.9.9.9", "laden" + i + "@x.de", 1, T0);
        assertThat(geraten).isEqualTo(LoginAttemptService.MAX_JE_IP);
        assertThat(s.versuchBeginnen("1.1.1.1", "laden1@x.de", T0)).isTrue();
    }

    @Test
    void nachZehnMinuten_gehtEsWieder_undErfolgZaehltNicht() {
        LoginAttemptService s = new LoginAttemptService();
        assertThat(erlaubt(s, "1.1.1.1", "a@x.de", 20, T0)).isEqualTo(10);
        assertThat(s.versuchBeginnen("1.1.1.1", "a@x.de", T0 + LoginAttemptService.FENSTER_MS - 1)).isFalse();
        assertThat(s.versuchBeginnen("1.1.1.1", "a@x.de", T0 + LoginAttemptService.FENSTER_MS)).isTrue();
        // Viele richtige Logins aus einem Laden-WLAN sperren niemanden.
        for (int i = 0; i < 100; i++) {
            assertThat(s.versuchBeginnen("2.2.2.2", "b@x.de", T0)).isTrue();
            s.versuchErfolgreich("2.2.2.2", "b@x.de");
        }
    }

    // ── Viele Adressen, ein Konto ───────────────────────────────────────

    private static final long MIN = 60_000L;

    /** Jede Adresse probiert einmal, sekuendlich eine neue. Ergebnis: geprueft wurden so viele. */
    private static int verteilt(LoginAttemptService s, String konto, int adressen, long ab) {
        int n = 0;
        for (int i = 0; i < adressen; i++) {
            if (s.versuchBeginnen("10." + i / 250 + "." + i % 250 + ".1", konto, ab + i * 1000L)) n++;
        }
        return n;
    }

    /** Vorher: 3600 Adressen = 3600 geratene Passwoerter in einer Stunde. */
    @Test
    void vieleAdressen_ratenZusammenKaumSchnellerAlsEine() {
        int geprueft = verteilt(new LoginAttemptService(), "opfer@x.de", 3600, T0);
        assertThat(geprueft).isBetween(LoginAttemptService.LADEN.frei(), 90);
    }

    @Test
    void wartezeit_verdoppeltSich_bisZumDeckel() {
        LoginAttemptService s = new LoginAttemptService();
        int frei = LoginAttemptService.ADMIN.frei();
        for (int i = 0; i < frei; i++) assertThat(s.adminVersuchBeginnen("10.0.0." + i, T0)).isZero();
        long jetzt = T0;
        for (long erwartet : new long[]{2, 4, 8, 16, 32, 64, 128, 180, 180}) {
            assertThat(s.adminVersuchBeginnen("fremd-" + erwartet + "-" + jetzt, jetzt)).isEqualTo(erwartet);
            jetzt += erwartet * 1000;
            assertThat(s.adminVersuchBeginnen("neu-" + jetzt, jetzt)).isZero();
        }
        // Nach einer Stunde Ruhe faengt alles von vorn an.
        jetzt += LoginAttemptService.RUHE_MS;
        for (int i = 0; i < frei; i++) assertThat(s.adminVersuchBeginnen("10.1.0." + i, jetzt)).isZero();
    }

    /** Der Inhaber meldet sich mitten im Angriff an, wie sonst auch. */
    @Test
    void bekannteAdresse_wartetNicht_aberIhreEigeneGrenzeGilt() {
        LoginAttemptService s = new LoginAttemptService();
        assertThat(s.versuchBeginnen("203.0.113.8", "opfer@x.de", T0)).isTrue();
        s.versuchErfolgreich("203.0.113.8", "opfer@x.de", T0);
        verteilt(s, "opfer@x.de", 300, T0);
        long jetzt = T0 + 300_000L;
        assertThat(s.versuchBeginnen("198.51.100.1", "opfer@x.de", jetzt)).as("fremd").isFalse();
        assertThat(s.versuchBeginnen("203.0.113.8", "opfer@x.de", jetzt)).as("bekannt").isTrue();
        s.versuchErfolgreich("203.0.113.8", "opfer@x.de", jetzt);
        // Geraten wird auch aus dem Laden-WLAN hoechstens zehnmal.
        assertThat(erlaubt(s, "203.0.113.8", "opfer@x.de", 50, jetzt)).isEqualTo(LoginAttemptService.MAX_JE_KONTO);
    }

    /** Bekannt ist eine Adresse nur fuer das Konto, dessen Passwort stimmte. */
    @Test
    void eigenesKonto_machtDieAdresseBeimOpferNichtBekannt() {
        LoginAttemptService s = new LoginAttemptService();
        verteilt(s, "opfer@x.de", 300, T0);
        long jetzt = T0 + 300_000L;
        assertThat(s.versuchBeginnen("9.9.9.9", "ich@x.de", jetzt)).isTrue();
        s.versuchErfolgreich("9.9.9.9", "ich@x.de", jetzt);
        assertThat(s.versuchBeginnen("9.9.9.9", "opfer@x.de", jetzt)).isFalse();
    }

    /**
     * Einer allein darf das Konto nicht zuhalten. Er versucht es jede Sekunde
     * und ist immer vor dem Inhaber dran, der von einer neuen Adresse kommt.
     * Gemessen ab verschiedenen Zeitpunkten, die laengste Wartezeit zaehlt.
     */
    @Test
    void einAngreifer_haeltDasKontoNichtZu() {
        long laengste = 0;
        for (long start = 60 * MIN; start <= 72 * MIN; start += 20_000) {
            LoginAttemptService s = new LoginAttemptService();
            long jetzt = T0;
            for (; jetzt < T0 + start; jetzt += 1000) s.versuchBeginnen("9.9.9.9", "opfer@x.de", jetzt);
            // Mit Ende: ohne unterDruck kaeme der Inhaber nie dran.
            while (jetzt - T0 - start <= 30 * MIN) {
                s.versuchBeginnen("9.9.9.9", "opfer@x.de", jetzt);
                if (s.versuchBeginnen("203.0.113.8", "opfer@x.de", jetzt)) break;
                jetzt += 1000;
            }
            laengste = Math.max(laengste, jetzt - T0 - start);
        }
        assertThat(laengste).isLessThanOrEqualTo(4 * MIN);
    }

    @Test
    void anderesKonto_undAdmin_bleibenUnberuehrt() {
        LoginAttemptService s = new LoginAttemptService();
        verteilt(s, "opfer@x.de", 300, T0);
        assertThat(s.versuchBeginnen("198.51.100.1", "anderer@x.de", T0 + 300_000L)).isTrue();
        verteilt(s, "admin", 300, T0);
        assertThat(s.adminVersuchBeginnen("198.51.100.1", T0 + 300_000L)).as("Filial-Login namens admin").isZero();
    }

    /** Ein Hausanschluss hat 2^64 IPv6-Adressen, zaehlt aber als einer. */
    @Test
    void ipv6_zaehltDasNetz() {
        LoginAttemptService s = new LoginAttemptService();
        int geraten = 0;
        for (int i = 1; i <= 100; i++) {
            geraten += erlaubt(s, "2001:db8:1:2::" + Integer.toHexString(i), "opfer@x.de", 1, T0);
        }
        assertThat(geraten).isEqualTo(LoginAttemptService.MAX_JE_KONTO);
        assertThat(s.versuchBeginnen("2001:db8:1:3::1", "opfer@x.de", T0)).isTrue();
    }

    @Test
    void speicher_istBegrenzt_undDerAngegriffeneBleibtGezaehlt() {
        LoginAttemptService s = new LoginAttemptService();
        for (int i = 0; i < 2 * LoginAttemptService.MAX_EINTRAEGE; i++) {
            if (i % 1000 == 0) s.versuchBeginnen("a" + i, "opfer@x.de", T0);
            s.versuchBeginnen("b" + i, "muell" + i + "@x.de", T0);
            s.versuchErfolgreich("b" + i, "muell" + i + "@x.de", T0);
        }
        assertThat(s.eintraege()).isLessThanOrEqualTo(LoginAttemptService.MAX_EINTRAEGE);
        assertThat(s.versuchBeginnen("neu", "opfer@x.de", T0)).isFalse();
    }

    @Test
    void dauerText() {
        assertThat(LoginAttemptService.dauerText(1)).isEqualTo("1 Sekunde");
        assertThat(LoginAttemptService.dauerText(59)).isEqualTo("59 Sekunden");
        assertThat(LoginAttemptService.dauerText(60)).isEqualTo("1 Minute");
        assertThat(LoginAttemptService.dauerText(61)).isEqualTo("2 Minuten");
    }
}
