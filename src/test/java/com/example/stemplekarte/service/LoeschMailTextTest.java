package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Mail eine Woche vor der Loeschung: Daten, Export-Weg, wie man sie abwendet. */
class LoeschMailTextTest {

    private final JavaMailSender sender = mock(JavaMailSender.class);
    private final EmailService mailer = new EmailService(sender);

    private String[] mail(boolean exportInApp) throws Exception {
        when(sender.createMimeMessage()).thenReturn(new JavaMailSenderImpl().createMimeMessage());
        ReflectionTestUtils.setField(mailer, "enabled", true);
        ReflectionTestUtils.setField(mailer, "from", "info@stampit-app.de");
        ReflectionTestUtils.setField(mailer, "dailyLimit", 300);
        Shop shop = Shop.create("laden@test.de", "hash", "Café <Test>", 3);
        assertThat(mailer.sendLoeschHinweisMail(shop, "01.02.2027", "03.03.2027", 30,
                "https://app.test/dashboard", "https://app.test/profil", exportInApp)).isTrue();
        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        return new String[]{fang.getValue().getSubject(), (String) fang.getValue().getContent()};
    }

    @Test
    void mitExport_nenntDatenUndDenWegInDerApp() throws Exception {
        String[] m = mail(true);
        assertThat(m[0]).isEqualTo("Deine Daten bei Stampit werden am 03.03.2027 gelöscht");
        assertThat(m[1]).contains("seit dem 01.02.2027 beendet");
        assertThat(m[1]).contains("30 Tage nach Vertragsende");
        assertThat(m[1]).contains("<b>Die Löschung ist am 03.03.2027.</b>");
        assertThat(m[1]).contains("„Kundendaten exportieren (CSV)“");
        assertThat(m[1]).contains("Dann wird nichts gelöscht.");
        // Bezahlen geht nur auf der Website, der Knopf fuehrt weiter aufs Dashboard (Export).
        assertThat(m[1]).contains("richte auf unserer Website unter <a href=\"https://app.test/profil\"")
                .contains("href=\"https://app.test/dashboard\"")
                .doesNotContain("in der App unter „Dein Preis“");
        assertThat(m[1]).contains("Café &lt;Test&gt;");
    }

    @Test
    void ohneExport_meldeDich() throws Exception {
        String[] m = mail(false);
        assertThat(m[1]).contains("melde dich bis dahin bei uns");
        assertThat(m[1]).doesNotContain("CSV");
    }

    /** Sicherheits-Mail an den Kunden: nennt die Gueltigkeit, der Link kennt Laden und Sprache. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"de, gilt 7 Tage", "en, for 7 days", "ar, 7 أيام", "tr, 7 gün"})
    void loeschLinkAnKunden_nenntGueltigkeit(String sprache, String gueltig) throws Exception {
        when(sender.createMimeMessage()).thenReturn(new JavaMailSenderImpl().createMimeMessage());
        ReflectionTestUtils.setField(mailer, "enabled", true);
        ReflectionTestUtils.setField(mailer, "from", "info@stampit-app.de");
        ReflectionTestUtils.setField(mailer, "dailyLimit", 300);
        ReflectionTestUtils.setField(mailer, "baseUrl", "https://api.test");
        var kunde = com.example.stemplekarte.model.Customer.create("Ana", "ana@test.invalid");
        kunde.setLanguage(sprache);
        kunde.startDeletion();
        mailer.sendDeletionMail(kunde, "SHOP-1");
        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        assertThat((String) fang.getValue().getContent()).contains(gueltig)
                .contains(kunde.getDeleteToken()).contains("s=SHOP-1").contains("l=" + sprache);
    }
}
