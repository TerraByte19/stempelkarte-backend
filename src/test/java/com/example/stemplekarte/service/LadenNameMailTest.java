package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.Shop;
import jakarta.mail.internet.InternetAddress;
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
 * Laden-Namen in Mails (LadenNameMail). Seit der Selbst-Anmeldung waehlt
 * jeder seinen Laden-Namen frei, und die Bestaetigungs-Mail einer Karte geht
 * an jede eingetippte Adresse. Mit "Konto gesperrt: evil.example/x" als Name
 * stand ein klickbarer Fremd-Link in Betreff und Text einer Mail von unserer
 * Absenderadresse (Review 07.12.). Festgehalten: normale Namen bleiben
 * Zeichen fuer Zeichen gleich, alles Link-Artige wird entschaerft.
 */
class LadenNameMailTest {

    @Test
    void normaleNamenBleibenUnveraendert() {
        for (String name : new String[]{
                "Café No. 5", "Komeri", "Isırık Döner", "مطعم الشام", "Bäckerei Müller",
                "Mo's Bar & Grill", "UTOPIA COFFE", "Pizza Tel: 030 123", "St. Pauli Kiosk",
                "Döner-Haus 24/7", "Ayşe'nin Mutfağı", "☕ Kaffeeklatsch"}) {
            assertThat(LadenNameMail.sicher(name)).as(name).isEqualTo(name);
        }
    }

    @Test
    void domainUndPfadVerlierenDenPunkt() {
        assertThat(LadenNameMail.sicher("Konto gesperrt: evil.example/x"))
                .isEqualTo("Konto gesperrt: evil example/x");
    }

    @Test
    void schemaWwwUndAtFallenWeg() {
        assertThat(LadenNameMail.sicher("https://evil.example")).isEqualTo("evil example");
        assertThat(LadenNameMail.sicher("HTTP://www.evil.de/login")).isEqualTo("evil de/login");
        assertThat(LadenNameMail.sicher("www.evil.de")).isEqualTo("evil de");
        assertThat(LadenNameMail.sicher("support@evil.example")).isEqualTo("support evil example");
        assertThat(LadenNameMail.sicher("mailto:a@b.de")).isEqualTo("a b de");
        assertThat(LadenNameMail.sicher("tel:+49301234")).isEqualTo("+49301234");
    }

    @Test
    void tricksMitUnsichtbarenZeichenUndFremdenPunktenGreifenNicht() {
        assertThat(LadenNameMail.sicher("evil\u200B.example")).isEqualTo("evil example");
        assertThat(LadenNameMail.sicher("evil\u3002example")).isEqualTo("evil example");
        assertThat(LadenNameMail.sicher("evil\uFF0Eexample")).isEqualTo("evil example");
        assertThat(LadenNameMail.sicher("Laden\r\nBcc: x")).isEqualTo("Laden Bcc: x");
        assertThat(LadenNameMail.sicher("\u202Eevil")).isEqualTo("evil");
    }

    @Test
    void langeNamenWerdenGekuerzt() {
        String lang = "Achtung Ihr Konto wurde gesperrt bitte sofort anmelden unter";
        String s = LadenNameMail.sicher(lang);
        assertThat(s.codePointCount(0, s.length())).isLessThanOrEqualTo(LadenNameMail.MAX);
        assertThat(s).startsWith("Achtung Ihr Konto").endsWith("…");
    }

    @Test
    void leerOderNurLinkWirdStampit() {
        assertThat(LadenNameMail.sicher(null)).isEqualTo("Stampit");
        assertThat(LadenNameMail.sicher("  ")).isEqualTo("Stampit");
        assertThat(LadenNameMail.sicher("https://")).isEqualTo("Stampit");
    }

    /** Die Mail, um die es ging: Bestaetigung an eine beliebige Adresse. */
    @Test
    void bestaetigungsMail_traegtKeinenLinkImNamen() throws Exception {
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenAnswer(a -> new JavaMailSenderImpl().createMimeMessage());
        EmailService mailer = new EmailService(sender);
        ReflectionTestUtils.setField(mailer, "enabled", true);
        ReflectionTestUtils.setField(mailer, "from", "info@stampit-app.de");
        ReflectionTestUtils.setField(mailer, "dailyLimit", 300);

        Shop shop = Shop.create("boese@test.de", "hash", "Konto gesperrt: evil.example/x", 3);
        Customer kunde = Customer.create("Max", "opfer@example.com");
        kunde.requireNewConfirmation();

        mailer.sendConfirmationMail(kunde, shop, "CARD-1", null);

        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        MimeMessage msg = fang.getValue();
        String html = (String) msg.getContent();
        String absender = ((InternetAddress) msg.getFrom()[0]).getPersonal();

        assertThat(msg.getSubject()).doesNotContain("evil.example").contains("evil example/x");
        assertThat(absender).isEqualTo("Konto gesperrt: evil example/x");
        assertThat(html).doesNotContain("evil.example").contains("evil example/x");
    }
}
