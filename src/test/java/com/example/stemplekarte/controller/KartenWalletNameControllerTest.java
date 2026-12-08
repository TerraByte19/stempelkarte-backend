package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.wallet.CloudinaryService;
import com.example.stemplekarte.wallet.GoogleWalletService;
import com.example.stemplekarte.wallet.KartenPaesseAuffrischer;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Wallet-Name ueber PUT /cards/{id}/design: speichern, zurueckgeben,
 * zu lang = 400 (IllegalArgumentException -> GlobalExceptionHandler), und
 * nur bei echter Aenderung die iPhones auffrischen.
 */
class KartenWalletNameControllerTest {

    private final CardService cardService = mock(CardService.class);
    private final KartenPaesseAuffrischer auffrischer = mock(KartenPaesseAuffrischer.class);
    private final GoogleWalletService google = mock(GoogleWalletService.class);
    private final StampDesignController controller = new StampDesignController(
            mock(ShopRepository.class), cardService,
            mock(CloudinaryService.class), google, auffrischer);

    private final Card card = Card.create(ladenMock(), "Brotkarte", "Brot", 10, "1 Brot gratis");

    private static Shop ladenMock() {
        Shop shop = mock(Shop.class);
        when(shop.getName()).thenReturn("BackBaron");
        return shop;
    }

    private Authentication auth() {
        when(cardService.getByIdAndShop(anyString(), any())).thenReturn(card);
        Authentication auth = mock(Authentication.class);
        when(auth.getPrincipal()).thenReturn(new JwtAuthFilter.ShopPrincipal(mock(Shop.class)));
        return auth;
    }

    private static StampDesignController.DesignRequest mitName(String walletName) {
        return new StampDesignController.DesignRequest(
                null, null, null, null, null, null, null, null, null, walletName);
    }

    @Test
    void neuerName_wirdGespeichertZurueckgegebenUndAufgefrischt() {
        Map<String, Object> antwort = controller.updateCardDesign("CARD-1",
                mitName(" BackBaron Wittenau "), auth());

        assertThat(card.getWalletName()).isEqualTo("BackBaron Wittenau");
        assertThat(antwort).containsEntry("walletName", "BackBaron Wittenau");
        // Apple direkt nach dem Speichern, vor Google: wirft Google, ist
        // updatedAt trotzdem schon oben.
        var reihenfolge = inOrder(cardService, auffrischer, google);
        reihenfolge.verify(cardService).save(card);
        reihenfolge.verify(auffrischer).auffrischen(card);
        reihenfolge.verify(google).refreshClassForCard(card);
    }

    @Test
    void googleWirft_appleIstSchonAufgefrischt() {
        org.mockito.Mockito.doThrow(new RuntimeException("Google weg")).when(google).refreshClassForCard(any());
        Authentication auth = auth();

        assertThatThrownBy(() -> controller.updateCardDesign("CARD-1", mitName("BackBaron Wittenau"), auth))
                .hasMessageContaining("Google weg");

        verify(auffrischer).auffrischen(card);
    }

    @Test
    void gleicherName_keinPush() {
        card.updateWalletName("BackBaron Wittenau");
        controller.updateCardDesign("CARD-1", mitName("BackBaron Wittenau"), auth());

        verify(cardService).save(card);
        verify(auffrischer, never()).auffrischen(any());
    }

    @Test
    void feldFehlt_namBleibtUnveraendert() {
        card.updateWalletName("BackBaron Wittenau");
        Map<String, Object> antwort = controller.updateCardDesign("CARD-1", mitName(null), auth());

        assertThat(card.getWalletName()).isEqualTo("BackBaron Wittenau");
        assertThat(antwort).containsEntry("walletName", "BackBaron Wittenau");
        verify(auffrischer, never()).auffrischen(any());
    }

    @Test
    void leer_zurueckZumLadennamen_mitPush() {
        card.updateWalletName("BackBaron Wittenau");
        Map<String, Object> antwort = controller.updateCardDesign("CARD-1", mitName(""), auth());

        assertThat(card.getWalletName()).isNull();
        assertThat(antwort).containsEntry("walletName", "");
        verify(auffrischer).auffrischen(card);
    }

    @Test
    void zuLang_wirdAbgelehntUndNichtsGespeichert() {
        Authentication auth = auth();
        StampDesignController.DesignRequest req = new StampDesignController.DesignRequest(
                "grid", null, null, null, null, "#000000", null, null, null,
                "x".repeat(21));

        assertThatThrownBy(() -> controller.updateCardDesign("CARD-1", req, auth))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("höchstens 20 Zeichen");

        // Vor jeder Aenderung geprueft: auch das Design bleibt wie es war.
        assertThat(card.getWalletStyle()).isEqualTo("number");
        assertThat(card.getWalletName()).isNull();
        verify(cardService, never()).save(any());
        verify(auffrischer, never()).auffrischen(any());
    }
}
