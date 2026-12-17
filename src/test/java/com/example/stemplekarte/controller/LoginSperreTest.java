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
        AdminController c = new AdminController(null, null, null, null, jwt, null, null, null, null);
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

    // ── Viele echte Adressen ────────────────────────────────────────────

    private static MockHttpServletRequest von(String ip) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.addHeader("CF-Connecting-IP", ip);
        return r;
    }

    private static AdminController admin(com.example.stemplekarte.service.BetreiberHinweisService hinweise) {
        JwtService jwt = mock(JwtService.class);
        when(jwt.generateAdminToken()).thenReturn("ADMIN");
        AdminController c = new AdminController(null, null, null, null, jwt, null, null, null, null);
        ReflectionTestUtils.setField(c, "adminSecret", "richtig");
        ReflectionTestUtils.setField(c, "hinweise", hinweise);
        return c;
    }

    @Test
    void admin_vieleAdressen_429MitWartezeit_bekannteAdresseKommtDurch() {
        AdminController c = admin(null);
        assertThat(c.login(Map.of("password", "richtig"), von("203.0.113.8")).getStatusCode().value()).isEqualTo(200);
        for (int i = 1; i <= 10; i++) c.login(Map.of("password", "geraten"), von("198.51.100." + i));

        var abgewiesen = c.login(Map.of("password", "richtig"), von("198.51.100.99"));
        assertThat(abgewiesen.getStatusCode().value()).isEqualTo(429);
        assertThat(abgewiesen.getHeaders().getFirst("Retry-After")).isIn("1", "2");
        assertThat(abgewiesen.getBody()).containsKey("wartenSekunden").doesNotContainKey("token");

        assertThat(c.login(Map.of("password", "richtig"), von("203.0.113.8")).getBody()).containsEntry("token", "ADMIN");
    }

    @Test
    void admin_ohneOderMitAehnlichemPasswort_401() {
        AdminController c = admin(null);
        assertThat(c.login(Map.of(), von("203.0.113.8")).getStatusCode().value()).isEqualTo(401);
        var fast = c.login(Map.of("password", "richtig "), von("203.0.113.8"));
        assertThat(fast.getStatusCode().value()).isEqualTo(401);
        assertThat(fast.getBody()).containsEntry("error", "Falsches Passwort. Noch 3 Versuche.");
    }

    /** Auch wenn der Hinweis scheitert, bleibt es bei der normalen Antwort. */
    @Test
    void admin_hinweisErstBeiAuffaelligVielen() {
        var hinweise = mock(com.example.stemplekarte.service.BetreiberHinweisService.class);
        org.mockito.Mockito.doThrow(new IllegalStateException("Pool voll")).when(hinweise)
                .meldenHoechstensTaeglich(anyString(), anyString(), anyString());
        AdminController c = admin(hinweise);
        LoginAttemptService zaehler = mock(LoginAttemptService.class);
        ReflectionTestUtils.setField(c, "versuche", zaehler);

        c.login(Map.of("password", "geraten"), von("198.51.100.1"));
        org.mockito.Mockito.verifyNoInteractions(hinweise);

        when(zaehler.adminAuffaellig()).thenReturn(true);
        when(zaehler.adminFehlversuche()).thenReturn(20);
        assertThat(c.login(Map.of("password", "geraten"), von("198.51.100.1")).getStatusCode().value()).isEqualTo(401);
        org.mockito.Mockito.verify(hinweise).meldenHoechstensTaeglich(org.mockito.ArgumentMatchers.eq("LOGIN"),
                anyString(), org.mockito.ArgumentMatchers.contains("20 falsche Passwörter"));
    }

    /** Durch den echten Handler: Kopfzeile und JSON, wie das Frontend sie sieht. Laden und Filiale gehen denselben Weg. */
    @Test
    void ladenUndFiliale_vieleAdressen_429MitRetryAfter() throws Exception {
        for (String konto : new String[]{"a@test.de", "kette-mitte"}) {
            ShopService shops = mock(ShopService.class);
            when(shops.login(anyString(), anyString())).thenThrow(new IllegalArgumentException("falsch"));
            FilialZugangService filialen = mock(FilialZugangService.class);
            when(filialen.login(anyString(), anyString())).thenThrow(new IllegalArgumentException("falsch"));
            var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
                    .standaloneSetup(new AuthController(shops, new LoginAttemptService(), filialen))
                    .setControllerAdvice(new GlobalExceptionHandler()).build();
            org.springframework.mock.web.MockHttpServletResponse r = null;
            for (int i = 1; i <= 21; i++) {
                r = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/auth/login")
                        .header("CF-Connecting-IP", "198.51.100." + i).contentType("application/json")
                        .content("{\"email\":\"" + konto + "\",\"password\":\"geraten\"}")).andReturn().getResponse();
                if (i <= 20) assertThat(r.getStatus()).as(konto + " " + i).isNotEqualTo(429);
            }
            assertThat(r.getStatus()).as(konto).isEqualTo(429);
            assertThat(r.getHeader("Retry-After")).isIn("1", "2");
            assertThat(r.getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                    .contains("\"wartenSekunden\":").contains("erneut versuchen");
        }
    }
}
