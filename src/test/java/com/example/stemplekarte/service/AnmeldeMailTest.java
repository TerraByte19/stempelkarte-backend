package com.example.stemplekarte.service;

import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Die beiden Mails der Selbst-Anmeldung. Wie MailVorlageTest: Layout auf
 * Tabellen (Gmail/Outlook werfen flex weg), der Knopf traegt den Link, und
 * die Mail kommt in der Sprache der Website - es ist die erste Mail, die
 * ein neuer Laden von uns bekommt. Der Ladenname kommt aus einem offenen
 * Formular und muss entschaerft im HTML landen.
 */
class AnmeldeMailTest {

    private final JavaMailSender sender = mock(JavaMailSender.class);
    private final EmailService mailer = new EmailService(sender);

    private MimeMessage senden(String lang, String name, EmailService.AnmeldeMail art, String link) throws Exception {
        when(sender.createMimeMessage()).thenReturn(new JavaMailSenderImpl().createMimeMessage());
        ReflectionTestUtils.setField(mailer, "enabled", true);
        ReflectionTestUtils.setField(mailer, "from", "info@stampit-app.de");
        ReflectionTestUtils.setField(mailer, "dailyLimit", 300);
        assertThat(mailer.sendAnmeldeMail("neu@test.de", lang, name, art, link, 48)).isTrue();
        ArgumentCaptor<MimeMessage> fang = ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        return fang.getValue();
    }

    @Test
    void bestaetigungAufTuerkischMitLinkUndOhneFlex() throws Exception {
        MimeMessage m = senden("tr", "Kebab <b>Haus</b>", EmailService.AnmeldeMail.BESTAETIGEN,
                "https://app.test/anmeldung/bestaetigen?token=abc");
        String html = (String) m.getContent();
        assertThat(m.getSubject()).contains("onayla");
        assertThat(html).contains("href=\"https://app.test/anmeldung/bestaetigen?token=abc\"");
        assertThat(html).contains("Kebab &lt;b&gt;Haus&lt;/b&gt;").doesNotContain("<b>Haus</b>");
        assertThat(html).contains("48").contains("<table").doesNotContain("display:flex").doesNotContain("gap:");
        assertThat(html).contains("lang=\"tr\"");
        assertThat(m.getSubject() + html).doesNotContain("—");
    }

    @Test
    void schonKontoAufDeutschFuehrtZumLogin() throws Exception {
        MimeMessage m = senden("xx", null, EmailService.AnmeldeMail.SCHON_KONTO, "https://app.test/login");
        String html = (String) m.getContent();
        assertThat(m.getSubject()).isEqualTo("Du hast schon ein Konto bei Stampit");
        assertThat(html).contains("href=\"https://app.test/login\"").contains("info@stampit-app.de");
        assertThat(m.getSubject() + html).doesNotContain("—");
    }

    @Test
    void arabischLaeuftVonRechts() throws Exception {
        String html = (String) senden("ar", "مقهى", EmailService.AnmeldeMail.BESTAETIGEN, "https://app.test/x").getContent();
        assertThat(html).contains("dir=\"rtl\"");
    }
}
