package com.example.stemplekarte.wallet;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class WalletHostZaehlerTest {

    private static MockHttpServletRequest anfrage(String host, String forwarded) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        if (host != null) r.addHeader("Host", host);
        if (forwarded != null) r.addHeader("X-Forwarded-Host", forwarded);
        return r;
    }

    @Test
    void host_ohnePort_klein_forwardedHatVorrang() {
        assertThat(WalletHostZaehler.host(anfrage("Stempelkarte-Backend.onrender.com:443", null)))
                .isEqualTo("stempelkarte-backend.onrender.com");
        assertThat(WalletHostZaehler.host(anfrage("intern:10000", "api.stampit.de, proxy")))
                .isEqualTo("api.stampit.de");
        assertThat(WalletHostZaehler.host(anfrage(null, null))).isEqualTo("(ohne)");
    }

    @Test
    @SuppressWarnings("unchecked")
    void zaehltJeHostUndArt() {
        WalletHostZaehler z = new WalletHostZaehler();
        z.zaehle(WalletHostZaehler.Art.PASS, anfrage("alt.onrender.com", null));
        z.zaehle(WalletHostZaehler.Art.PASS, anfrage("alt.onrender.com", null));
        z.zaehle(WalletHostZaehler.Art.REGISTER, anfrage("api.neu.de", null));

        Map<String, Object> hosts = (Map<String, Object>) z.stand().get("hosts");
        assertThat((Map<String, Long>) hosts.get("alt.onrender.com")).containsEntry("PASS", 2L);
        assertThat((Map<String, Long>) hosts.get("api.neu.de")).containsEntry("REGISTER", 1L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void fantasieHosts_landenGedeckeltInAndere() {
        WalletHostZaehler z = new WalletHostZaehler();
        for (int i = 0; i < WalletHostZaehler.MAX_HOSTS + 15; i++) {
            z.zaehle(WalletHostZaehler.Art.POLL, anfrage("h" + i + ".example", null));
        }
        Map<String, Object> hosts = (Map<String, Object>) z.stand().get("hosts");
        assertThat(hosts).hasSize(WalletHostZaehler.MAX_HOSTS + 1);
        assertThat((Map<String, Long>) hosts.get(WalletHostZaehler.ANDERE)).containsEntry("POLL", 15L);
    }
}
