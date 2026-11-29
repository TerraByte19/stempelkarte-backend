package com.example.stemplekarte.security;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;

class AdminApiKeyFilterTest {

    private static final String KEY = "ein-langer-schluessel-mit-mehr-als-32-zeichen";

    @AfterEach
    void aufraeumen() {
        SecurityContextHolder.clearContext();
    }

    private static MockHttpServletRequest anfrage(String methode, String pfad, String key) {
        MockHttpServletRequest req = new MockHttpServletRequest(methode, pfad);
        if (key != null) req.addHeader(AdminApiKeyFilter.HEADER, key);
        return req;
    }

    private static int status(AdminApiKeyFilter filter, MockHttpServletRequest req) throws Exception {
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter.doFilter(req, resp, new MockFilterChain());
        return resp.getStatus();
    }

    @Test
    void ohneGesetztenSchluessel_istDerZugangAus() throws Exception {
        for (String konfig : new String[]{null, "", "   "}) {
            AdminApiKeyFilter filter = new AdminApiKeyFilter(konfig);
            assertThat(status(filter, anfrage("GET", "/api/admin/shops/subscriptions", ""))).isEqualTo(401);
            assertThat(status(filter, anfrage("GET", "/api/admin/shops/subscriptions", "irgendwas"))).isEqualTo(401);
        }
    }

    @Test
    void zuKurzerSchluessel_wirdIgnoriert() throws Exception {
        AdminApiKeyFilter filter = new AdminApiKeyFilter("kurz");
        assertThat(status(filter, anfrage("GET", "/api/admin/shops/subscriptions", "kurz"))).isEqualTo(401);
    }

    @Test
    void richtigerSchluessel_gibtNurDieRolleAbo() throws Exception {
        AdminApiKeyFilter filter = new AdminApiKeyFilter(KEY);
        assertThat(status(filter, anfrage("POST", "/api/admin/shops/SHOP-1/extend", KEY))).isEqualTo(200);
        var auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_ABO");
        assertThat(AdminApiKeyFilter.istAutomatik(auth)).isTrue();
    }

    @Test
    void anderePfade_fasstDerFilterNichtAn() throws Exception {
        AdminApiKeyFilter filter = new AdminApiKeyFilter(KEY);
        String[][] andere = {
                {"GET", "/api/admin/shops"},
                {"POST", "/api/admin/shops/SHOP-1/toggle"},
                {"DELETE", "/api/admin/shops/SHOP-1"},
                {"GET", "/api/admin/shops/SHOP-1/extend"},
                {"POST", "/api/admin/shops/subscriptions"},
                {"POST", "/api/admin/shops/SHOP-1/extend/mehr"},
                {"POST", "/api/admin/shops/a/b/extend"},
        };
        for (String[] a : andere) {
            assertThat(status(filter, anfrage(a[0], a[1], KEY))).as(a[0] + " " + a[1]).isEqualTo(200);
            assertThat(SecurityContextHolder.getContext().getAuthentication()).as(a[0] + " " + a[1]).isNull();
        }
    }

    @Test
    void werSchonAngemeldetIst_wirdDurchgelassen() throws Exception {
        AdminApiKeyFilter filter = new AdminApiKeyFilter(KEY);
        var admin = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                "admin", null, java.util.List.of(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(admin);
        assertThat(status(filter, anfrage("POST", "/api/admin/shops/SHOP-1/extend", null))).isEqualTo(200);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isSameAs(admin);
    }

    @Test
    void ungueltigesLoginOhneSchluessel_401() throws Exception {
        AdminApiKeyFilter filter = new AdminApiKeyFilter(KEY);
        MockHttpServletRequest req = anfrage("POST", "/api/admin/shops/SHOP-1/extend", null);
        req.addHeader("Authorization", "Bearer abgelaufen-oder-erfunden");
        assertThat(status(filter, req)).isEqualTo(401);
    }
}
