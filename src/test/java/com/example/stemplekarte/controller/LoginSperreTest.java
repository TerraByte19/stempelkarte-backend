package com.example.stemplekarte.controller;

import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.security.LoginAttemptService;
import com.example.stemplekarte.service.FilialZugangService;
import com.example.stemplekarte.service.ShopService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Sperre gegen Passwort-Raten. Vorher zaehlte die erste Adresse aus
 * X-Forwarded-For, die der Aufrufer selbst schreibt: mit einer erfundenen
 * Adresse je Versuch griff die Sperre nie - beim Laden und beim Admin.
 */
class LoginSperreTest {

    /** Anfrage von derselben echten Adresse, vorne jedes Mal eine andere erfundene. */
    private static MockHttpServletRequest angreifer(int i, boolean cloudflare) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr("10.0.0.1");
        r.addHeader("X-Forwarded-For", "198.51.100." + i + ", 203.0.113.7");
        r.addHeader("X-Real-IP", "198.51.100." + i);
        if (cloudflare) r.addHeader("CF-Connecting-IP", "203.0.113.7");
        return r;
    }

    private static void ladenLogin(boolean cloudflare) {
        ShopService shops = mock(ShopService.class);
        when(shops.login(anyString(), anyString())).thenThrow(new IllegalArgumentException("falsch"));
        AuthController c = new AuthController(shops, new LoginAttemptService(), mock(FilialZugangService.class));
        var req = new AuthController.LoginRequest("a@test.de", "geraten");
        for (int i = 1; i <= 10; i++) {
            int n = i;
            assertThatThrownBy(() -> c.login(req, angreifer(n, cloudflare)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> c.login(req, angreifer(11, cloudflare)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(429));
        // Jemand anderes kommt weiter bis zur Passwort-Pruefung.
        MockHttpServletRequest anderer = new MockHttpServletRequest();
        anderer.addHeader("CF-Connecting-IP", "203.0.113.8");
        assertThatThrownBy(() -> c.login(req, anderer)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void laden_erfundeneAdressenUmgehenDieSperreNicht() {
        ladenLogin(true);
        ladenLogin(false);
    }

    @Test
    void admin_erfundeneAdressenUmgehenDieSperreNicht() {
        JwtService jwt = mock(JwtService.class);
        when(jwt.generateAdminToken()).thenReturn("ADMIN");
        AdminController c = new AdminController(null, null, null, null, jwt, null, null, null, null, null);
        ReflectionTestUtils.setField(c, "adminSecret", "richtig");
        for (int i = 1; i <= 5; i++) {
            assertThat(c.login(Map.of("password", "geraten"), angreifer(i, true)).getStatusCode().value())
                    .isEqualTo(401);
        }
        assertThat(c.login(Map.of("password", "geraten"), angreifer(6, true)).getStatusCode().value()).isEqualTo(429);

        MockHttpServletRequest betreiber = new MockHttpServletRequest();
        betreiber.addHeader("CF-Connecting-IP", "203.0.113.8");
        assertThat(c.login(Map.of("password", "richtig"), betreiber).getBody()).containsEntry("token", "ADMIN");
    }
}
