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

        // Abbruch, der nicht als AsyncRequestNotUsableException ankommt
        @GetMapping("/abbruch")
        String abbruch() {
            throw new RuntimeException(new java.io.IOException("Broken pipe"));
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
    void abbruchAlsUrsache_keineAntwort_keinFehlerImLog(CapturedOutput log) throws Exception {
        var r = mvc.perform(get("/abbruch")).andReturn();
        assertThat(r.getResponse().getContentAsString()).isEmpty();
        assertThat(log).doesNotContain("Unerwarteter Fehler").doesNotContain("ERROR");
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
