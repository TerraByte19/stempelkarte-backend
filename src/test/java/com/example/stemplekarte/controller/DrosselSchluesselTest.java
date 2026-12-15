package com.example.stemplekarte.controller;

import com.example.stemplekarte.repository.KontaktanfrageRepository;
import com.example.stemplekarte.repository.TerminanfrageRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.security.LoginAttemptService;
import com.example.stemplekarte.service.FilialZugangService;
import com.example.stemplekarte.service.ShopService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Jede Drossel je Absender zaehlt einen Anschluss, nicht eine Adresse. Vorher
 * reichte ein gewoehnlicher Hausanschluss mit IPv6, um an jeder Grenze
 * vorbeizukommen: er hat 2^64 Adressen, und jede zaehlte fuer sich.
 */
class DrosselSchluesselTest {

    private static MockHttpServletRequest von(String ip) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.addHeader("CF-Connecting-IP", ip);
        return r;
    }

    /** n Anfragen von n Adressen: wie viele kommen durch? */
    private static long durch(int n, String vorne, Function<MockHttpServletRequest, Boolean> anfrage) {
        long ok = 0;
        for (int i = 1; i <= n; i++) if (anfrage.apply(von(vorne + i))) ok++;
        return ok;
    }

    private static void pruefe(int grenze, java.util.function.Supplier<Function<MockHttpServletRequest, Boolean>> neu) {
        assertThat(durch(40, "2001:db8:1:2::", neu.get())).as("ein Hausanschluss").isEqualTo(grenze);
        assertThat(durch(40, "198.51.100.", neu.get())).as("40 IPv4-Anschluesse").isGreaterThan(grenze);
        // Wuerden sie als /64 gezaehlt, teilte sich die ganze IPv4-Welt einen Zaehler.
        assertThat(durch(40, "::ffff:198.51.100.", neu.get())).as("IPv4 in IPv6 verpackt").isGreaterThan(grenze);
    }

    @Test
    void kontaktformular() {
        pruefe(1, () -> {
            var c = new PublicContactController(mock(KontaktanfrageRepository.class));
            var req = new PublicContactController.ContactRequest("A", "Laden", "a@test.invalid", "Hallo", "");
            return http -> c.contact(req, http).getStatusCode().value() == 200;
        });
    }

    @Test
    void terminanfrage() {
        pruefe(3, () -> {
            var c = new TerminController(mock(TerminanfrageRepository.class));
            var req = new TerminController.TerminRequest("A", "Laden", "a@test.invalid", "", "TELEFON",
                    LocalDate.now().plusDays(7).toString(), "10:00", "", "", "de", "");
            return http -> {
                try {
                    return c.anfragen(req, http).getStatusCode().value() == 200;
                } catch (IllegalArgumentException zuOft) {
                    return false;
                }
            };
        });
    }

    @Test
    void adminLogin() {
        pruefe(5, () -> {
            var c = new AdminController(null, null, null, null, mock(JwtService.class), null, null, null, null);
            ReflectionTestUtils.setField(c, "adminSecret", "richtig");
            return http -> c.login(Map.of("password", "geraten"), http).getStatusCode().value() == 401;
        });
    }

    @Test
    void ladenLogin() {
        pruefe(10, () -> {
            ShopService shops = mock(ShopService.class);
            when(shops.login(anyString(), anyString())).thenThrow(new IllegalArgumentException("falsch"));
            var c = new AuthController(shops, new LoginAttemptService(), mock(FilialZugangService.class));
            return http -> {
                try {
                    c.login(new AuthController.LoginRequest("a@test.invalid", "geraten"), http);
                } catch (ZuVieleVersuche e) {
                    return false;
                } catch (IllegalArgumentException falsch) {
                    return true;
                }
                throw new AssertionError("Login darf nicht klappen");
            };
        });
    }

    /**
     * Die uebrigen Drosseln gehen denselben Weg. ClientIp.von, die volle
     * Adresse, ist nur fuer Protokoll und Log da: wer hier eine Datei
     * ergaenzt, prueft bitte, dass sie damit nichts zaehlt.
     */
    @Test
    void volleAdresse_nurFuerProtokollUndLog() throws IOException {
        Path quellen = Path.of("src/main/java");
        try (Stream<Path> dateien = Files.walk(quellen)) {
            List<String> mitVoller = dateien.filter(p -> p.toString().endsWith(".java")).filter(p -> {
                try {
                    return Files.readString(p).contains("ClientIp.von(");
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }).map(p -> p.getFileName().toString()).sorted().toList();
            assertThat(mitVoller).containsExactly(
                    "AdminApiKeyFilter.java", "AdminKettenController.java", "AdminZugangController.java");
        }
    }
}
