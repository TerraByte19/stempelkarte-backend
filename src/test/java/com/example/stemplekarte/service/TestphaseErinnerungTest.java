package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.service.EmailService.TestMail;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Erinnerung zur Testphase: vier Mails, je einmal, nur tagsueber. */
class TestphaseErinnerungTest {

    // 12:00 Uhr Berlin (Winterzeit = UTC+1)
    private static final Instant MITTAG = Instant.parse("2026-11-04T11:00:00Z");

    private ShopRepository repo;
    private EmailService mail;
    private TestphaseErinnerungService dienst;
    private Shop shop;

    @BeforeEach
    void aufbau() {
        repo = mock(ShopRepository.class);
        mail = mock(EmailService.class);
        dienst = new TestphaseErinnerungService(repo, mail, "https://app.example.de/, https://zwei.example.de");
        shop = Shop.create("laden@example.de", "hash", "Laden", 3);
        when(repo.findByTestBisNotNull()).thenReturn(List.of(shop));
        when(mail.sendTestphaseMail(any(), any(), any(), anyString(), anyString(), anyBoolean())).thenReturn(true);
    }

    /** Sonderpreis 0 Euro: nichts zu zahlen, keine Sperre - also auch keine Erinnerung. */
    @Test
    void sonderpreisNull_keineMail() {
        shop.setFesterPreisCent(0);
        shop.setTestBis(MITTAG.minus(Duration.ofDays(10)));
        assertThat(dienst.lauf(MITTAG)).isZero();
        verify(mail, never()).sendTestphaseMail(any(), any(), any(), anyString(), anyString(), anyBoolean());
    }

    @Test
    void frueh_nochKeineMail() {
        shop.setTestBis(MITTAG.plus(Duration.ofDays(9)));
        assertThat(dienst.lauf(MITTAG)).isZero();
        verify(mail, never()).sendTestphaseMail(any(), any(), any(), anyString(), anyString(), anyBoolean());
    }

    @Test
    void vierMails_inDerRichtigenReihenfolge_jeEinmal() {
        Instant bis = MITTAG.plus(Duration.ofDays(7));
        shop.setTestBis(bis);
        String url = "https://app.example.de/dashboard";

        assertThat(dienst.lauf(MITTAG)).isEqualTo(1);
        verify(mail).sendTestphaseMail(shop, bis, TestMail.WOCHE, "49 € im Monat", url, false);
        assertThat(dienst.lauf(MITTAG.plus(Duration.ofHours(1)))).isZero();

        assertThat(dienst.lauf(MITTAG.plus(Duration.ofDays(6)))).isEqualTo(1);
        verify(mail).sendTestphaseMail(shop, bis, TestMail.MORGEN, "49 € im Monat", url, false);

        assertThat(dienst.lauf(bis.plus(Duration.ofHours(1)))).isEqualTo(1);
        verify(mail).sendTestphaseMail(shop, bis, TestMail.VORBEI, "49 € im Monat", url, false);
        assertThat(dienst.lauf(bis.plus(Duration.ofDays(3)))).isZero();

        assertThat(dienst.lauf(bis.plus(Duration.ofDays(7)).plus(Duration.ofHours(1)))).isEqualTo(1);
        verify(mail).sendTestphaseMail(shop, bis, TestMail.GESPERRT, "49 € im Monat", url, false);
        assertThat(dienst.lauf(bis.plus(Duration.ofDays(9)))).isZero();
        verify(mail, times(4)).sendTestphaseMail(any(), any(), any(), anyString(), anyString(), anyBoolean());
    }

    /** Kann der Laden selbst zahlen, fuehrt die Mail direkt zu „Dein Preis“ statt aufs Dashboard. */
    @Test
    void zahlungMoeglich_mailFuehrtZuDeinPreis() {
        ZahlungService zahlung = mock(ZahlungService.class);
        when(zahlung.moeglich(shop)).thenReturn(true);
        shop.setTestBis(MITTAG.plus(Duration.ofDays(7)));
        new TestphaseErinnerungService(repo, mail, "https://app.example.de/, https://zwei.example.de", zahlung).lauf(MITTAG);
        verify(mail).sendTestphaseMail(eq(shop), any(), eq(TestMail.WOCHE), anyString(),
                eq("https://app.example.de/profil"), eq(true));
    }

