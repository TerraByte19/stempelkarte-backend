package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

/** Mail eine Woche vor der Loeschung eines Ladens, der nicht zahlt: Datum, Ausweg, Export, vier Sprachen. */
class NichtzahlerMailTextTest {

    private final JavaMailSender sender = mock(JavaMailSender.class);
    private final EmailService mailer = new EmailService(sender);

    private boolean senden(String sprache, boolean exportInApp) {
        when(sender.createMimeMessage()).thenReturn(new JavaMailSenderImpl().createMimeMessage());
        ReflectionTestUtils.setField(mailer, "enabled", true);
        ReflectionTestUtils.setField(mailer, "from", "info@stampit-app.de");
        ReflectionTestUtils.setField(mailer, "dailyLimit", 300);
        Shop shop = Shop.create("laden@test.invalid", "hash", "Café <Test>", 3);
        shop.setLanguage(sprache);
        return mailer.sendNichtzahlerMail(shop, "10.12.2026", "11.03.2027", "https://app.test/profil", exportInApp);
    }

    private String[] mail(String sprache, boolean exportInApp) throws Exception {
        assertThat(senden(sprache, exportInApp)).isTrue();
        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        return new String[]{fang.getValue().getSubject(), (String) fang.getValue().getContent()};
    }

    @ParameterizedTest
    @CsvSource({"de, Dein Preis, Kunden", "en, Your price, Customers", "ar, سعرك, العملاء", "tr, Fiyatın, Müşteriler", ", Dein Preis, Kunden"})
    void jedeSprache_nenntDatumSperreUndKnoepfeDerApp(String sprache, String preis, String kunden) throws Exception {
        String[] m = mail(sprache, true);
        assertThat(m[0]).contains("11.03.2027");
        assertThat(m[1]).contains("10.12.2026", "11.03.2027", preis, kunden, "CSV", "Café &lt;Test&gt;")
                .contains("href=\"https://app.test/profil\"")
                .contains(com.example.stemplekarte.i18n.Texts.t(sprache, "mail.nz_button"),
                        com.example.stemplekarte.i18n.Texts.t(sprache, "mail.nz_login"))
                .doesNotContain("{0}", "{1}", "{2}", "—", "/dashboard");
    }

    /** In der Laden-App ist Bezahlen ausgeblendet: die Mail schickt auf die Website. */
    @Test
    void bezahlen_aufDerWebsite_nichtInDerApp() throws Exception {
        assertThat(mail("de", true)[1]).contains("auf unserer Website unter „Dein Preis“")
                .doesNotContain("in der App unter „Dein Preis“");
    }

    @Test
    void ohneExport_meldeDich() throws Exception {
        assertThat(mail("de", false)[1]).contains("melde dich vorher bei uns").doesNotContain("CSV");
    }

    /** Geht nichts raus, darf der Laeufer das nicht fuer verschickt halten. */
    @Test
    void versandScheitert_meldetFalse() {
        doThrow(new org.springframework.mail.MailSendException("kaputt")).when(sender).send(any(MimeMessage.class));
        assertThat(senden("de", true)).isFalse();
        Shop ohneMail = Shop.create(null, "hash", "X", 3);
        assertThat(mailer.sendNichtzahlerMail(ohneMail, "a", "b", "c", true)).isFalse();
    }
}
