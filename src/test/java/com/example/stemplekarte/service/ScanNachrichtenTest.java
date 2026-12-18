package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ScanNachrichtenTest {

    @Test
    void moment() {
        assertThat(ScanNachrichten.nachStempel(8, 10, false, false)).isEqualTo(ScanNachrichten.Moment.NOCH_ZWEI);
        assertThat(ScanNachrichten.nachStempel(9, 10, false, false)).isEqualTo(ScanNachrichten.Moment.NOCH_EINS);
        assertThat(ScanNachrichten.nachStempel(7, 10, false, false)).isNull();
        assertThat(ScanNachrichten.nachStempel(10, 10, true, false)).isEqualTo(ScanNachrichten.Moment.VOLL);
        assertThat(ScanNachrichten.nachStempel(0, 10, true, true)).isEqualTo(ScanNachrichten.Moment.EINGELOEST);
        assertThat(ScanNachrichten.nachStempel(0, 10, false, true)).isEqualTo(ScanNachrichten.Moment.EINGELOEST);
        // Ziel 2: kein "noch 2", erster Stempel = "noch 1"
        assertThat(ScanNachrichten.nachStempel(0, 2, false, false)).isNull();
        assertThat(ScanNachrichten.nachStempel(1, 2, false, false)).isEqualTo(ScanNachrichten.Moment.NOCH_EINS);
    }

    @Test
    void standardUndEigeneTexte_mitPraemie() {
        Card card = mock(Card.class);
        when(card.getRewardText()).thenReturn("1 Kaffee gratis");
        when(card.getScanNachrichten()).thenReturn(new String[] {"Fast da!", null, null, null, null, null, null, null});
        ScanNachrichten.Nachricht n = ScanNachrichten.fuer(card, ScanNachrichten.Moment.NOCH_ZWEI, "de");
        assertThat(n.titel()).isEqualTo("Fast da!");
        assertThat(n.text()).isEqualTo("Dann gibt es 1 Kaffee gratis.");
        assertThat(ScanNachrichten.fuer(card, ScanNachrichten.Moment.VOLL, "en").text())
                .isEqualTo("Redeem your reward on your next visit.");
        assertThat(ScanNachrichten.fuer(card, ScanNachrichten.Moment.EINGELOEST, "tr").text())
                .contains("1 Kaffee gratis");
    }

    @Test
    void ohnePraemientext_wort() {
        Card card = mock(Card.class);
        when(card.getRewardText()).thenReturn(" ");
        when(card.getScanNachrichten()).thenReturn(new String[8]);
        assertThat(ScanNachrichten.fuer(card, ScanNachrichten.Moment.NOCH_ZWEI, "de").text()).isEqualTo("Dann gibt es Prämie.");
    }

    @Test
    void pruefen_leerWirdNull_steuerzeichenRaus_laengen() {
        String[] aus = ScanNachrichten.pruefe(new String[] {"  ", " Hallo\n  du ", null, "x", null, null, null, null});
        assertThat(aus[0]).isNull();
        assertThat(aus[1]).isEqualTo("Hallo du");
        assertThat(aus[3]).isEqualTo("x");
        // Familien-Emoji bleibt zusammen (Zero-Width-Joiner)
        String familie = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67";
        assertThat(ScanNachrichten.pruefe(new String[] {familie, null, null, null, null, null, null, null})[0])
                .isEqualTo(familie);
        assertThatThrownBy(() -> ScanNachrichten.pruefe(new String[] {"a".repeat(61), null, null, null, null, null, null, null}))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("60");
        assertThatThrownBy(() -> ScanNachrichten.pruefe(new String[] {null, "a".repeat(161), null, null, null, null, null, null}))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("160");
        assertThat(ScanNachrichten.pruefe(new String[] {"a".repeat(60), "b".repeat(160), null, null, null, null, null, null})[0])
                .hasSize(60);
    }

    @Test
    void karte_speichertUndFeier() {
        Card card = Card.createMember(mock(com.example.stemplekarte.model.Shop.class), "Test", "");
        assertThat(card.isScanFeier()).isTrue();
        card.updateScanNachrichten(new String[] {"a", "b", null, null, null, null, "g", "h"}, false);
        assertThat(card.getScanNachrichten()).containsExactly("a", "b", null, null, null, null, "g", "h");
        assertThat(card.isScanFeier()).isFalse();
        assertThat(ScanNachrichten.alsMap(card)).containsEntry("noch2Titel", "a").containsEntry("eingeloestText", "h")
                .containsEntry("vollTitel", null);
    }
}
