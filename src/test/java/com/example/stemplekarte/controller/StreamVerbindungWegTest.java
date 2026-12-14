package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.service.CardEventHub;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.RewardService;
import com.example.stemplekarte.wallet.ApplePassService;
import com.example.stemplekarte.wallet.GoogleWalletService;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Render-Log 11.12.: Kunde schliesst die Kartenseite, der Server schrieb
 * ERROR mit Stacktrace (AsyncRequestNotUsableException / Broken pipe) und
 * dahinter HttpMessageNotWritableException: der allgemeine Handler wollte
 * eine JSON-Fehlermeldung in den laufenden text/event-stream schreiben.
 *
 * Festgenagelt: getrennter Client = hoechstens DEBUG, keine Fehlerantwort,
 * die Verbindung fliegt aus dem CardEventHub. Ein echter Fehler im Stream
 * bleibt ERROR, aber ohne zweiten Schreibversuch.
 */
@ExtendWith(OutputCaptureExtension.class)
class StreamVerbindungWegTest {

    private CardEventHub hub;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        hub = new CardEventHub();
        CustomerService kunden = mock(CustomerService.class);
        CustomerCard cc = mock(CustomerCard.class);
        when(cc.getId()).thenReturn("CC-1");
        when(kunden.getOrCreateCustomerCard("CUST-1", "CARD-1")).thenReturn(cc);
        CustomerController c = new CustomerController(kunden, mock(CardService.class),
                mock(GoogleWalletService.class), mock(ApplePassService.class),
                hub, mock(RewardService.class));
        mvc = MockMvcBuilders.standaloneSetup(c)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    /** Stream oeffnen, dann meldet der Servlet-Container einen Fehler wie Tomcat bei Seite zu. */
    private MvcResult streamMitContainerFehler(Throwable fehler) throws Exception {
        MvcResult offen = mvc.perform(get("/api/customer/CUST-1/card/CARD-1/stream")
                .accept("text/event-stream")).andReturn();
        assertThat(offen.getRequest().isAsyncStarted()).isTrue();
        assertThat(hub.offeneVerbindungen("CC-1")).isEqualTo(1);

        MockAsyncContext ctx = (MockAsyncContext) offen.getRequest().getAsyncContext();
        for (AsyncListener l : ctx.getListeners()) {
            l.onError(new AsyncEvent(ctx, fehler));
        }
        return mvc.perform(asyncDispatch(offen)).andReturn();
    }

    @Test
    void kundeSchliesstSeite_keinFehlerImLog_keineFehlerantwort_verbindungEntfernt(CapturedOutput log)
            throws Exception {
        MvcResult r = streamMitContainerFehler(new IOException("Broken pipe"));

        // nur das "hello" vom Verbindungsaufbau, keine JSON-Fehlermeldung hinterher
        assertThat(r.getResponse().getContentAsString()).doesNotContain("error");
        assertThat(hub.offeneVerbindungen("CC-1")).isZero();
        assertThat(log).doesNotContain("ERROR")
                .doesNotContain("Unerwarteter Fehler")
                .doesNotContain("HttpMessageNotWritableException");
    }

    // Tomcat meldet den Abbruch auch als ClientAbortException; die erkennt
    // Spring nur am Namen, deshalb hier eine gleichnamige Klasse.
    static class ClientAbortException extends IOException {
        ClientAbortException(String msg) { super(msg); }
    }

    @Test
    void clientAbort_ebenfallsLeise(CapturedOutput log) throws Exception {
        MvcResult r = streamMitContainerFehler(new ClientAbortException("java.io.IOException: Connection reset by peer"));

        assertThat(r.getResponse().getContentAsString()).doesNotContain("error");
        assertThat(hub.offeneVerbindungen("CC-1")).isZero();
        assertThat(log).doesNotContain("ERROR").doesNotContain("HttpMessageNotWritableException");
    }

    @Test
    void echterFehlerImStream_bleibtError_ohneSchreibversuch(CapturedOutput log) throws Exception {
        MvcResult r = streamMitContainerFehler(new IOException("Platte voll"));

        assertThat(log).contains("Unerwarteter Fehler").contains("Platte voll")
                .doesNotContain("HttpMessageNotWritableException");
        assertThat(r.getResponse().getContentAsString()).doesNotContain("interner Fehler");
        assertThat(hub.offeneVerbindungen("CC-1")).isZero();
    }

    /** Heartbeat/Push auf eine tote Verbindung: Emitter fliegt raus, kein Fehler. */
    @Test
    void sendenAufToteVerbindung_entferntEmitter_ohneFehler(CapturedOutput log) {
        var emitter = hub.subscribe("CC-2");
        hub.subscribe("CC-2");
        assertThat(hub.offeneVerbindungen("CC-2")).isEqualTo(2);

        emitter.complete(); // jedes weitere send() wirft jetzt
        hub.heartbeat();
        assertThat(hub.offeneVerbindungen("CC-2")).isEqualTo(1);

        hub.publishStamps("CC-2", 3, 0, 10);
        assertThat(hub.offeneVerbindungen("CC-2")).isEqualTo(1);
        assertThat(log).doesNotContain("ERROR");
    }
}
