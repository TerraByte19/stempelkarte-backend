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
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Kunden ohne E-Mail: neu entstehen sie nur noch beim Gutschein-Verkauf.
 * Die "Karte ohne Anmeldung" (bis 2026-12-19) hat aber schon welche
 * angelegt - deren Karten muessen weiter gehen.
 *
 * Die Spalte email ist in der Datenbank Pflicht und eindeutig. So ein Kunde
 * traegt deshalb eine erfundene Adresse - und die groesste Gefahr ist, dass
 * irgendwo doch eine Mail an sie geht oder sie in der Kundenliste auftaucht.
 */
class AlteKundenOhneMailTest {

    private final CustomerRepository customerRepo = mock(CustomerRepository.class);
    private final CustomerCardRepository ccRepo = mock(CustomerCardRepository.class);

    private CustomerService dienst(Card card) {
        CardRepository cardRepo = mock(CardRepository.class);
        when(cardRepo.findById(anyString())).thenReturn(Optional.of(card));
        when(ccRepo.save(any(CustomerCard.class))).thenAnswer(i -> i.getArgument(0));
        when(ccRepo.findByCustomerAndCard(any(), any())).thenReturn(Optional.empty());
        when(customerRepo.save(any(Customer.class))).thenAnswer(i -> i.getArgument(0));
        when(customerRepo.findByEmail(anyString())).thenReturn(Optional.empty());
        return new CustomerService(customerRepo, cardRepo, ccRepo, mock(AppleDeviceRepository.class),
                mock(EmailService.class), mock(ScanLogRepository.class));
    }

    private Card karte() {
        Shop shop = mock(Shop.class);
        when(shop.getId()).thenReturn("SHOP-1");
        return Card.create(shop, "Kaffee", "x", 10, "Gratis Kaffee");
    }

    @Test
    void kundeOhneMail_hatPlatzhalterAdresseDieNieAngezeigtWird() {
        Customer a = Customer.createOhneMail();
        Customer b = Customer.createOhneMail();

        assertThat(a.isOhneMail()).isTrue();
        assertThat(a.getEmailAnzeige()).isNull();
        assertThat(a.getEmail()).endsWith(Customer.OHNE_MAIL_ENDUNG);
        // Spalte ist eindeutig: zwei Kunden duerfen nie dieselbe Adresse tragen.
        assertThat(a.getEmail()).isNotEqualTo(b.getEmail());
        assertThat(a.getId()).isNotEqualTo(b.getId());
        // Kein erfundener Name ("Kunde 12345" war dem User zu viel): leer.
        assertThat(a.getName()).isEmpty();
        assertThat(a.hatName()).isFalse();
        assertThat(a.isEmailConfirmed()).isFalse();
        assertThat(a.getConfirmToken()).isNull();
    }

    @Test
    void normalerKunde_bleibtWieBisher() {
        Customer c = Customer.create("Ayşe", "Ayse@Example.com");

        assertThat(c.isOhneMail()).isFalse();
        assertThat(c.getEmailAnzeige()).isEqualTo("ayse@example.com");
    }

    @Test
    void willkommensgeschenk_gibtEsJetztBeiJederAnmeldung() {
        Card card = karte();
        card.updateWillkommen(true, "Erster Kaffee gratis");

        assertThat(dienst(card).registerForCard("A", "a@example.com", "CARD-1", false).isWillkommenOffen()).isTrue();
    }

    @Test
    void platzhalterNameIstKeinVorname() {
        CustomerCard cc = CustomerCard.create(Customer.createOhneMail(), karte());

        assertThat(Platzhalter.fuelle("Danke, {name}! Noch {offen} Stempel.", cc, null))
                .isEqualTo("Danke! Noch 10 Stempel.");
    }

    @Test
    void alterKundeOhneMail_wirdWeiterGestempelt() {
        Card card = karte();
        Customer alt = Customer.createOhneMail();
        CustomerCard vorhanden = CustomerCard.create(alt, card);
        CustomerService dienst = dienst(card);
        when(customerRepo.findById(alt.getId())).thenReturn(Optional.of(alt));
        when(ccRepo.findByCustomerAndCard(alt, card)).thenReturn(Optional.of(vorhanden));

        // NFC und Display (Cookie) holen die Karte ueber diesen Weg.
        assertThat(dienst.getOrCreateCustomerCard(alt.getId(), "CARD-1")).isSameAs(vorhanden);
    }
}
