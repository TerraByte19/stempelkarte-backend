package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.RewardService;
import com.example.stemplekarte.wallet.GoogleWalletService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Die Kundenseite zeigte immer eine Kaffeetasse, egal welchen Stempel der
 * Laden gewaehlt hat. Jetzt Symbol oder eigenes Bild der Karte - und nichts
 * vom Laden kommt ungeprueft ins HTML.
 */
class KartenStempelTest {

    private static Card karte(String typ, String symbol, String... bilder) {
        Card c = Card.create(Shop.create("a@test.invalid", "hash", "Testladen", 3), "Karte", "Karte", 10, "1 Eis");
        c.updateDesign(null, typ, symbol, null, null);
        c.setStampIconListe(List.of(bilder));
        return c;
    }

    @Test
    void jedesSymbolHatSeineForm_kaffeeUndUnbekanntesDieTasse() {
        List<String> formen = List.of("star", "heart", "dot", "square").stream()
                .map(s -> LandingController.stempelInhalte(karte("preset", s)).get(0)).toList();
        assertThat(formen).doesNotHaveDuplicates().allMatch(f -> f.startsWith("<svg") && f.endsWith("</svg>"));
        assertThat(LandingController.stempelInhalte(karte("preset", "coffee"))).containsExactly("☕");
        assertThat(LandingController.stempelInhalte(karte("preset", "<script>"))).containsExactly("☕");
    }

    @Test
    void eigeneBilderInReihenfolge_imJsSicherVerpackt() {
        List<String> inhalte = LandingController.stempelInhalte(
                karte("upload", "star", "https://res.cloudinary.com/a.png", "https://res.cloudinary.com/b.png?x='1"));
        assertThat(inhalte).containsExactly("<img src='https://res.cloudinary.com/a.png' alt=''>",
                "<img src='https://res.cloudinary.com/b.png?x=&#39;1' alt=''>");
        assertThat(LandingController.toJsString(inhalte.get(0))).doesNotContain("<");
    }

    @Test
    void nurHttpsBilder_sonstDasSymbol() {
        Card c = karte("upload", "star", "javascript:alert(1)", "http://res.cloudinary.com/a.png",
                "https://x/' onerror='alert(1)", "https://intern@res.cloudinary.com/a.png");
        assertThat(LandingController.stempelInhalte(c)).singleElement().asString().startsWith("<svg");
        // Bild gewaehlt, aber keines da.
        assertThat(LandingController.stempelInhalte(karte("upload", "heart"))).singleElement().asString().startsWith("<svg");
        // Symbol gewaehlt: ein frueher hochgeladenes Bild bleibt weg.
        assertThat(LandingController.stempelInhalte(karte("preset", "coffee", "https://res.cloudinary.com/a.png")))
                .containsExactly("☕");
    }

    /** Beide Wege der Seite: das fertige HTML und das Nachzeichnen im Browser. */
    @Test
    void kundenseiteZeigtDenStempelDerKarte() {
        assertThat(seite(karte("preset", "star")))
                .contains("<div class='stamp filled'><svg viewBox").contains("const stempel = [\"\\u003csvg")
                .doesNotContain("☕").doesNotContain("Karte nicht gefunden");
        assertThat(seite(karte("upload", "star", "https://res.cloudinary.com/a.png", "https://res.cloudinary.com/b.png")))
                .contains("<div class='stamp filled'><img src='https://res.cloudinary.com/a.png' alt=''></div>"
                        + "<div class='stamp filled'><img src='https://res.cloudinary.com/b.png' alt=''></div>"
                        + "<div class='stamp filled'><img src='https://res.cloudinary.com/a.png' alt=''></div>");
        assertThat(seite(karte("preset", "coffee"))).contains("<div class='stamp filled'>☕</div>");
    }

    private static String seite(Card karte) {
        CustomerService kunden = mock(CustomerService.class);
        GoogleWalletService google = mock(GoogleWalletService.class);
        when(google.generateSaveUrl(any())).thenReturn("");
        Customer kunde = mock(Customer.class);
        when(kunde.getName()).thenReturn("Ana");
        CustomerCard cc = CustomerCard.create(kunde, karte);
        cc.addStamp(); cc.addStamp(); cc.addStamp();
        when(kunden.getOrCreateCustomerCard("CUST-1", "CARD-1")).thenReturn(cc);
        return new LandingController(kunden, mock(CardService.class), google, mock(RewardService.class))
                .landingPage("CUST-1", "CARD-1", null).getBody();
    }

    @Test
    void symbolHebtSichVomFeldAb() {
        // Dunkle Karte, weisses Feld: dunkle Stempelfarbe ja, Beige nein.
        assertThat(LandingController.stempelFarbe("#6F4E37", "#4E342E")).isEqualTo("#6F4E37");
        assertThat(LandingController.stempelFarbe("#F2C894", "#4E342E")).isEqualTo("#4E342E");
        // Helle Karte, dunkles Feld: umgekehrt.
        assertThat(LandingController.stempelFarbe("#7A3E55", "#F4A7B9")).isEqualTo("#F4A7B9");
        assertThat(LandingController.stempelFarbe("red;}", "#3C3489")).isEqualTo("#3C3489");
    }
}
