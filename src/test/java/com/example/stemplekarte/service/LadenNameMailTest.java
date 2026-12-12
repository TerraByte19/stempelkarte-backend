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
 *
 * Nachgeschaerft: mit Akzent, Null-Breite-Zeichen oder Vollbreite-Punkt neben
 * dem Punkt kam eine Domain noch durch. Jetzt NFKC und die Regel "ein Punkt
 * bleibt nur vor Leerzeichen oder am Ende". Und: das Ganze gilt nur fuer
 * selbst angemeldete Laeden - vorher wurden auch die Namen der vom Admin
 * angelegten Laeden sichtbar veraendert ("No.1 Döner" wurde "No 1 Döner").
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
        assertThat(LadenNameMail.sicher("tel:+4930")).isEqualTo("+4930");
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
    void umgehungenNebenDemPunktGreifenNicht() {
        assertThat(LadenNameMail.sicher("evil\u0301.example")).doesNotContain(".").endsWith(" example");
        assertThat(LadenNameMail.sicher("evil.\u0301example")).isEqualTo("evil example");
        assertThat(LadenNameMail.sicher("evil.\u200Bexample")).isEqualTo("evil example");
        assertThat(LadenNameMail.sicher("evil\u00AD.example")).isEqualTo("evil example");
        assertThat(LadenNameMail.sicher("evil\u200D.example")).isEqualTo("evil example");
        assertThat(LadenNameMail.sicher("evil\uFF0Eexample")).isEqualTo("evil example");
        assertThat(LadenNameMail.sicher("evil\uFF61example")).isEqualTo("evil example");
        assertThat(LadenNameMail.sicher("evil\uFE52example")).isEqualTo("evil example");
        assertThat(LadenNameMail.sicher("evil\u2024example")).isEqualTo("evil example");
        // Vollbreite Buchstaben werden normale, dann greift die Regel.
        assertThat(LadenNameMail.sicher("\uFF45\uFF56\uFF49\uFF4C.example")).isEqualTo("evil example");
        assertThat(LadenNameMail.sicher("xn--bcher-kva.example")).isEqualTo("xn--bcher-kva example");
        assertThat(LadenNameMail.sicher("Laden evil.example.")).isEqualTo("Laden evil example.");
        // Mit Leerzeichen dazwischen verlinkt kein Client etwas: darf so bleiben.
        assertThat(LadenNameMail.sicher("e v i l . e x a m p l e")).isEqualTo("e v i l . e x a m p l e");
    }

    /** Handys machen aus einer Nummer einen Anruf-Link: "Konto gesperrt, ruf ... an". */
    @Test
    void telefonnummernFallenWeg() {
        assertThat(LadenNameMail.sicher("Konto gesperrt 030 1234567")).isEqualTo("Konto gesperrt");
        assertThat(LadenNameMail.sicher("Ruf +49 (0)30 / 123-45-67 an")).isEqualTo("Ruf an");
        assertThat(LadenNameMail.sicher("Ruf 0.3.0.1.2.3.4.5 an")).isEqualTo("Ruf an");
        assertThat(LadenNameMail.sicher("Ruf 030    1234567 an")).isEqualTo("Ruf an");
        assertThat(LadenNameMail.sicher("Ruf 0\u200C3\u200D0\u20601234567 an")).isEqualTo("Ruf an");
        assertThat(LadenNameMail.sicher("Ruf \uFF10\uFF13\uFF10\uFF11\uFF12\uFF13\uFF14\uFF15 an")).isEqualTo("Ruf an");
        assertThat(LadenNameMail.sicher("\u0660\u0661\u0662\u0663\u0664\u0665\u0666\u0667")).isEqualTo("Stampit");
        // Kurze Zahlen gehoeren zum Namen.
        for (String name : new String[]{"Taxi 19410", "Café 1898", "Döner 24/7", "Bar 54 74 90",
                "Hauptstr. 12, 10115 Berlin"}) {
            assertThat(LadenNameMail.sicher(name)).as(name).isEqualTo(name);
        }
    }

    @Test
    void punktBleibtNurVorLeerzeichenOderAmEnde() {
        assertThat(LadenNameMail.sicher("No.1 Döner")).isEqualTo("No 1 Döner");
        assertThat(LadenNameMail.sicher("Café No. 5")).isEqualTo("Café No. 5");
        assertThat(LadenNameMail.sicher("Bäckerei Müller GmbH & Co.")).isEqualTo("Bäckerei Müller GmbH & Co.");
        // Emoji mit ZWJ bleibt ganz.
        assertThat(LadenNameMail.sicher("Koch \uD83D\uDC68\u200D\uD83C\uDF73")).isEqualTo("Koch \uD83D\uDC68\u200D\uD83C\uDF73");
    }

    @Test
    void vomAdminAngelegt_bleibtDerNameWieEingetragen() {
        Shop admin = Shop.create("a@test.de", "hash", "No.1 Döner", 3);
        assertThat(LadenNameMail.fuer(admin)).isEqualTo("No.1 Döner");
        String lang = "Bäckerei und Konditorei Müller am Marktplatz Nr.7";
        assertThat(LadenNameMail.fuer(lang, false)).isEqualTo(lang);
        // Nur Zeilenumbrueche fliegen raus, die haben im Betreff nichts verloren.
        assertThat(LadenNameMail.fuer("Laden\r\nBcc: x", false)).isEqualTo("Laden  Bcc: x");

        Shop selbst = Shop.create("s@test.de", "hash", "No.1 Döner", 3);
        selbst.setSelbstAngemeldetAm(java.time.Instant.now());
        assertThat(LadenNameMail.fuer(selbst)).isEqualTo("No 1 Döner");
        assertThat(LadenNameMail.fuer(lang, true)).endsWith("…");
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
        shop.setSelbstAngemeldetAm(java.time.Instant.now());
        Customer kunde = Customer.create("Max", "opfer@example.com");
        kunde.requireNewConfirmation();

        mailer.sendConfirmationMail(kunde, shop, "CARD-1", null);

        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        MimeMessage msg = fang.getValue();
        String html = MailTeile.html(msg);
        String absender = ((InternetAddress) msg.getFrom()[0]).getPersonal();

        assertThat(msg.getSubject()).doesNotContain("evil.example").contains("evil example/x");
        assertThat(absender).isEqualTo("Konto gesperrt: evil example/x über Stampit");
        assertThat(html).doesNotContain("evil.example").contains("evil example/x");
    }

    /** Laden vom Admin: Betreff, Absender ("... über Stampit") und Text tragen den Namen wie vorher. */
    @Test
    void bestaetigungsMail_vomAdminAngelegt_nameUnveraendert() throws Exception {
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenAnswer(a -> new JavaMailSenderImpl().createMimeMessage());
        EmailService mailer = new EmailService(sender);
        ReflectionTestUtils.setField(mailer, "enabled", true);
        ReflectionTestUtils.setField(mailer, "from", "info@stampit-app.de");
        ReflectionTestUtils.setField(mailer, "dailyLimit", 300);

        String name = "No.1 Döner & Grill am Hauptbahnhof Nordausgang";
        Shop shop = Shop.create("laden@test.de", "hash", name, 3);
        Customer kunde = Customer.create("Max", "kunde@example.com");
        kunde.requireNewConfirmation();

        mailer.sendConfirmationMail(kunde, shop, "CARD-1", null);

        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        MimeMessage msg = fang.getValue();
        String html = MailTeile.html(msg);
        assertThat(msg.getSubject()).contains(name);
        assertThat(((InternetAddress) msg.getFrom()[0]).getPersonal()).isEqualTo(name + " über Stampit");
        assertThat(html).contains("No.1 Döner &amp; Grill am Hauptbahnhof Nordausgang");
    }

    /** Zahlungs-Mail bekommt nur den Namen und dazu, ob der Laden selbst angemeldet ist. */
    @Test
    void zahlungsMail_entschaerftNurSelbstAngemeldete() throws Exception {
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenAnswer(a -> new JavaMailSenderImpl().createMimeMessage());
        EmailService mailer = new EmailService(sender);
        ReflectionTestUtils.setField(mailer, "enabled", true);
        ReflectionTestUtils.setField(mailer, "from", "info@stampit-app.de");
        ReflectionTestUtils.setField(mailer, "dailyLimit", 300);
        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);

        mailer.sendZahlungMail("a@test.de", "No.1 Döner", false,
                EmailService.ZahlungMail.FEHLGESCHLAGEN, "08.12.2026", "https://app.test/profil");
        mailer.sendZahlungMail("b@test.de", "No.1 Döner", true,
                EmailService.ZahlungMail.FEHLGESCHLAGEN, "08.12.2026", "https://app.test/profil");
        verify(sender, org.mockito.Mockito.times(2)).send(fang.capture());
        assertThat(MailTeile.html(fang.getAllValues().get(0))).contains("Hallo No.1 Döner,");
        assertThat(MailTeile.html(fang.getAllValues().get(1))).contains("Hallo No 1 Döner,");
    }
}