    @Test
    void verpassteMails_werdenNichtNachgeholt_nurDieAktuelle() {
        shop.setTestBis(MITTAG.minus(Duration.ofDays(1)));
        assertThat(dienst.lauf(MITTAG)).isEqualTo(1);
        verify(mail).sendTestphaseMail(eq(shop), any(), eq(TestMail.VORBEI), anyString(), anyString(), anyBoolean());
        verify(mail, times(1)).sendTestphaseMail(any(), any(), any(), anyString(), anyString(), anyBoolean());
    }

    @Test
    void alteStufen_ausLaufendenTests_keineMailDoppelt() {
        // Alte Stufe 1 ("endet bald", 3 Tage vorher): keine Wochen-Mail mehr.
        shop.setTestBis(MITTAG.plus(Duration.ofDays(3)));
        shop.setTestMailStufe(1);
        assertThat(dienst.lauf(MITTAG)).isZero();
        // Alte Stufe 2 ("vorbei"): nur noch die Sperr-Mail.
        shop.setTestBis(MITTAG.minus(Duration.ofDays(2)));
        shop.setTestMailStufe(2);
        assertThat(dienst.lauf(MITTAG)).isZero();
        assertThat(dienst.lauf(MITTAG.plus(Duration.ofDays(6)))).isEqualTo(1);
        verify(mail).sendTestphaseMail(eq(shop), any(), eq(TestMail.GESPERRT), anyString(), anyString(), anyBoolean());
    }

    @Test
    void preisText_nachArt() {
        assertThat(TestphaseErinnerungService.preisText(shop)).isEqualTo("49 € im Monat");
        shop.setMaxOrte(1);
        assertThat(TestphaseErinnerungService.preisText(shop)).isEqualTo("78 € im Monat");
        shop.setMaxOrte(2);
        assertThat(TestphaseErinnerungService.preisText(shop)).isEqualTo("");
    }

    @Test
    void nachts_keineMail() {
        shop.setTestBis(MITTAG.plus(Duration.ofDays(1)));
        assertThat(dienst.lauf(Instant.parse("2026-11-04T22:00:00Z"))).isZero(); // 23 Uhr Berlin
        assertThat(dienst.lauf(Instant.parse("2026-11-04T06:30:00Z"))).isZero(); // 7:30 Uhr Berlin
    }

    @Test
    void mailNichtRaus_wirdSpaeterNochmalVersucht() {
        when(mail.sendTestphaseMail(any(), any(), any(), anyString(), anyString(), anyBoolean())).thenReturn(false);
        shop.setTestBis(MITTAG.plus(Duration.ofDays(2)));
        assertThat(dienst.lauf(MITTAG)).isZero();
        assertThat(shop.getTestMailStufe()).isZero();
    }

    @Test
    void verlaengern_erinnertWiederNeu() {
        shop.setTestBis(MITTAG.minus(Duration.ofHours(1)));
        dienst.lauf(MITTAG);
        assertThat(shop.getTestMailStufe()).isEqualTo(TestphaseErinnerungService.STUFE_VORBEI);
        shop.setTestBis(MITTAG.plus(Duration.ofDays(7)));
        assertThat(shop.getTestMailStufe()).isZero();
    }

    @Test
    void kontoLoeschungBeantragt_keineErinnerungMehr() {
        // Konto loeschen kuendigt das Abo sofort. Ohne diese Ausnahme liefen die
        // Mails "Testphase endet" / "gesperrt, jetzt zahlen" an einen Laden weiter,
        // der gerade gekuendigt hat.
        shop.setTestBis(MITTAG.plus(Duration.ofDays(7)));
        shop.loeschungBeantragen(MITTAG.minus(Duration.ofHours(1)));
        assertThat(dienst.lauf(MITTAG)).isZero();
        assertThat(dienst.lauf(MITTAG.plus(Duration.ofDays(6)))).isZero();
        assertThat(dienst.lauf(MITTAG.plus(Duration.ofDays(8)))).isZero();
        verify(mail, never()).sendTestphaseMail(any(), any(), any(), anyString(), anyString(), anyBoolean());
    }

    @Test
    void bezahlt_oderInaktiv_keineMail() {
        Shop bezahlt = Shop.create("b@example.de", "hash", "B", 3);
        when(repo.findByTestBisNotNull()).thenReturn(List.of(bezahlt));
        assertThat(dienst.lauf(MITTAG)).isZero();
        verify(mail, never()).sendTestphaseMail(any(), any(), any(), anyString(), anyString(), anyBoolean());
    }
}
