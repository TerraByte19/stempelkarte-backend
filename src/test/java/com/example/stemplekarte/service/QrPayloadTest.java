package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.repository.CustomerCardRepository;
import org.junit.jupiter.api.Test;

import java.util.NoSuchElementException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Kurzer QR "SK:<Kundenkarte>" und der alte lange bleiben beide lesbar. */
class QrPayloadTest {

    private final CustomerCardRepository repo = mock(CustomerCardRepository.class);

    private CustomerCard karte() {
        Customer kunde = mock(Customer.class);
        when(kunde.getId()).thenReturn("CUST-1");
        Card card = mock(Card.class);
        when(card.getId()).thenReturn("CARD-1");
        CustomerCard cc = mock(CustomerCard.class);
        when(cc.getId()).thenReturn("CC-1A2B3C4D");
        when(cc.getCustomer()).thenReturn(kunde);
        when(cc.getCard()).thenReturn(card);
        return cc;
    }

    @Test
    void kurz_istKleinUndFindetDieKarte() {
        CustomerCard cc = karte();
        String inhalt = QrPayload.fuer(cc);
        assertThat(inhalt).isEqualTo("SK:CC-1A2B3C4D");
        // Nur Grossbuchstaben, Ziffern und ":-": QR im Alphanumerik-Modus, kleinste Stufe.
        assertThat(inhalt).matches("[0-9A-Z:-]+");

        when(repo.findById("CC-1A2B3C4D")).thenReturn(Optional.of(cc));
        assertThat(QrPayload.parse(inhalt, repo)).isEqualTo(new QrPayload("CUST-1", "CARD-1"));
        // Handscanner mit Leerzeichen oder kleinem Praefix.
        assertThat(QrPayload.parse("  sk:CC-1A2B3C4D\n", repo)).isEqualTo(new QrPayload("CUST-1", "CARD-1"));
    }

    @Test
    void lang_wirdWeiterGelesen_ohneDatenbank() {
        assertThat(QrPayload.parse("{\"cid\":\"CUST-9\",\"cardId\":\"CARD-9\"}", repo))
                .isEqualTo(new QrPayload("CUST-9", "CARD-9"));
        verify(repo, never()).findById(anyString());
    }

    private static final String CODE = "a-_9".repeat(10) + "xyz";

    /** Guthabenkarte: nur zahlCode liest die Form, alle anderen Wege sagen klar ab und fragen nichts nach. */
    @Test
    void zahlcode_nurEinWegLiestIhn() {
        String inhalt = QrPayload.fuerGuthaben(CODE);
        assertThat(inhalt).isEqualTo("SG:" + CODE);
        // Nur der Vorsatz ist egal, der Code bleibt Zeichen fuer Zeichen.
        for (String vorsatz : new String[]{"  sg:", "Sg:", "sG: "}) {
            assertThat(QrPayload.zahlCode(vorsatz + CODE + "\n")).isEqualTo(CODE);
        }
        assertThat(QrPayload.zahlCode("sg:" + CODE.toUpperCase())).isEqualTo(CODE.toUpperCase());
        assertThat(QrPayload.zahlCode("SK:CC-1A2B3C4D")).isNull();
        assertThat(QrPayload.zahlCode(null)).isNull();
        for (String kaputt : new String[]{"SG:", "SG:kurz", inhalt + "x", "x " + inhalt, "SG:" + CODE.replace('a', '/')}) {
            assertThatThrownBy(() -> QrPayload.zahlCode(kaputt)).as(kaputt).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Ungueltiger QR-Code");
        }
        for (String s : new String[]{inhalt, " sg:" + CODE, "{\"cid\":\"" + inhalt + "\"}", "{" + inhalt}) {
            for (org.assertj.core.api.ThrowableAssert.ThrowingCallable r : java.util.List.<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
                    () -> QrPayload.parse(s, repo), () -> QrPayload.parse(s), () -> QrPayload.kurzeId(s))) {
                assertThatThrownBy(r).isInstanceOf(IllegalArgumentException.class).hasMessage(GuthabenRegeln.NICHT_STEMPELN);
            }
        }
        verify(repo, never()).findById(anyString());
    }

    @Test
    void maskiert_nimmtNurDenZahlcodeHeraus() {
        for (String s : new String[]{"SG:" + CODE, "sg: " + CODE, "Sg:" + CODE, "sG:" + CODE, "SG:\n" + CODE, "x{\"a\":\"SG:" + CODE + "\"}"}) {
            assertThat(QrPayload.maskiert(s)).contains("SG:***").doesNotContain(CODE);
        }
        for (String s : new String[]{"SK:CC-1A2B3C4D", "{\"cid\":\"CUST-9\",\"cardId\":\"CARD-9\"}", "", null}) {
            assertThat(QrPayload.maskiert(s)).isEqualTo(s);
        }
    }

    /** Ohne "SG:" ist der Code genauso Geld: im Log nur "***", die laengste echte ID bleibt lesbar. */
    @Test
    void maskiert_auchDenNacktenZahlcode() {
        for (String s : new String[]{CODE, " " + CODE + "\n", CODE + "x", "x" + CODE, "{\"cid\":\"" + CODE + "\"}", "SK:" + CODE}) {
            assertThat(QrPayload.maskiert(s)).as(s).contains("***").doesNotContain(CODE.substring(1, 42));
        }
        String kunde = "{\"cid\":\"CUST-" + java.util.UUID.randomUUID().toString().toUpperCase() + "\",\"cardId\":\"CARD-1A2B3C4D\"}";
        assertThat(QrPayload.maskiert(kunde)).isEqualTo(kunde);
    }

    /**
     * Der JSON-Leser zitiert in seiner Meldung die Eingabe. Die Meldung geht
     * als 400 an den Scanner, deshalb ein fester Text ohne Eingabe und ohne Parserdetails.
     */
    @Test
    void unlesbar_festeMeldungOhneEingabe() {
        for (String s : new String[]{CODE, "kein json", "{\"cid\":", "[1,2", "SK"}) {
            assertThatThrownBy(() -> QrPayload.parse(s)).as(s).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(QrPayload.UNGUELTIG);
            assertThatThrownBy(() -> QrPayload.parse(s, repo)).as(s).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(QrPayload.UNGUELTIG);
        }
    }

    @Test
    void guthabenkarte_bekommtNieDieKartennummerInDenQr() {
        CustomerCard cc = karte();
        when(cc.getCard().isBalance()).thenReturn(true);
        assertThatThrownBy(() -> QrPayload.fuer(cc)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void kurz_unbekanntOderKaputt() {
        when(repo.findById("CC-00000000")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> QrPayload.parse("SK:CC-00000000", repo))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> QrPayload.parse("SK:", repo))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QrPayload.parse("SK:{\"x\":1}", repo))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QrPayload.parse("hallo", repo))
                .isInstanceOf(IllegalArgumentException.class);
        verify(repo, never()).findById("");
    }
}
