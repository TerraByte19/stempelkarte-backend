package com.example.stemplekarte.service;

import com.example.stemplekarte.model.BetreiberHinweis;
import com.example.stemplekarte.repository.BetreiberHinweisRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Betreiber-Hinweise: jeder wird gespeichert, gemailt wird nur mit
 * BETREIBER_MAIL, und ein Fehler beim Speichern oder Mailen wirft nie.
 */
class BetreiberHinweisServiceTest {

    private BetreiberHinweisRepository liste;
    private EmailService mail;

    @BeforeEach
    void aufbau() {
        liste = mock(BetreiberHinweisRepository.class);
        mail = mock(EmailService.class);
    }

    private BetreiberHinweisService dienst(String betreiberMail) {
        return new BetreiberHinweisService(liste, mail, betreiberMail);
    }

    private BetreiberHinweis gespeichert() {
        ArgumentCaptor<BetreiberHinweis> c = ArgumentCaptor.forClass(BetreiberHinweis.class);
        verify(liste).save(c.capture());
        return c.getValue();
    }

    @Test
    void melden_speichertUndMailtAnDenBetreiber() {
        dienst(" chef@test.de ").melden("FEHLGESCHLAGEN", "SHOP-1", "Café Mond",
                "Abbuchung fehlgeschlagen: Café Mond", "Text");

        BetreiberHinweis h = gespeichert();
        assertThat(h.getId()).startsWith("BH-");
        assertThat(h.getArt()).isEqualTo("FEHLGESCHLAGEN");
        assertThat(h.getShopId()).isEqualTo("SHOP-1");
        assertThat(h.getShopName()).isEqualTo("Café Mond");
        assertThat(h.getBetreff()).isEqualTo("Abbuchung fehlgeschlagen: Café Mond");
        assertThat(h.getText()).isEqualTo("Text");
        assertThat(h.getErstelltAm()).isNotNull();
        assertThat(h.isGelesen()).isFalse();
        verify(mail).sendBetreiberHinweis("chef@test.de", "Abbuchung fehlgeschlagen: Café Mond", "Text");
    }

    @Test
    void melden_ohneBetreiberMail_nurGespeichert() {
        dienst("").melden("BEENDET", "SHOP-1", "Café Mond", "Abo beendet: Café Mond", "Text");
        gespeichert();
        verify(mail, never()).sendBetreiberHinweis(any(), any(), any());

        dienst(null).melden("BEENDET", null, null, "Abo beendet", "Text");
        verify(mail, never()).sendBetreiberHinweis(any(), any(), any());
    }

    @Test
    void melden_speichernScheitert_wirftNicht_undMailtTrotzdem() {
        when(liste.save(any())).thenThrow(new RuntimeException("Datenbank weg"));
        dienst("chef@test.de").melden("ZURUECKGEHOLT", "SHOP-1", "Laden", "Betreff", "Text");
        verify(mail).sendBetreiberHinweis("chef@test.de", "Betreff", "Text");
    }

    @Test
    void melden_mailScheitert_wirftNicht() {
        when(mail.sendBetreiberHinweis(anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("SMTP weg"));
        dienst("chef@test.de").melden("ZURUECKGEHOLT", "SHOP-1", "Laden", "Betreff", "Text");
        gespeichert();
    }

    @Test
    void melden_kuerztZuLangeTexte() {
        dienst("").melden("BEENDET", "SHOP-1", "x".repeat(300), "b".repeat(300), "t".repeat(3000));
        BetreiberHinweis h = gespeichert();
        assertThat(h.getShopName()).hasSize(255);
        assertThat(h.getBetreff()).hasSize(255);
        assertThat(h.getText()).hasSize(2000);
    }

    @Test
    void create_kuerztOhneHalbesZeichen() {
        // Emoji auf Position 254/255: ein Schnitt bei 255 wuerde das Paar trennen.
        String betreff = "b".repeat(254) + "😀" + "rest";
        BetreiberHinweis h = BetreiberHinweis.create("BEENDET", "SHOP-1", "Laden", betreff, "Text");
        assertThat(h.getBetreff()).isEqualTo("b".repeat(254));

        // Passt das ganze Paar hinein, bleibt es erhalten.
        String ganz = "b".repeat(253) + "😀" + "rest";
        assertThat(BetreiberHinweis.create("BEENDET", "SHOP-1", "Laden", ganz, "Text").getBetreff())
                .isEqualTo("b".repeat(253) + "😀");
    }

    @Test
    void gelesen_markiertDenHinweis() {
        BetreiberHinweis h = BetreiberHinweis.create("BEENDET", "SHOP-1", "Laden", "Betreff", "Text");
        when(liste.findById(h.getId())).thenReturn(Optional.of(h));
        dienst("").gelesen(h.getId());
        assertThat(h.isGelesen()).isTrue();
        verify(liste).save(h);
    }

    @Test
    void gelesen_unbekannt_nichtGefunden() {
        when(liste.findById("BH-gibts-nicht")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> dienst("").gelesen("BH-gibts-nicht"))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void alleGelesen_markiertAlleUngelesenen() {
        BetreiberHinweis a = BetreiberHinweis.create("BEENDET", "SHOP-1", "A", "Betreff", "Text");
        BetreiberHinweis b = BetreiberHinweis.create("BEENDET", "SHOP-2", "B", "Betreff", "Text");
        when(liste.sichtbareUngelesene()).thenReturn(List.of(a, b));
        assertThat(dienst("").alleGelesen()).isEqualTo(2);
        assertThat(a.isGelesen()).isTrue();
        assertThat(b.isGelesen()).isTrue();
        verify(liste).saveAll(List.of(a, b));
    }

    // ── Hoechstens einmal am Tag (Fehlversuche am Admin-Login) ──────────

    @Test
    void taeglich_vieleAufrufe_eineMail_auchOhneDatenbank() {
        when(liste.existsByArtAndErstelltAmAfter(any(), any())).thenThrow(new IllegalStateException("DB weg"));
        when(liste.save(any())).thenThrow(new IllegalStateException("DB weg"));
        BetreiberHinweisService d = dienst("chef@test.de");
        for (int i = 0; i < 50; i++) d.meldenHoechstensTaeglich("LOGIN", "Betreff", "Text");
        verify(mail).sendBetreiberHinweis("chef@test.de", "Betreff", "Text");
    }

    /** Nach einem Neustart weiss nur die Datenbank, dass heute schon gemeldet wurde. */
    @Test
    void taeglich_nachNeustart_keineZweiteMail() {
        when(liste.existsByArtAndErstelltAmAfter(org.mockito.ArgumentMatchers.eq("LOGIN"), any())).thenReturn(true, false);
        BetreiberHinweisService d = dienst("chef@test.de");
        d.meldenHoechstensTaeglich("LOGIN", "Betreff", "Text");
        verify(mail, never()).sendBetreiberHinweis(any(), any(), any());
        // Ist der alte Hinweis aelter als ein Tag, kommt der naechste.
        d.meldenHoechstensTaeglich("LOGIN", "Betreff", "Text");
        verify(mail).sendBetreiberHinweis("chef@test.de", "Betreff", "Text");
    }
}
