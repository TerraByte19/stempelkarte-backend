package com.example.stemplekarte.security;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.StaffTokenRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Rolle ANZEIGE (Scan-Display): das Geraet steht offen im Laden. Die
 * Controller fragen nur istKiosk()/istAushilfe() ab, alles andere gilt dort
 * als Mitarbeiter. Deshalb meldet der StaffTokenFilter einen ANZEIGE-Zugang
 * nur auf einer festen Erlaubnisliste an - ueberall sonst ist er niemand.
 */
class AnzeigeRolleTest {

    private StaffTokenRepository repo;
    private StaffToken anzeige;

    @BeforeEach
    void aufbau() {
        repo = mock(StaffTokenRepository.class);
        Shop shop = Shop.create("a@laden.de", "HASH", "Laden A", 3);
        anzeige = StaffToken.create(shop, "Display", "ANZEIGE");
        when(repo.findWithShopByToken(anyString())).thenReturn(Optional.of(anzeige));
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void aufraeumen() {
        SecurityContextHolder.clearContext();
    }

    private Authentication anmelden(String methode, String pfad) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(methode, pfad);
        req.addHeader("X-Staff-Token", anzeige.getToken());
        new StaffTokenFilter(repo).doFilter(req, new MockHttpServletResponse(), new MockFilterChain());
        return SecurityContextHolder.getContext().getAuthentication();
    }

    @ParameterizedTest
    @CsvSource({"GET,/api/anzeige/code", "GET,/api/anzeige/karten", "GET,/api/anzeige/stempel",
            "GET,/api/scan/einstellungen"})
    void erlaubt(String methode, String pfad) throws Exception {
        Authentication auth = anmelden(methode, pfad);
        assertThat(auth).isNotNull();
        assertThat(auth.getAuthorities())
                .extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_ANZEIGE");
        assertThat(auth.getPrincipal()).isInstanceOf(StaffTokenFilter.StaffPrincipal.class);
    }

    @ParameterizedTest
    @CsvSource({"POST,/api/scan", "POST,/api/scan/state", "POST,/api/scan/redeem", "POST,/api/scan/reset",
            "POST,/api/scan/einstellungen", "POST,/api/scan/messung", "GET,/api/scan",
            "POST,/api/points/earn", "POST,/api/points/redeem", "GET,/api/points/irgendwas",
            "GET,/api/guthaben/irgendwas", "POST,/api/guthaben/aufladen",
            "POST,/api/anzeige/code", "PUT,/api/anzeige/karten", "DELETE,/api/anzeige/code",
            "GET,/api/anzeige/../scan", "GET,/api/anzeigeX", "GET,/api/anzeige/code/",
            "GET,/api/anzeige/code;x=1", "GET,/api/anzeige/%63ode", "GET,/api/anzeige",
            "POST,/api/anzeige/stempel", "GET,/api/anzeige/stempel/", "GET,/api/anzeige/stempelX",
            "GET,/api/scan/einstellungen/", "GET,/api/shop/me", "GET,/api/filiale/geraete"})
    void gesperrt(String methode, String pfad) throws Exception {
        assertThat(anmelden(methode, pfad)).isNull();
    }

    @Test
    void mitarbeiterBleibtStaff() throws Exception {
        StaffToken mitarbeiter = StaffToken.create(Shop.create("b@laden.de", "HASH", "Laden B", 3), "Kasse");
        when(repo.findWithShopByToken(anyString())).thenReturn(Optional.of(mitarbeiter));
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/scan");
        req.addHeader("X-Staff-Token", mitarbeiter.getToken());
        new StaffTokenFilter(repo).doFilter(req, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities())
                .extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_STAFF");
    }

    @Test
    void rolleUndRechte() {
        assertThat(StaffToken.rolleSauber("anzeige")).isEqualTo(StaffToken.ROLLE_ANZEIGE);
        assertThat(anzeige.istAnzeige()).isTrue();
        assertThat(anzeige.istKiosk()).isFalse();
        assertThat(anzeige.darfEinloesen()).isFalse();
        assertThat(StaffToken.create(anzeige.getShop(), "Kasse").istAnzeige()).isFalse();
    }
}
