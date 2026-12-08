package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.security.ApiKeyFilter;
import com.example.stemplekarte.service.ApiV1Service;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.PointsService;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Zweite Schicht hinter dem ApiKeyFilter: Stempeln und Buchen pruefen die
 * Sperre selbst (wie der Scanner, TestVorbei -> 402). Falls eine
 * Pfadvariante oder ein Umbau am Filter vorbeifuehrt, stempelt ein
 * gesperrter Laden trotzdem nicht.
 */
class ApiV1SperreTest {

    private CustomerService customers;
    private PointsService points;
    private WalletNotifier notifier;
    private ApiV1Controller controller;
    private Authentication auth;

    @BeforeEach
    void setUp() {
        customers = mock(CustomerService.class);
        points = mock(PointsService.class);
        notifier = mock(WalletNotifier.class);
        controller = new ApiV1Controller(mock(ApiV1Service.class), customers, points, notifier);
        Shop shop = Shop.create("api@test.invalid", "hash", "Café Sperre", 3);
        shop.setZahlungGesperrtAb(Instant.now().minus(Duration.ofHours(1)));
        auth = new UsernamePasswordAuthenticationToken(new ApiKeyFilter.ApiPrincipal(shop, "Kasse"), null, List.of());
    }

    @Test
    void gesperrt_stempelnWirftTestVorbei() {
        assertThatThrownBy(() -> controller.stamp(new ApiV1Controller.StampRequest("CUST-1", "CARD-1", 1), auth))
                .isInstanceOf(TarifPruefung.TestVorbei.class)
                .hasMessage(TarifPruefung.ZAHLUNG_OFFEN_TEXT);
        verifyNoInteractions(customers, notifier);
    }

    @Test
    void gesperrt_buchenWirftTestVorbei() {
        assertThatThrownBy(() -> controller.points(new ApiV1Controller.PointsRequest("CUST-1", "CARD-1", 500), auth))
                .isInstanceOf(TarifPruefung.TestVorbei.class);
        verifyNoInteractions(points, notifier);
    }
}
