package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.DatenExportService;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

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

    @FunctionalInterface
    interface Verhalten {
        DatenExportService.Ergebnis tue(Shop shop, OutputStream out) throws IOException;
    }

    static final Verhalten OK = (s, out) -> {
        out.write("ZIPINHALT".getBytes(StandardCharsets.UTF_8));
        return new DatenExportService.Ergebnis(0, List.of(), true);
    };

    /** Stummel wie der echte Dienst: IOException beim Schreiben = nicht vollstaendig. */
    static class Stummel extends DatenExportService {
        Verhalten verhalten = OK;

        @Override
        public Ergebnis schreibe(Shop shop, OutputStream out) {
            try {
                return verhalten.tue(shop, out);
            } catch (IOException e) {
                return new Ergebnis(0, List.of(), false);
            }
        }
    }

    @FunctionalInterface
    interface Aufruf {
        void run() throws Exception;
    }

    @TempDir Path temp;

    private final Stummel dienst = new Stummel();
    private final DatenExportController controller = new DatenExportController(dienst, null);

    private DatenExportController controller() {
        controller.tempOrdner = temp;
        return controller;
    }

    private static Shop laden() {
        return Shop.create("g-" + UUID.randomUUID() + "@test.invalid", "x", "Grenze", 3);
    }

    private static Authentication auth(Shop s) {
        return new UsernamePasswordAuthenticationToken(new JwtAuthFilter.ShopPrincipal(s), null, List.of());
    }

    private MockHttpServletResponse export(Shop s) throws Exception {
        MockHttpServletResponse r = new MockHttpServletResponse();
        controller().export(auth(s), null, r);
        return r;
    }

    private static void erwarte(Aufruf r, int status, String text) {
        assertThatThrownBy(r::run).isInstanceOfSatisfying(ResponseStatusException.class, e -> {
            assertThat(e.getStatusCode().value()).isEqualTo(status);
            assertThat(e.getReason()).isEqualTo(text);
        });
    }

    private long tempDateien() throws IOException {
        try (Stream<Path> l = Files.list(temp)) {
            return l.count();
        }
    }

    @Test
    void erstInTempDatei_dannSenden_mitLaenge_undDateiWeg() throws Exception {
        MockHttpServletResponse r = export(laden());
        assertThat(r.getContentAsString()).isEqualTo("ZIPINHALT");
        assertThat(r.getContentLengthLong()).isEqualTo(9);
        assertThat(r.getContentType()).isEqualTo("application/zip");
        assertThat(r.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(tempDateien()).isZero();
    }

    @Test
    void hoechstensEinExportJeLaden() throws Exception {
        Shop a = laden();
        List<Throwable> zweiter = new ArrayList<>();
        dienst.verhalten = (s, out) -> {
            try {
                export(a);
            } catch (Throwable t) {
                zweiter.add(t);
            }
            return OK.tue(s, out);
        };
        export(a);
        assertThat(zweiter).hasSize(1);
        assertThat(((ResponseStatusException) zweiter.get(0)).getReason()).isEqualTo(DatenExportController.BESCHAEFTIGT);

        dienst.verhalten = OK;
        export(a);
    }

    @Test
    void global_hoechstensZweiGleichzeitig() throws Exception {
        Shop a = laden();
        Shop b = laden();
        Shop c = laden();
        List<Throwable> fehler = new ArrayList<>();
        dienst.verhalten = (s, out) -> {
            try {
                if (s == a) export(b);        // zweiter Platz
                else if (s == b) export(c);   // dritter: kein Platz mehr
            } catch (Throwable t) {
                fehler.add(t);
            }
            return OK.tue(s, out);
        };
        export(a);
        assertThat(fehler).hasSize(1);
        assertThat(((ResponseStatusException) fehler.get(0)).getReason()).isEqualTo(DatenExportController.BESCHAEFTIGT);

        dienst.verhalten = OK;
        export(c);
    }

    @Test
    void fehler_gibtPlatzLadenUndDateiWiederFrei() throws Exception {
        Shop a = laden();
        dienst.verhalten = (s, out) -> { throw new IllegalStateException("DB weg"); };
        for (int i = 0; i < DatenExportController.MAX_GLEICHZEITIG + 1; i++) {
            assertThatThrownBy(() -> export(a)).isInstanceOf(IllegalStateException.class);
        }
        assertThat(tempDateien()).isZero();
        dienst.verhalten = OK;
        export(a);
    }

    @Test
    void fertigeExporte_hoechstensFuenf() throws Exception {
        Shop a = laden();
        for (int i = 0; i < DatenExportController.MAX_JE_STUNDE; i++) export(a);
        erwarte(() -> export(a), 429, DatenExportController.ZU_OFT);
    }

    @Test
    void abgebrocheneVersuche_zaehlenNurBeiDerGrossenGrenze() throws Exception {
        Shop a = laden();
        // Nicht fertig geworden (503): verbraucht keinen der 5 fertigen Exporte ...
        dienst.verhalten = (s, out) -> new DatenExportService.Ergebnis(0, List.of(), false);
        for (int i = 0; i < 10; i++) erwarte(() -> export(a), 503, DatenExportController.NICHT_FERTIG);
        dienst.verhalten = OK;
        export(a);
        // ... aber jeder Start zaehlt bei den Versuchen: wer abbricht, kommt nicht beliebig oft.
        dienst.verhalten = (s, out) -> new DatenExportService.Ergebnis(0, List.of(), false);
        for (int i = 11; i < DatenExportController.MAX_VERSUCHE_JE_STUNDE; i++) {
            erwarte(() -> export(a), 503, DatenExportController.NICHT_FERTIG);
        }
        dienst.verhalten = OK;
        erwarte(() -> export(a), 429, DatenExportController.ZU_OFT);
    }

    @Test
    void abbruchBeimSenden_zaehltNichtAlsFertig() throws Exception {
        Shop a = laden();
        for (int i = 0; i < DatenExportController.MAX_JE_STUNDE + 2; i++) {
            MockHttpServletResponse kaputt = new MockHttpServletResponse() {
                @Override
                public ServletOutputStream getOutputStream() {
                    return new ServletOutputStream() {
                        @Override public boolean isReady() { return true; }
                        @Override public void setWriteListener(WriteListener l) { }
                        @Override public void write(int b) throws IOException { throw new IOException("Broken pipe"); }
                        @Override public void write(byte[] b, int off, int len) throws IOException {
                            throw new IOException("Broken pipe");
                        }
                    };
                }
            };
            controller().export(auth(a), null, kaputt);
        }
        assertThat(tempDateien()).isZero();
        // Die 5 fertigen sind noch alle frei.
        export(a);
    }

    @Test
    void zeitlimitBeimErstellen_503_undDateiWeg() throws Exception {
        controller.hoechstdauer = Duration.ZERO;
        erwarte(() -> export(laden()), 503, DatenExportController.NICHT_FERTIG);
        assertThat(tempDateien()).isZero();
    }

    @Test
    void zeitlimitBeimSenden_brichtAb_ohneInhalt() throws Exception {
        // Erstellen gerade noch in der Frist, Senden danach: nichts geht raus.
        controller.hoechstdauer = Duration.ofMillis(200);
        dienst.verhalten = (s, out) -> {
            out.write('Z');
            try {
                Thread.sleep(400);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new DatenExportService.Ergebnis(0, List.of(), true);
        };
        MockHttpServletResponse r = export(laden());
        assertThat(r.getContentAsByteArray()).isEmpty();
        assertThat(tempDateien()).isZero();
    }

    @Test
    void zuGross_503() throws Exception {
        controller.maxBytes = 5;
        erwarte(() -> export(laden()), 503, DatenExportController.NICHT_FERTIG);
        assertThat(tempDateien()).isZero();
    }

    @Test
    void zuWenigPlatz_503_ohneDienst() {
        controller.reserveBytes = Long.MAX_VALUE / 2;
        dienst.verhalten = (s, out) -> { throw new AssertionError("darf nicht laufen"); };
        erwarte(() -> export(laden()), 503, DatenExportController.NICHT_FERTIG);
    }

    @Test
    void vormerkung_immerWiederNull() throws Exception {
        export(laden());
        assertThat(controller.reserviertBytes()).isZero();
        dienst.verhalten = (s, out) -> { throw new IllegalStateException("DB weg"); };
        assertThatThrownBy(() -> export(laden())).isInstanceOf(IllegalStateException.class);
        assertThat(controller.reserviertBytes()).isZero();
        dienst.verhalten = (s, out) -> new DatenExportService.Ergebnis(0, List.of(), false);
        erwarte(() -> export(laden()), 503, DatenExportController.NICHT_FERTIG);
        assertThat(controller.reserviertBytes()).isZero();
    }

    @Test
    void platzpruefung_zaehltDieVormerkungDerAnderenMit() throws Exception {
        long frei = Files.getFileStore(temp).getUsableSpace();
        // Eine ZIP darf 60 % des freien Platzes brauchen: eine passt, zwei nicht.
        controller.maxBytes = frei / 10 * 6;
        controller.reserveBytes = 0;
        Shop a = laden();
        List<Throwable> fehler = new ArrayList<>();
        List<Long> waehrendDessen = new ArrayList<>();
        dienst.verhalten = (s, out) -> {
            if (s == a) {
                waehrendDessen.add(controller.reserviertBytes());
                try {
                    export(laden());
                } catch (Throwable t) {
                    fehler.add(t);
                }
            }
            return OK.tue(s, out);
        };
        export(a);
        assertThat(waehrendDessen).containsExactly(controller.maxBytes);
        assertThat(fehler).hasSize(1);
        assertThat(((ResponseStatusException) fehler.get(0)).getStatusCode().value()).isEqualTo(503);
        assertThat(controller.reserviertBytes()).isZero();
    }

    /**
     * Antwort, die beim Senden schon den naechsten Export startet: so liegen
     * mehrere fertige Dateien gleichzeitig in der Sende-Phase.
     */
    private MockHttpServletResponse kette(int tiefe, int bis, List<Throwable> fehler, List<Long> vorgemerkt) {
        return new MockHttpServletResponse() {
            boolean weiter = true;

            @Override
            public ServletOutputStream getOutputStream() {
                ServletOutputStream echt = super.getOutputStream();
                return new ServletOutputStream() {
                    @Override public boolean isReady() { return true; }
                    @Override public void setWriteListener(WriteListener l) { }
                    @Override public void write(int b) throws IOException { echt.write(b); }
                    @Override public void write(byte[] b, int off, int len) throws IOException {
                        if (weiter && tiefe < bis) {
                            weiter = false;
                            vorgemerkt.add(controller.reserviertBytes());
                            try {
                                controller().export(auth(laden()), null, kette(tiefe + 1, bis, fehler, vorgemerkt));
                            } catch (Throwable t) {
                                fehler.add(t);
                            }
                        }
                        echt.write(b, off, len);
                    }
                };
            }
        };
    }

    @Test
    void vieleDateienBeimSenden_keineFesteGrenze_vormerkungMitEchterGroesse() throws Exception {
        List<Throwable> fehler = new ArrayList<>();
        List<Long> vorgemerkt = new ArrayList<>();
        MockHttpServletResponse erste = kette(1, 8, fehler, vorgemerkt);
        controller().export(auth(laden()), null, erste);
        // 8 Dateien gleichzeitig in der Sende-Phase: keine Zahl-Grenze, nur der Platz zaehlt.
        assertThat(fehler).isEmpty();
        assertThat(vorgemerkt).hasSize(7);
        // Fertige Dateien sind mit ihrer echten Groesse (9 Bytes) vorgemerkt, nicht mit MAX_BYTES.
        assertThat(vorgemerkt.get(6)).isEqualTo(9L * 7);
        assertThat(controller.reserviertBytes()).isZero();
        assertThat(tempDateien()).isZero();
        assertThat(erste.getContentAsString()).isEqualTo("ZIPINHALT");
    }

    @Test
    void begrenzt_wirftBeiFristUndGroesse() {
        long spaeter = System.nanoTime() + Duration.ofMinutes(1).toNanos();
        var gross = new DatenExportController.Begrenzt(new ByteArrayOutputStream(), spaeter, 3);
        assertThatThrownBy(() -> gross.write(new byte[4], 0, 4)).isInstanceOf(IOException.class);
        var spaet = new DatenExportController.Begrenzt(new ByteArrayOutputStream(), System.nanoTime() - 1, 100);
        assertThatThrownBy(() -> spaet.write(1)).isInstanceOf(IOException.class);
    }

    @Test
    void fehlerVorDemErstenByte_500AlsJson() throws Exception {
        Shop a = laden();
        dienst.verhalten = (s, out) -> { throw new IllegalArgumentException("kaputt"); };
        MockHttpServletResponse antwort = new MockHttpServletResponse();
        // Wie vom CorsFilter vorher gesetzt: muss bleiben, sonst sieht der Browser einen Netzfehler.
        antwort.setHeader("Access-Control-Allow-Origin", "https://app.stampit-app.de");
        assertThatThrownBy(() -> controller().export(auth(a), null, antwort))
                .isInstanceOf(IllegalArgumentException.class);
        // Noch keine ZIP-Koepfe gesetzt: der Handler darf JSON schreiben.
        assertThat(antwort.getContentType()).isNull();
        assertThat(antwort.getHeader("Content-Disposition")).isNull();
        assertThat(antwort.getHeader("Access-Control-Allow-Origin")).isEqualTo("https://app.stampit-app.de");

        dienst.verhalten = (s, out) -> { throw new RuntimeException("DB weg"); };
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(get("/api/shop/daten/export").principal(auth(laden())))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void beschaeftigtUndKeinPlatz_kostenKeinenVersuch() throws Exception {
        Shop x = laden();
        // Kein Platz: oefter als die Versuchsgrenze, jedes Mal 503.
        controller().reserveBytes = Long.MAX_VALUE / 2;
        for (int i = 0; i < DatenExportController.MAX_VERSUCHE_JE_STUNDE + 3; i++) {
            erwarte(() -> export(x), 503, DatenExportController.NICHT_FERTIG);
        }
        controller.reserveBytes = 0;
        // Beide globalen Plaetze belegt: jedes Mal 429 "beschaeftigt".
        Shop a = laden();
        Shop b = laden();
        List<Throwable> fehler = new ArrayList<>();
        dienst.verhalten = (s, out) -> {
            if (s == a) {
                try {
                    export(b);
                } catch (Exception e) {
                    throw new IOException(e);
                }
            }
            if (s == b) {
                for (int i = 0; i < DatenExportController.MAX_VERSUCHE_JE_STUNDE + 3; i++) {
                    try {
                        export(x);
                    } catch (Throwable t) {
                        fehler.add(t);
                    }
                }
            }
            return OK.tue(s, out);
        };
        export(a);
        assertThat(fehler).hasSize(DatenExportController.MAX_VERSUCHE_JE_STUNDE + 3)
                .allSatisfy(t -> assertThat(((ResponseStatusException) t).getReason())
                        .isEqualTo(DatenExportController.BESCHAEFTIGT));
        // Danach klappt der Export: keiner der Fehlschlaege hat gezaehlt.
        dienst.verhalten = OK;
        assertThat(export(x).getContentAsString()).isEqualTo("ZIPINHALT");
    }

    @Test
    void haengendeAbfrage_503_undPlatzWiederFrei() throws Exception {
        dienst.verhalten = (s, out) -> { throw new jakarta.persistence.QueryTimeoutException("zu lange"); };
        erwarte(() -> export(laden()), 503, DatenExportController.NICHT_FERTIG);
        erwarte(() -> export(laden()), 503, DatenExportController.NICHT_FERTIG);
        erwarte(() -> export(laden()), 503, DatenExportController.NICHT_FERTIG);
        assertThat(controller.reserviertBytes()).isZero();
        assertThat(tempDateien()).isZero();
        dienst.verhalten = OK;
        export(laden());
    }

    @Test
    void aufraeumen_loeschtNurAlteExportDateien() throws Exception {
        Path alt = Files.createFile(temp.resolve(DatenExportController.PRAEFIX + "1.zip"));
        Files.setLastModifiedTime(alt, FileTime.from(Instant.now().minus(Duration.ofHours(1))));
        Path frisch = Files.createFile(temp.resolve(DatenExportController.PRAEFIX + "2.zip"));
        Path fremd = Files.createFile(temp.resolve("etwas-anderes.zip"));
        Files.setLastModifiedTime(fremd, FileTime.from(Instant.now().minus(Duration.ofHours(1))));

        assertThat(controller().aufraeumen()).isEqualTo(1);
        assertThat(alt).doesNotExist();
        assertThat(frisch).exists();
        assertThat(fremd).exists();
    }

    @Test
    void ablehnung_alsJson_mitGrund() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        Shop a = laden();
        List<String> antworten = new ArrayList<>();
        dienst.verhalten = (s, out) -> {
            try {
                antworten.add(mvc.perform(get("/api/shop/daten/export").principal(auth(a)))
                        .andExpect(status().isTooManyRequests())
                        .andExpect(content().contentTypeCompatibleWith("application/json"))
                        .andExpect(jsonPath("$.grund").value(DatenExportController.GRUND_BESCHAEFTIGT))
                        .andExpect(jsonPath("$.error").value(DatenExportController.BESCHAEFTIGT))
                        .andReturn().getResponse().getContentAsString());
            } catch (Exception e) {
                throw new IOException(e);
            }
            return OK.tue(s, out);
        };
        export(a);
        assertThat(antworten).hasSize(1);

        dienst.verhalten = OK;
        for (int i = 1; i < DatenExportController.MAX_JE_STUNDE; i++) export(a);
        mvc.perform(get("/api/shop/daten/export").principal(auth(a)))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.grund").value(DatenExportController.GRUND_ZU_OFT));
    }

    @Test
    void langsamerClient_unterMindestdurchsatz_brichtAb() throws Exception {
        Shop a = laden();
        controller().minFenster = Duration.ofMillis(100);
        controller.minBytesJeFenster = 1024 * 1024;
        dienst.verhalten = (s, out) -> {
            out.write(new byte[200 * 1024]);
            return new DatenExportService.Ergebnis(0, List.of(), true);
        };
        List<Integer> geschrieben = new ArrayList<>();
        for (int i = 0; i < DatenExportController.MAX_JE_STUNDE + 1; i++) {
            MockHttpServletResponse langsam = new MockHttpServletResponse() {
                @Override
                public ServletOutputStream getOutputStream() {
                    return new ServletOutputStream() {
                        @Override public boolean isReady() { return true; }
                        @Override public void setWriteListener(WriteListener l) { }
                        @Override public void write(int b) { }
                        @Override public void write(byte[] b, int off, int len) {
                            geschrieben.add(len);
                            try {
                                Thread.sleep(60);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        }
                    };
                }
            };
            controller.export(auth(a), null, langsam);
        }
        // Je Export nach ein bis zwei Bloecken Abbruch, nie die ganze Datei (13 Bloecke).
        int exporte = DatenExportController.MAX_JE_STUNDE + 1;
        assertThat(geschrieben.size()).isBetween(exporte, 2 * exporte);
        assertThat(controller.reserviertBytes()).isZero();
        assertThat(tempDateien()).isZero();
        // Abgebrochen zaehlt nicht als fertig: der naechste Export geht noch.
        controller.minBytesJeFenster = 0;
        export(a);
    }
}
