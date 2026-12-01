package com.example.stemplekarte.service;

import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Mail nach "Konto loeschen": nennt den Loeschtag, sagt, dass es bis dahin
 * rueckgaengig geht, und maskiert den Ladennamen (HTML in der Mail).
 */
class LoeschMailTextTest {

    @Test
    void nenntDatumUndWegZurueck() throws Exception {
        JavaMailSender sender = mock(JavaMailSender.class);
        EmailService mailer = new EmailService(sender);
        when(sender.createMimeMessage()).thenReturn(new JavaMailSenderImpl().createMimeMessage());
        ReflectionTestUtils.setField(mailer, "enabled", true);
        ReflectionTestUtils.setField(mailer, "from", "info@stampit-app.de");
        ReflectionTestUtils.setField(mailer, "dailyLimit", 300);

        assertThat(mailer.sendLoeschungMail("laden@test.invalid", "Café <Nord>", "31.12.2026")).isTrue();

        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        String h = (String) fang.getValue().getContent();
        assertThat(h).contains("<b>31.12.2026</b>");
        assertThat(h).contains("rückgängig");
        assertThat(h).contains("Café &lt;Nord&gt;");
        assertThat(h).doesNotContain("Café <Nord>");
    }

    @Test
    void ohneEmpfaenger_nichts() {
        EmailService mailer = new EmailService(mock(JavaMailSender.class));
        assertThat(mailer.sendLoeschungMail(" ", "Laden", "31.12.2026")).isFalse();
    }
}
