package com.example.stemplekarte.controller;

import com.example.stemplekarte.wallet.WalletVorschau;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Was das Handy beim Oeffnen des Links bekommt: Apple den Pass mit genau dem
 * Typ, bei dem Safari "Hinzufuegen" anbietet; Google eine Weiterleitung.
 * Nie zwischengespeichert (der Link gilt nur zehn Minuten).
 */
class WalletVorschauAbholenTest {

    private final WalletVorschau vorschau = mock(WalletVorschau.class);
    private final WalletVorschauController controller = new WalletVorschauController(vorschau);

    @Test
    void apple_pkpassMitRichtigemTyp() {
        when(vorschau.abholen(eq("tok"), any())).thenReturn(Optional.of(
                new WalletVorschau.Abholung(new byte[] {1, 2}, "stampit-test-Laden.pkpass", null)));

        var antwort = controller.abholen("tok");

        assertThat(antwort.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(antwort.getHeaders().getContentType().toString()).isEqualTo("application/vnd.apple.pkpass");
        assertThat(antwort.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                .isEqualTo("attachment; filename=\"stampit-test-Laden.pkpass\"");
        assertThat(antwort.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat((byte[]) antwort.getBody()).containsExactly(1, 2);
    }

    @Test
    void google_weiterleitung() {
        when(vorschau.abholen(eq("tok"), any())).thenReturn(Optional.of(
                new WalletVorschau.Abholung(null, null, "https://pay.google.com/gp/v/save/abc")));

        var antwort = controller.abholen("tok");

        assertThat(antwort.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(antwort.getHeaders().getLocation()).hasToString("https://pay.google.com/gp/v/save/abc");
        assertThat(antwort.getHeaders().getCacheControl()).isEqualTo("no-store");
    }

    @Test
    void abgelaufen_hinweisseite404() {
        when(vorschau.abholen(any(), any())).thenReturn(Optional.empty());

        var antwort = controller.abholen("weg");

        assertThat(antwort.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(antwort.getHeaders().getContentType().toString()).startsWith("text/html");
        assertThat((String) antwort.getBody()).contains("Link abgelaufen");
    }
}
