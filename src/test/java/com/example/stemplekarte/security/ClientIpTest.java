package com.example.stemplekarte.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * IP fuer Drosseln. Vorher die ERSTE Adresse aus X-Forwarded-For - die
 * schreibt der Aufrufer selbst, also lief jede IP-Drossel ins Leere.
 */
class ClientIpTest {

    private static MockHttpServletRequest anfrage(String cf, String xff) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr("192.0.2.9");
        if (cf != null) r.addHeader("CF-Connecting-IP", cf);
        if (xff != null) r.addHeader("X-Forwarded-For", xff);
        return r;
    }

    @Test
    void cloudflareZuerst() {
        assertThat(ClientIp.von(anfrage(" 203.0.113.7 ", "1.1.1.1, 10.0.0.1"))).isEqualTo("203.0.113.7");
    }

    @Test
    void sonstDieLetzteAdresseNichtDieErste() {
        assertThat(ClientIp.von(anfrage(null, "6.6.6.6, 203.0.113.8"))).isEqualTo("203.0.113.8");
        assertThat(ClientIp.von(anfrage(null, "203.0.113.8"))).isEqualTo("203.0.113.8");
        assertThat(ClientIp.von(anfrage(null, "203.0.113.8, "))).isEqualTo("203.0.113.8");
    }

    @Test
    void sonstDieVerbindung() {
        assertThat(ClientIp.von(anfrage(null, null))).isEqualTo("192.0.2.9");
        assertThat(ClientIp.von(anfrage("  ", " , "))).isEqualTo("192.0.2.9");
        assertThat(ClientIp.von(anfrage("x".repeat(100), null))).isEqualTo("192.0.2.9");
    }

    @Test
    void netz_ipv4Ganz_ipv6NurDasNetz() {
        assertThat(ClientIp.netz("203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(ClientIp.netz("2001:db8:1:2:aaaa::1")).isEqualTo("2001:db8:1:2::/64")
                .isEqualTo(ClientIp.netz("2001:0DB8:1:2::ffff")).isEqualTo(ClientIp.netz("2001:db8:1:2::1%eth0"));
        assertThat(ClientIp.netz("2001:db8:1:3::1")).isNotEqualTo(ClientIp.netz("2001:db8:1:2::1"));
        assertThat(ClientIp.netz("::ffff:203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(ClientIp.netz("kein:unsinn")).isEqualTo("kein:unsinn");
        assertThat(ClientIp.netz(null)).isNull();
    }
}
