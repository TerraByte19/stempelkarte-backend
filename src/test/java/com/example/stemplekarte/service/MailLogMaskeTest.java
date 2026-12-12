package com.example.stemplekarte.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Kein Weg durch EmailService.send schreibt die volle Empfaengeradresse ins Log. */
class MailLogMaskeTest {

    private final JavaMailSender sender = mock(JavaMailSender.class);
    private final EmailService mailer = new EmailService(sender);
    private final ListAppender<ILoggingEvent> log = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(EmailService.class);

    @BeforeEach
    void anhaengen() {
        log.start();
        logger.addAppender(log);
        when(sender.createMimeMessage()).thenAnswer(a -> new JavaMailSenderImpl().createMimeMessage());
        ReflectionTestUtils.setField(mailer, "dailyLimit", 300);
    }

    @AfterEach
    void abhaengen() {
        logger.detachAppender(log);
    }

    private String alles() {
        return String.join("\n", log.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
    }

    private void schick() {
        mailer.sendLoeschungMail("anna.schmidt@gmail.com", "Café", "01.01.2027", EmailService.AboBeiLoeschung.KEINS);
    }

    @Test
    void alleWege_nurGekuerzt() {
        schick();                                                        // deaktiviert
        ReflectionTestUtils.setField(mailer, "enabled", true);
        schick();                                                        // MAIL_FROM fehlt
        ReflectionTestUtils.setField(mailer, "from", "noreply@stampit-app.de");
        schick();                                                        // gesendet
        doThrow(new MailSendException("550 <anna.schmidt@gmail.com> unknown user"))
                .when(sender).send(any(jakarta.mail.internet.MimeMessage.class));
        schick();                                                        // Fehler mit Adresse in der Meldung
        ReflectionTestUtils.setField(mailer, "dailyLimit", 0);
        schick();                                                        // Tageslimit

        assertThat(log.list).hasSizeGreaterThanOrEqualTo(5);
        assertThat(alles()).doesNotContain("anna.schmidt").contains("a***@gmail.com")
                .contains("MailSendException").contains("550 <a***@gmail.com> unknown user");
    }
}
