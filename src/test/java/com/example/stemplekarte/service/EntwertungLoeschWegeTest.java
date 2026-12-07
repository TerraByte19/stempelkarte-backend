package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.ScanLogRepository;
import com.example.stemplekarte.wallet.WalletEntwertung;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Die beiden anderen Loeschwege rufen die Wallet-Entwertung: DSGVO-Loeschung
 * eines Kunden und "Karte loeschen" (deaktivieren) im Dashboard. Der dritte,
 * Laden loeschen, steht in WalletEntwertungTest gegen die Datenbank.
 *
 * Vorher loeschte die DSGVO-Loeschung die Registrierungen sofort, und eine
 * deaktivierte Karte lag unveraendert mit QR-Code in der Wallet.
 */
class EntwertungLoeschWegeTest {

    @Test
    void dsgvoLoeschung_grabsteinVorDemLoeschen_registrierungMitIphoneBleibt() {
        CustomerRepository customers = mock(CustomerRepository.class);
        CustomerCardRepository customerCards = mock(CustomerCardRepository.class);
        AppleDeviceRepository devices = mock(AppleDeviceRepository.class);
        CustomerService dienst = new CustomerService(customers, mock(CardRepository.class), customerCards,
                devices, mock(EmailService.class), mock(ScanLogRepository.class));
        WalletEntwertung entwertung = mock(WalletEntwertung.class);
        dienst.entwertung(entwertung);

        Customer k = Customer.create("Kunde", "k@test.de");
        Card card = Card.create(Shop.create("l@test.de", "hash", "Laden", 3), "Karte", "x", 10, "Kaffee");
        CustomerCard mitIphone = CustomerCard.create(k, card);
        CustomerCard ohne = CustomerCard.create(k, card);
        when(customers.findById(k.getId())).thenReturn(Optional.of(k));
        when(customerCards.findByCustomer(k)).thenReturn(List.of(mitIphone, ohne));
        when(entwertung.vorLoeschenDsgvo(any())).thenReturn(Set.of(mitIphone.getId()));

        dienst.deleteCustomerData(k.getId());

        var reihenfolge = inOrder(entwertung, customerCards);
        // DSGVO-Weg: kuerzere Frist (30 statt 90 Tage), nicht der Weg fuer Laeden.
        reihenfolge.verify(entwertung).vorLoeschenDsgvo(List.of(mitIphone, ohne));
        reihenfolge.verify(customerCards).deleteAll(List.of(mitIphone, ohne));
        verify(devices, never()).deleteBySerialNumber(mitIphone.getId());
        verify(devices).deleteBySerialNumber(ohne.getId());
        verify(entwertung, never()).vorLoeschen(any());
    }

    @Test
    void karteDeaktivieren_entwertetEinmal() {
        CardRepository cards = mock(CardRepository.class);
        CardService dienst = new CardService(cards);
        WalletEntwertung entwertung = mock(WalletEntwertung.class);
        dienst.entwertung(entwertung);
        Shop shop = Shop.create("l@test.de", "hash", "Laden", 3);
        Card card = Card.create(shop, "Karte", "x", 10, "Kaffee");
        when(cards.findById(card.getId())).thenReturn(Optional.of(card));

        dienst.deactivate(card.getId(), shop);
        // Zweiter Klick auf eine schon geloeschte Karte: kein zweiter Push.
        dienst.deactivate(card.getId(), shop);

        assertThat(card.isActive()).isFalse();
        verify(entwertung).karteDeaktiviert(card);
    }
}
