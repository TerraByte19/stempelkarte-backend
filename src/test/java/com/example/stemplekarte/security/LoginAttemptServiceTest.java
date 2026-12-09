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
}
