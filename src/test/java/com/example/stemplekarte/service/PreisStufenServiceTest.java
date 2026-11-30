package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.ShopRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Mehr als 200 Kundenkarten: Datum fuer den hoeheren Preis und eine Mail, genau einmal. */
class PreisStufenServiceTest {

    // 12:00 Uhr Berlin am 29.11.2026
    private static final Instant MITTAG = Instant.parse("2026-11-29T11:00:00Z");
    private static final LocalDate ERSTER = LocalDate.of(2026, 12, 1);

    private ShopRepository repo;
    private CustomerCardRepository karten;
    private EmailService mail;
    private PreisStufenService dienst;
    private Shop shop;

    @BeforeEach
    void aufbau() {
        repo = mock(ShopRepository.class);
        karten = mock(CustomerCardRepository.class);
        mail = mock(EmailService.class);
        dienst = new PreisStufenService(repo, karten, mail, true, "https://app.example.de/, https://zwei.example.de");
        shop = Shop.create("laden@example.de", "hash", "Laden", 3);
        shop.setTestBis(null);   // zahlender Laden
        when(repo.findAll()).thenReturn(List.of(shop));
        when(karten.countByCard_Shop(shop)).thenReturn(201);
        when(mail.sendPreisStufeMail(any(), any(), anyLong(), anyString())).thenReturn(true);
    }

    @Test
    void ueber200_datumAmErstenDesFolgemonats_undEineMail() {
        assertThat(dienst.lauf(MITTAG)).isEqualTo(1);
        assertThat(shop.getPreisHoeherAb()).isEqualTo(ERSTER);
        verify(mail).sendPreisStufeMail(shop, ERSTER, 201L, "https://app.example.de/profil");
        verify(repo).save(shop);
        // Zweiter Lauf: nichts mehr.
        assertThat(dienst.lauf(MITTAG.plus(Duration.ofDays(1)))).isZero();
        verify(mail, times(1)).sendPreisStufeMail(any(), any(), anyLong(), anyString());
    }

    @Test
    void genau200_nichts() {
        when(karten.countByCard_Shop(shop)).thenReturn(200);
        assertThat(dienst.lauf(MITTAG)).isZero();
        assertThat(shop.getPreisHoeherAb()).isNull();
        verify(mail, never()).sendPreisStufeMail(any(), any(), anyLong(), anyString());
    }

    @Test
    void festerPreis_filiale_kette_demo_gesperrt_nichts() {
        shop.setFesterPreisCent(2900);
        assertThat(dienst.lauf(MITTAG)).isZero();
        shop.setFesterPreisCent(null);

        shop.setMaxOrte(1);
        assertThat(dienst.lauf(MITTAG)).isZero();
        shop.setMaxOrte(0);

        shop.setTarif(Tarif.KETTE);
        assertThat(dienst.lauf(MITTAG)).isZero();
        shop.setTarif(Tarif.PRO);

        shop.setDemo(true);
        assertThat(dienst.lauf(MITTAG)).isZero();
        shop.setDemo(false);

        shop.setActive(false);
        assertThat(dienst.lauf(MITTAG)).isZero();

        assertThat(shop.getPreisHoeherAb()).isNull();
        verify(mail, never()).sendPreisStufeMail(any(), any(), anyLong(), anyString());
    }

    @Test
    void nachts_nichts() {
        assertThat(dienst.lauf(Instant.parse("2026-11-29T22:00:00Z"))).isZero();   // 23 Uhr Berlin
        assertThat(shop.getPreisHoeherAb()).isNull();
    }

    @Test
    void mailAbgelehnt_keinDatum_naechsterLaufVersuchtWieder() {
        when(mail.sendPreisStufeMail(any(), any(), anyLong(), anyString())).thenReturn(false);
        assertThat(dienst.lauf(MITTAG)).isZero();
        assertThat(shop.getPreisHoeherAb()).isNull();
        when(mail.sendPreisStufeMail(any(), any(), anyLong(), anyString())).thenReturn(true);
        assertThat(dienst.lauf(MITTAG.plus(Duration.ofHours(6)))).isEqualTo(1);
        assertThat(shop.getPreisHoeherAb()).isEqualTo(ERSTER);
    }

