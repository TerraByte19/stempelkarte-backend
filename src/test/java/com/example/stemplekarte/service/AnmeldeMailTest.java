package com.example.stemplekarte.service;

import com.example.stemplekarte.i18n.Texts;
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
 * ein neuer Laden von uns bekommt.
 *
 * <p>Kein Ladenname in den Mails (Review 07.12.): Adresse und Name kommen
 * beide ungeprueft aus einem offenen Formular. Mit "Hallo {name}" liess sich
 * unsere Absenderadresse fuer Phishing-Text an beliebige Adressen nutzen
 * (Name "Konto gesperrt: evil.example"). Jetzt gruessen alle vier Sprachen
 * ohne Namen, und die Methode nimmt gar keinen mehr an.
 */
class AnmeldeMailTest {

    private final JavaMailSender sender = mock(JavaMailSender.class);
    private final EmailService mailer = new EmailService(sender);

    private MimeMessage senden(String lang, EmailService.AnmeldeMail art, String link) throws Exception {
        when(sender.createMimeMessage()).thenReturn(new JavaMailSenderImpl().createMimeMessage());
        ReflectionTestUtils.setField(mailer, "enabled", true);
        ReflectionTestUtils.setField(mailer, "from", "info@stampit-app.de");
        ReflectionTestUtils.setField(mailer, "dailyLimit", 300);
        assertThat(mailer.sendAnmeldeMail("neu@test.de", lang, art, link, 48)).isTrue();
        ArgumentCaptor<MimeMessage> fang = ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        return fang.getValue();
    }

    @Test
    void bestaetigungAufTuerkischMitLinkUndOhneFlex() throws Exception {
        MimeMessage m = senden("tr", EmailService.AnmeldeMail.BESTAETIGEN,
                "https://app.test/anmeldung/bestaetigen?token=abc");
        String html = (String) m.getContent();
        assertThat(m.getSubject()).contains("onayla");
        assertThat(html).contains("href=\"https://app.test/anmeldung/bestaetigen?token=abc\"");
        assertThat(html).contains("Merhaba,");
        assertThat(html).contains("48").contains("<table").doesNotContain("display:flex").doesNotContain("gap:");
        assertThat(html).contains("lang=\"tr\"");
        assertThat(m.getSubject() + html).doesNotContain("—");
    }

    @Test
    void schonKontoAufDeutschFuehrtZumLogin() throws Exception {
        MimeMessage m = senden("xx", EmailService.AnmeldeMail.SCHON_KONTO, "https://app.test/login");
        String html = (String) m.getContent();
        assertThat(m.getSubject()).isEqualTo("Du hast schon ein Konto bei Stampit");
        assertThat(html).contains("href=\"https://app.test/login\"").contains("info@stampit-app.de");
        assertThat(m.getSubject() + html).doesNotContain("—");
    }

    @Test
    void arabischLaeuftVonRechts() throws Exception {
        String html = (String) senden("ar", EmailService.AnmeldeMail.BESTAETIGEN, "https://app.test/x").getContent();
        assertThat(html).contains("dir=\"rtl\"");
    }

    @Test
    void keineSpracheGruesstMitNamen() {
        for (String lang : new String[]{"de", "en", "tr", "ar"}) {
            for (AnmeldeMailTexte.Text t : new AnmeldeMailTexte.Text[]{
                    AnmeldeMailTexte.bestaetigen(lang), AnmeldeMailTexte.schonKonto(lang)}) {
                assertThat(t.betreff() + t.ueberschrift() + t.text() + t.knopf())
                        .as(lang).doesNotContain("{0}");
            }
        }
        assertThat(AnmeldeMailTexte.bestaetigen("de").text()).startsWith("Hallo,<br>");
        assertThat(AnmeldeMailTexte.bestaetigen("en").text()).startsWith("Hello,<br>");
        assertThat(AnmeldeMailTexte.bestaetigen("ar").text()).startsWith("مرحبًا،<br>");
    }

    /**
     * Gleiche Falle bei den Kunden-Mails (Anmeldung am Laden, Loeschung):
     * Name und Adresse kommen aus einem offenen Formular. Ein normaler Name
     * bleibt in der Anrede, alles, was eine Adresse oder einen Link tragen
     * koennte, faellt weg - dann steht nur "Hallo,".
     */
    @Test
    void kundenMailGruesstNurMitHarmlosemNamen() {
        String de = Texts.t("de", "mail.confirm_body", EmailService.ANREDE, "Café");
        assertThat(EmailService.anrede(de, "Jean-Luc O’Neill")).startsWith("Hallo Jean-Luc O’Neill,<br>");
        assertThat(EmailService.anrede(de, "Konto gesperrt: evil.example")).startsWith("Hallo,<br>");
        assertThat(EmailService.anrede(de, "<b>x</b>")).startsWith("Hallo,<br>");
        assertThat(EmailService.anrede(de, "Max 0800 123")).startsWith("Hallo,<br>");
        // Abgekuerzter Nachname und Ziffern im Namen: Anrede bleibt (fiel anfangs weg).
        assertThat(EmailService.anrede(de, "Max M.")).startsWith("Hallo Max M.,<br>");
        assertThat(EmailService.anrede(de, "Dr. Anna Berg")).startsWith("Hallo Dr. Anna Berg,<br>");
        assertThat(EmailService.anrede(de, "Anna2")).startsWith("Hallo Anna2,<br>");
        assertThat(EmailService.anrede(de, "evil.example")).startsWith("Hallo,<br>");
        assertThat(EmailService.anrede(de, "Max M..de")).startsWith("Hallo,<br>");
        assertThat(EmailService.anrede(de, "Max 01512345678")).startsWith("Hallo,<br>");
        assertThat(EmailService.anrede(de, "Anna Maria Katharina von Berg zu X.")).startsWith("Hallo,<br>");
        assertThat(EmailService.anrede(de, null)).startsWith("Hallo,<br>");
        assertThat(EmailService.anrede(Texts.t("ar", "mail.delete_body", EmailService.ANREDE), "www.x.de"))
                .startsWith("مرحبًا،<br>");
        assertThat(EmailService.anrede(Texts.t("tr", "mail.confirm_body", EmailService.ANREDE, "L"), "Ayşe"))
                .startsWith("Merhaba Ayşe,<br>");
        for (String lang : new String[]{"de", "en", "tr", "ar"}) {
            assertThat(EmailService.anrede(Texts.t(lang, "mail.confirm_body", EmailService.ANREDE, "L"), "a.b"))
                    .as(lang).doesNotContain("ANREDE").doesNotContain(" ,").doesNotContain(" ،");
        }
    }
}
