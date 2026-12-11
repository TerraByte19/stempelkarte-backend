package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Wettlauf gegen eine Meldung von Stripe, mit echter Datenbank und echten
 * Transaktionen: kommt waehrend des Laufs ein neues Abo herein, bleibt der
 * neue Stand erhalten - der Lauf speichert nie den alten.
 */
@DataJpaTest(properties = {"stempelkarte.loeschung.aktiv=true"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({LadenLoeschService.class, LadenLoeschung.class, LadenLoeschWettlaufTest.Konfig.class})
class LadenLoeschWettlaufTest {

    @TestConfiguration
    static class Konfig {
        @Bean
        TransactionTemplate transactionTemplate(PlatformTransactionManager m) { return new TransactionTemplate(m); }
    }

    private static final Instant ENDE = Instant.parse("2027-01-31T23:00:00Z");
    private static final Instant MAIL_TAG = ENDE.plus(Duration.ofDays(23)).plus(Duration.ofHours(11));

    @Autowired private LadenLoeschService dienst;
    @Autowired private ShopRepository shops;
    @Autowired private TransactionTemplate tx;
    @MockitoBean private EmailService mail;
    @MockitoBean private BetreiberHinweisService hinweise;

    private String shopId;

    @AfterEach
    void aufraeumen() {
        if (shopId != null) shops.deleteById(shopId);
    }

    private Shop gekuendigt() {
        Shop s = Shop.create("wettlauf@laden.test", "hash", "Laden", 3);
        s.setPaidUntil(LocalDate.of(2027, 1, 31));
        s.setStripeAbo("sub_alt", "canceled", "MONAT", ENDE, false);
        s.setZahlungGesperrtAb(ENDE, Shop.SPERRE_ENDE);
        s = shops.save(s);
        shopId = s.getId();
        return s;
    }

    /** Was ZahlungBuchung bei einem neuen Abo tut, in eigener Transaktion. */
    private void neuesAboVonStripe() {
        tx.executeWithoutResult(st -> {
            Shop s = shops.ladeMitSperre(shopId).orElseThrow();
            s.setStripeAbo("sub_neu", "active", "MONAT", ENDE.plus(Duration.ofDays(60)), false);
            s.setZahlungGesperrtAb(null);
            shops.save(s);
        });
    }

    @Test
    void neuesAboWaehrendDerMail_neuerStandBleibt_keinVermerk() {
        gekuendigt();
        // Die Meldung kommt genau zwischen Pruefen und Vermerken.
        when(mail.sendLoeschHinweisMail(any(), anyString(), anyString(), anyInt(), anyString(), anyString(), anyBoolean()))
                .thenAnswer(i -> {
                    neuesAboVonStripe();
                    return true;
                });

        LadenLoeschService.Bericht b = dienst.lauf(MAIL_TAG);

        Shop danach = shops.findById(shopId).orElseThrow();
        assertThat(b.mails()).isEmpty();
        assertThat(danach.getStripeSubscriptionId()).isEqualTo("sub_neu");
        assertThat(danach.getStripeStatus()).isEqualTo("active");
        assertThat(danach.getZahlungGesperrtAb()).isNull();
        assertThat(danach.getVertragEndeAm()).isNull();
        assertThat(danach.getLoeschMailAm()).isNull();
    }

    @Test
    void ohneWettlauf_vermerkGesetzt_restDesStandsUnveraendert() {
        gekuendigt();
        when(mail.sendLoeschHinweisMail(any(), anyString(), anyString(), anyInt(), anyString(), anyString(), anyBoolean()))
                .thenReturn(true);

        assertThat(dienst.lauf(MAIL_TAG).mails()).containsExactly(shopId);

        Shop danach = shops.findById(shopId).orElseThrow();
        assertThat(danach.getLoeschMailAm()).isEqualTo(MAIL_TAG);
        assertThat(danach.getVertragEndeAm()).isEqualTo(ENDE);
        assertThat(danach.getStripeStatus()).isEqualTo("canceled");
    }
}
