package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.ScanLogRepository;
import com.example.stemplekarte.repository.ShopRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Stempel setzen, Guthaben setzen und Paket aufladen von Hand gingen bei
 * gesperrtem Laden (Zahlung offen bzw. Testphase samt Schonfrist vorbei)
 * einfach weiter - samt Wallet-Push - obwohl der Scanner gesperrt war.
 * Die Sperre sitzt im Dienst, damit sie fuer JEDEN Aufrufer gilt:
 * Kundenliste des Inhabers und Filial-Korrektur (FilialKorrekturService).
 * Gleiche Ausnahme wie am Scanner: TestVorbei -> 402.
 */
class KundenSperreTest {

    private CustomerCardRepository ccRepo;
    private KundenService kunden;
    private PaketService pakete;
    private Shop shop;

    @BeforeEach
    void setUp() {
        ccRepo = mock(CustomerCardRepository.class);
        when(ccRepo.save(any())).thenAnswer(a -> a.getArgument(0));
        kunden = new KundenService(ccRepo, mock(AppleDeviceRepository.class),
                mock(ScanLogRepository.class), mock(ShopRepository.class));
        pakete = new PaketService(mock(CardRepository.class), ccRepo, mock(CustomerService.class));
        shop = Shop.create("k@test.invalid", "hash", "Café Sperre", 3);
    }

    private CustomerCard karte(Card card) {
        Customer c = mock(Customer.class);
        when(c.getId()).thenReturn("CUST-1");
        CustomerCard cc = CustomerCard.create(c, card);
        when(ccRepo.findById(cc.getId())).thenReturn(Optional.of(cc));
        return cc;
    }

    private void sperren() {
        shop.setZahlungGesperrtAb(Instant.now().minus(Duration.ofHours(1)));
    }

    @Test
    void gesperrt_stempelSetzen_wirftTestVorbei() {
        CustomerCard cc = karte(Card.create(shop, "Kaffee", "10", 10, "1 Kaffee"));
        sperren();
        assertThatThrownBy(() -> kunden.korrigiereStempel(shop, cc.getId(), 5))
                .isInstanceOf(TarifPruefung.TestVorbei.class)
                .hasMessage(TarifPruefung.ZAHLUNG_OFFEN_TEXT);
        assertThat(cc.getStamps()).isZero();
        verify(ccRepo, never()).save(any());
    }

    @Test
    void gesperrt_guthabenSetzen_wirftTestVorbei() {
        CustomerCard cc = karte(Card.createPackage(shop, "10er", "10 Besuche", 10, "Besuche"));
        sperren();
        assertThatThrownBy(() -> kunden.korrigierePaket(shop, cc.getId(), 10))
                .isInstanceOf(TarifPruefung.TestVorbei.class);
        verify(ccRepo, never()).save(any());
    }

    @Test
    void gesperrt_aufladen_wirftTestVorbei() {
        CustomerCard cc = karte(Card.createPackage(shop, "10er", "10 Besuche", 10, "Besuche"));
        sperren();
        assertThatThrownBy(() -> pakete.aufladen(shop, cc.getId()))
                .isInstanceOf(TarifPruefung.TestVorbei.class);
        verify(ccRepo, never()).save(any());
    }

    @Test
    void testphaseSamtSchonfristVorbei_sperrtMitPassendemText() {
        CustomerCard cc = karte(Card.create(shop, "Kaffee", "10", 10, "1 Kaffee"));
        shop.setTestBis(Instant.now().minus(Duration.ofDays(Shop.SCHONFRIST_TAGE + 1)));
        assertThatThrownBy(() -> kunden.korrigiereStempel(shop, cc.getId(), 5))
                .isInstanceOf(TarifPruefung.TestVorbei.class)
                .hasMessage(TarifPruefung.TEST_VORBEI_TEXT);
    }

    @Test
    void nichtGesperrt_stempelSetzenGehtWeiter() {
        CustomerCard cc = karte(Card.create(shop, "Kaffee", "10", 10, "1 Kaffee"));
        assertThat(kunden.korrigiereStempel(shop, cc.getId(), 5).getStamps()).isEqualTo(5);
    }
}
