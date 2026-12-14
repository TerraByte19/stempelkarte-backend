package com.example.stemplekarte.controller;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Browser weg = leise und ohne Antwort; echte Fehler bleiben laut und 500. */
@ExtendWith(OutputCaptureExtension.class)
class GlobalExceptionHandlerTest {

    @RestController
    static class Testwege {
        @GetMapping("/weg")
        String weg() throws Exception {
            throw new AsyncRequestNotUsableException("ServletOutputStream failed to write: Broken pipe");
        }

        @org.springframework.web.bind.annotation.PostMapping("/pflicht")
        String pflicht(@org.springframework.web.bind.annotation.RequestParam("t") String t) {
            return "ok";
        }

        @GetMapping("/zahl")
        String zahl(@org.springframework.web.bind.annotation.RequestParam("n") int n) {
            return "ok";
        }

        // Abbruch, der nicht als AsyncRequestNotUsableException ankommt,
        // nachdem schon etwas gesendet ist
        @GetMapping("/abbruch")
        String abbruch(jakarta.servlet.http.HttpServletResponse res) throws java.io.IOException {
            res.getWriter().write("teil");
            res.flushBuffer();
            throw new RuntimeException(new java.io.IOException("Broken pipe"));
        }

        // Postgres-Neustart mitten in einer normalen JSON-Anfrage
        @GetMapping("/db-eof")
        String dbEof() {
            throw new org.springframework.dao.DataAccessResourceFailureException("DB weg",
                    new java.sql.SQLException("I/O error", new java.io.EOFException()));
        }

        @GetMapping("/db-pipe")
        String dbPipe() {
            throw new org.springframework.dao.DataAccessResourceFailureException("DB weg",
                    new java.sql.SQLException("I/O error", new java.net.SocketException("Broken pipe")));
        }

        // SSE angefangen, aber noch nichts gesendet
        @GetMapping("/sse-kaputt")
        String sseKaputt(jakarta.servlet.http.HttpServletResponse res) {
            res.setContentType("text/event-stream");
            throw new RuntimeException("Stream kaputt");
        }

        @GetMapping("/kaputt")
        String kaputt() {
            throw new RuntimeException("geheimes Detail");
        }
    }

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new Testwege())
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test
    void verbindungGetrennt_keineAntwort_keinFehlerImLog(CapturedOutput log) throws Exception {
        var r = mvc.perform(get("/weg")).andReturn();
        assertThat(r.getResponse().getContentAsString()).isEmpty();
        assertThat(r.getResponse().getContentType()).isNull();
        assertThat(r.getModelAndView()).isNull();
        assertThat(log).doesNotContain("Unerwarteter Fehler").doesNotContain("ERROR");
    }

    // Render-Log 11.12.: Abbruch als Ursache verpackt landete im generischen Handler.
    @Test
    void abbruchBeiLaufenderAntwort_keinZweiterSchreibversuch_keinFehlerImLog(CapturedOutput log) throws Exception {
        var r = mvc.perform(get("/abbruch")).andReturn();
        assertThat(r.getResponse().getContentAsString()).isEqualTo("teil");
        assertThat(log).doesNotContain("Unerwarteter Fehler").doesNotContain("ERROR");
    }

    // Pruefung 14.12.: der Abbruch-Helfer durchsucht die ganze Ursachenkette.
    // Eine abgebrochene DB-Verbindung ist kein getrennter Browser: 500 und ERROR.
    @Test
    void dbVerbindungWeg_bleibt500UndError(CapturedOutput log) throws Exception {
        mvc.perform(get("/db-eof")).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("Ein interner Fehler ist aufgetreten."));
        mvc.perform(get("/db-pipe")).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("Ein interner Fehler ist aufgetreten."));
        assertThat(log).contains("Unerwarteter Fehler").contains("ERROR").contains("DB weg");
    }

    @Test
    void sseNochNichtsGesendet_500OhneRumpf(CapturedOutput log) throws Exception {
        var r = mvc.perform(get("/sse-kaputt")).andExpect(status().isInternalServerError()).andReturn();
        assertThat(r.getResponse().getContentAsString()).isEmpty();
        assertThat(log).contains("Unerwarteter Fehler").contains("Stream kaputt")
                .doesNotContain("HttpMessageNotWritableException");
    }

    // Retest 12.12.: POST /mail/unsubscribe ohne t gab 500 mit Stacktrace.
    @Test
    void fehlenderParameter_400_ohneFehlerImLog(CapturedOutput log) throws Exception {
        mvc.perform(post("/pflicht")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Ungültige Eingabe"));
        mvc.perform(get("/zahl").param("n", "abc")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Ungültige Eingabe"));
        assertThat(log).doesNotContain("Unerwarteter Fehler").doesNotContain("ERROR");
    }

    @Test
    void echterFehler_bleibt500UndStehtImLog(CapturedOutput log) throws Exception {
        mvc.perform(get("/kaputt")).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("Ein interner Fehler ist aufgetreten."));
        assertThat(log).contains("Unerwarteter Fehler").contains("geheimes Detail");
    }
}