    @Test
    void inDerTestphase_datumOhneMail() {
        shop.setTestBis(MITTAG.plus(Duration.ofDays(10)));
        assertThat(dienst.lauf(MITTAG)).isEqualTo(1);
        assertThat(shop.getPreisHoeherAb()).isEqualTo(ERSTER);
        verify(mail, never()).sendPreisStufeMail(any(), any(), anyLong(), anyString());
    }

    @Test
    void inDerTestphase_mailNochVorDerVorbeiMail_datumOhneMail_unddieTestMailNenntDenHoeherenPreis() {
        shop.setTestBis(MITTAG.plus(Duration.ofDays(5)));
        assertThat(dienst.lauf(MITTAG)).isEqualTo(1);
        verify(mail, never()).sendPreisStufeMail(any(), any(), anyLong(), anyString());
        // Die naechste Testmail nennt schon 49 EUR (Datum liegt noch in der Zukunft).
        assertThat(TestphaseErinnerungService.preisText(shop, LocalDate.of(2026, 11, 29)))
                .isEqualTo("49 € im Monat");
    }

    @Test
    void inDerSchonfrist_mailStufeVorbeiSchonVerschickt_bekommtDiePreisMail() {
        shop.setTestBis(MITTAG.minus(Duration.ofDays(2)));
        shop.setTestMailStufe(TestphaseErinnerungService.STUFE_VORBEI);
        assertThat(dienst.lauf(MITTAG)).isEqualTo(1);
        verify(mail).sendPreisStufeMail(shop, ERSTER, 201L, "https://app.example.de/profil");
        assertThat(shop.getPreisHoeherAb()).isEqualTo(ERSTER);
    }

    @Test
    void inDerTestphase_stufeMorgenSchonVerschickt_aberVorbeiMailKommtNoch_keinePreisMail() {
        shop.setTestBis(MITTAG.plus(Duration.ofHours(10)));
        shop.setTestMailStufe(TestphaseErinnerungService.STUFE_MORGEN);
        assertThat(dienst.lauf(MITTAG)).isEqualTo(1);
        verify(mail, never()).sendPreisStufeMail(any(), any(), anyLong(), anyString());
    }

    @Test
    void ausgeschaltet_wirdNurDerGeplanteEinstiegUebersprungen() {
        PreisStufenService aus = new PreisStufenService(repo, karten, mail, false, "https://app.example.de");
        aus.lauf();
        verify(repo, never()).findAll();
        // lauf(Instant) bleibt unbedingt.
        assertThat(aus.lauf(MITTAG)).isEqualTo(1);
    }

    @Test
    void einKaputterLaden_brichtDieAnderenNichtAb() {
        Shop kaputt = Shop.create("kaputt@example.de", "hash", "Kaputt", 3);
        kaputt.setTestBis(null);
        when(karten.countByCard_Shop(kaputt)).thenThrow(new IllegalStateException("db weg"));
        when(repo.findAll()).thenReturn(List.of(kaputt, shop));
        assertThat(dienst.lauf(MITTAG)).isEqualTo(1);
        assertThat(shop.getPreisHoeherAb()).isEqualTo(ERSTER);
        assertThat(kaputt.getPreisHoeherAb()).isNull();
    }

    @Test
    void ohneMailAdresse_keinDatum() {
        Shop ohne = Shop.create("", "hash", "Ohne", 3);
        ohne.setTestBis(null);
        when(repo.findAll()).thenReturn(List.of(ohne));
        when(karten.countByCard_Shop(ohne)).thenReturn(500);
        assertThat(dienst.lauf(MITTAG)).isZero();
        assertThat(ohne.getPreisHoeherAb()).isNull();
    }
}
