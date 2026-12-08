package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Abo sofort kuendigen (Konto loeschen). Klappt es bei Stripe nicht, darf
 * der Laden NICHT als gekuendigt gelten - sonst bucht Stripe weiter ab und
 * niemand merkt es. Kennt Stripe das Abo nicht mehr (404), ist es schon weg.
 * Gespeichert wird der Laden hier nicht: das macht KontoLoeschung frisch mit
 * Zeilensperre, sonst schriebe ein veralteter Stand ueber Stripe-Meldungen.
 */
class ZahlungKuendigungTest {

    private StripeApi api;
    private ShopRepository shops;
    private ZahlungService zahlung;
    private Shop shop;

    @BeforeEach
    void aufbau() {
        api = mock(StripeApi.class);
        when(api.bereit()).thenReturn(true);
        shops = mock(ShopRepository.class);
        zahlung = new ZahlungService(api, mock(ZahlungBuchung.class), shops, mock(EmailService.class), mock(BetreiberHinweisService.class),
                mock(ZahlungsmittelAbgleich.class), new ObjectMapper(), "", "", "", "https://app.test");
        shop = Shop.create("k@test.invalid", "hash", "Laden", 3);
        shop.setStripeAbo("sub_1", "active", "MONAT", Instant.now().plus(Duration.ofDays(30)), false);
    }

    @Test
    void laufendesAbo_wirdBeiStripeGeloescht_ohneDenLadenZuSpeichern() {
        assertThat(zahlung.aboSofortKuendigen(shop)).isTrue();
        verify(api).delete("/v1/subscriptions/sub_1");
        verify(shops, never()).save(any());
    }

    @Test
    void stripeKenntEsNichtMehr_giltAlsErledigt() {
        when(api.delete(anyString())).thenThrow(new StripeFehler(404, "resource_missing", "weg"));
        assertThat(zahlung.aboSofortKuendigen(shop)).isTrue();
    }

    @Test
    void stripeFehler_bleibtOffen() {
        when(api.delete(anyString())).thenThrow(new StripeFehler(500, "api_error", "kaputt"));
        assertThat(zahlung.aboSofortKuendigen(shop)).isFalse();
        assertThat(shop.getStripeStatus()).isEqualTo("active");
    }

    @Test
    void ohneAbo_nichtsZuTun() {
        Shop ohne = Shop.create("o@test.invalid", "hash", "Ohne", 3);
        assertThat(zahlung.aboSofortKuendigen(ohne)).isTrue();
        verify(api, never()).delete(anyString());
    }
}
