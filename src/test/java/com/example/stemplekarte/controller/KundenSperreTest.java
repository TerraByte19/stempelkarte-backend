package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.KundenService;
import com.example.stemplekarte.service.PaketService;
import com.example.stemplekarte.service.TarifPruefung;
import com.example.stemplekarte.wallet.WalletNotifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Kundenliste im Dashboard: Stempel setzen, Guthaben setzen und Paket
 * aufladen gingen bei gesperrtem Laden (Zahlung offen bzw. Testphase samt
 * Schonfrist vorbei) einfach weiter - samt Wallet-Push - obwohl der Scanner
 * gesperrt war. Jetzt dieselbe Sperre wie am Scanner (TestVorbei -> 402).
 */
class KundenSperreTest {

    private KundenService kunden;
    private PaketService pakete;
    private WalletNotifier notifier;
    private KundenController controller;
    private Shop shop;
    private Authentication auth;

    @BeforeEach
    void setUp() {
        kunden = mock(KundenService.class);
        pakete = mock(PaketService.class);
        notifier = mock(WalletNotifier.class);
        controller = new KundenController(kunden, notifier, pakete);
        shop = Shop.create("k@test.invalid", "hash", "Café Sperre", 3);
        auth = new UsernamePasswordAuthenticationToken(new JwtAuthFilter.ShopPrincipal(shop), null, List.of());
    }

    private void sperren() {
        shop.setZahlungGesperrtAb(Instant.now().minus(Duration.ofHours(1)));
    }

    @Test
    void gesperrt_stempelSetzen_402() {
        sperren();
        assertThatThrownBy(() -> controller.stempel("CC-1", new KundenController.StempelRequest(5), auth))
                .isInstanceOf(TarifPruefung.TestVorbei.class)
                .hasMessage(TarifPruefung.ZAHLUNG_OFFEN_TEXT);
        verifyNoInteractions(kunden, notifier);
    }

    @Test
    void gesperrt_guthabenSetzen_402() {
        sperren();
        assertThatThrownBy(() -> controller.paket("CC-1", new KundenController.PaketRequest(10), auth))
                .isInstanceOf(TarifPruefung.TestVorbei.class);
        verifyNoInteractions(kunden, notifier);
    }

    @Test
    void gesperrt_aufladen_402() {
        sperren();
        assertThatThrownBy(() -> controller.aufladen("CC-1", auth))
                .isInstanceOf(TarifPruefung.TestVorbei.class);
        verifyNoInteractions(pakete, notifier);
    }

    @Test
    void testphaseSamtSchonfristVorbei_sperrtAuch() {
        shop.setTestBis(Instant.now().minus(Duration.ofDays(Shop.SCHONFRIST_TAGE + 1)));
        assertThatThrownBy(() -> controller.stempel("CC-1", new KundenController.StempelRequest(5), auth))
                .isInstanceOf(TarifPruefung.TestVorbei.class)
                .hasMessage(TarifPruefung.TEST_VORBEI_TEXT);
    }

    @Test
    void nichtGesperrt_stempelSetzenGehtWeiter() {
        CustomerCard cc = mock(CustomerCard.class);
        when(kunden.korrigiereStempel(any(Shop.class), anyString(), anyInt())).thenReturn(cc);
        controller.stempel("CC-1", new KundenController.StempelRequest(5), auth);
        verify(kunden).korrigiereStempel(shop, "CC-1", 5);
        verify(notifier).nachStempelAenderung(cc);
    }
}
