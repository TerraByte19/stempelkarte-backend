package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.DatenExportService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Grenzen des Daten-Exports ohne Datenbank: der Dienst ist ein Stummel.
 * Gleichzeitigkeit wird ohne Threads nachgestellt - der Stummel ruft
 * waehrend "seines" Exports den Controller ein zweites Mal auf, genau wie
 * es eine zweite Anfrage zur selben Zeit taete.
 */
class DatenExportGrenzenTest {

    /** Stummel: macht, was die Funktion sagt; Standard = vollstaendig, ohne Inhalt. */
    static class Stummel extends DatenExportService {
        Function<Shop, Ergebnis> verhalten = s -> new Ergebnis(0, List.of(), true);

        @Override
        public Ergebnis schreibe(Shop shop, OutputStream out) {
            return verhalten.apply(shop);
        }
    }

    private final Stummel dienst = new Stummel();
    private final DatenExportController controller = new DatenExportController(dienst, null);

    private static Shop laden() {
        return Shop.create("g-" + UUID.randomUUID() + "@test.invalid", "x", "Grenze", 3);
    }

    private static Authentication auth(Shop s) {
        return new UsernamePasswordAuthenticationToken(new JwtAuthFilter.ShopPrincipal(s), null, List.of());
    }

    private void export(Shop s) throws Exception {
        controller.export(auth(s), null, new MockHttpServletResponse());
    }

    private static HttpStatus status429oder(Throwable t) {
        return HttpStatus.valueOf(((ResponseStatusException) t).getStatusCode().value());
    }

    @Test
    void hoechstensEinExportJeLaden() throws Exception {
        Shop a = laden();
        List<Throwable> zweiter = new ArrayList<>();
        dienst.verhalten = s -> {
            try {
                export(a);
            } catch (Throwable t) {
                zweiter.add(t);
            }
            return new DatenExportService.Ergebnis(0, List.of(), true);
        };
        export(a);
        assertThat(zweiter).hasSize(1);
        assertThat(status429oder(zweiter.get(0))).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(((ResponseStatusException) zweiter.get(0)).getReason()).isEqualTo(DatenExportController.BESCHAEFTIGT);

        // Danach wieder frei.
        dienst.verhalten = s -> new DatenExportService.Ergebnis(0, List.of(), true);
        export(a);
    }

    @Test
    void global_hoechstensZweiGleichzeitig() throws Exception {
        Shop a = laden();
        Shop b = laden();
        Shop c = laden();
        List<Throwable> fehler = new ArrayList<>();
        dienst.verhalten = s -> {
            try {
                if (s == a) export(b);        // zweiter Platz
                else if (s == b) export(c);   // dritter: kein Platz mehr
            } catch (Throwable t) {
                fehler.add(t);
            }
            return new DatenExportService.Ergebnis(0, List.of(), true);
        };
        export(a);
        assertThat(fehler).hasSize(1);
        assertThat(((ResponseStatusException) fehler.get(0)).getReason()).isEqualTo(DatenExportController.BESCHAEFTIGT);

        // Alle Plaetze wieder frei: c kommt jetzt durch.
        dienst.verhalten = s -> new DatenExportService.Ergebnis(0, List.of(), true);
        export(c);
    }

    @Test
    void fehler_gibtPlatzUndLadenWiederFrei() throws Exception {
        Shop a = laden();
        dienst.verhalten = s -> { throw new IllegalStateException("DB weg"); };
        for (int i = 0; i < DatenExportController.MAX_GLEICHZEITIG + 1; i++) {
            assertThatThrownBy(() -> export(a)).isInstanceOf(IllegalStateException.class);
        }
        dienst.verhalten = s -> new DatenExportService.Ergebnis(0, List.of(), true);
        export(a);
    }

    @Test
    void nurVollstaendigeExporteZaehlen() throws Exception {
        Shop a = laden();
        // Abgebrochen (Mobilnetz): zaehlt nicht, auch nicht zehnmal.
        dienst.verhalten = s -> new DatenExportService.Ergebnis(0, List.of(), false);
        for (int i = 0; i < 10; i++) export(a);

        dienst.verhalten = s -> new DatenExportService.Ergebnis(0, List.of(), true);
        for (int i = 0; i < DatenExportController.MAX_JE_STUNDE; i++) export(a);
        assertThatThrownBy(() -> export(a))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode().value()).isEqualTo(429);
                    assertThat(e.getReason()).isEqualTo(DatenExportController.ZU_OFT);
                });
    }

    @Test
    void fehlerVorDemErstenByte_kopfWeg_und500AlsJson() throws Exception {
        Shop a = laden();
        dienst.verhalten = s -> { throw new IllegalArgumentException("kaputt"); };
        MockHttpServletResponse antwort = new MockHttpServletResponse();
        assertThatThrownBy(() -> controller.export(auth(a), null, antwort)).isInstanceOf(IllegalArgumentException.class);
        // ZIP-Koepfe zurueckgesetzt: der Handler darf JSON schreiben.
        assertThat(antwort.getContentType()).isNull();
        assertThat(antwort.getHeader("Content-Disposition")).isNull();

        // Durch den echten GlobalExceptionHandler: 500 mit JSON, nicht 403.
        dienst.verhalten = s -> { throw new RuntimeException("DB weg"); };
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(get("/api/shop/daten/export").principal(auth(laden())))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.error").exists());
    }
}
