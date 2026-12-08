package com.example.stemplekarte.wallet;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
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
    void host_nurAusDemHostHeader_ohnePort_klein() {
        assertThat(WalletHostZaehler.host(anfrage("Stempelkarte-Backend.onrender.com:443", null)))
                .isEqualTo("stempelkarte-backend.onrender.com");
        // X-Forwarded-Host zaehlt NICHT - Render setzt dort nicht verlaesslich den Original-Host
        assertThat(WalletHostZaehler.host(anfrage("api.neu.de", "stempelkarte-backend.onrender.com")))
                .isEqualTo("api.neu.de");
        assertThat(WalletHostZaehler.host(anfrage(null, "api.neu.de"))).isEqualTo("(ohne)");
    }

    @Test
    void bekannteHosts_ausRenderBaseUrlUndProperty() {
        assertThat(WalletHostZaehler.bekannteHosts("https://api.stampit.de", " neu.example , ,zwei.example"))
                .containsExactly("stempelkarte-backend.onrender.com", "api.stampit.de", "neu.example", "zwei.example");
        assertThat(WalletHostZaehler.bekannteHosts(null, null))
                .containsExactly("stempelkarte-backend.onrender.com");
    }

    @Test
    @SuppressWarnings("unchecked")
    void zaehltJeHostUndArt_bekannteStehenImmerDrin() {
        WalletHostZaehler z = new WalletHostZaehler(List.of("stempelkarte-backend.onrender.com", "api.neu.de"));
        z.zaehle(WalletHostZaehler.Art.PASS, anfrage("stempelkarte-backend.onrender.com", null));
        z.zaehle(WalletHostZaehler.Art.PASS, anfrage("stempelkarte-backend.onrender.com", null));

        Map<String, Object> hosts = (Map<String, Object>) z.stand().get("hosts");
        assertThat((Map<String, Long>) hosts.get("stempelkarte-backend.onrender.com")).containsEntry("PASS", 2L);
        assertThat((Map<String, Long>) hosts.get("api.neu.de")).isEmpty(); // bekannt, noch kein Aufruf
    }

    @Test
    @SuppressWarnings("unchecked")
    void fantasieHosts_verdraengenDieBekanntenNicht() {
        WalletHostZaehler z = new WalletHostZaehler(List.of("stempelkarte-backend.onrender.com", "api.neu.de"));
        for (int i = 0; i < WalletHostZaehler.MAX_FREMDE + 15; i++) {
            z.zaehle(WalletHostZaehler.Art.POLL, anfrage("h" + i + ".example", null));
        }
        // Nach dem Scanner kommen die echten Aufrufe - und landen trotzdem einzeln.
        z.zaehle(WalletHostZaehler.Art.REGISTER, anfrage("api.neu.de", null));
        z.zaehle(WalletHostZaehler.Art.PASS, anfrage("stempelkarte-backend.onrender.com:443", null));

        Map<String, Object> hosts = (Map<String, Object>) z.stand().get("hosts");
        assertThat(hosts).hasSize(2 + WalletHostZaehler.MAX_FREMDE + 1);
        assertThat((Map<String, Long>) hosts.get(WalletHostZaehler.ANDERE)).containsEntry("POLL", 15L);
        assertThat((Map<String, Long>) hosts.get("api.neu.de")).containsEntry("REGISTER", 1L);
        assertThat((Map<String, Long>) hosts.get("stempelkarte-backend.onrender.com")).containsEntry("PASS", 1L);
    }
}
