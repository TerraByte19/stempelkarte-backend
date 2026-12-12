package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.Shop;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Umschlag jeder Mail (EmailService.send), gegen den Junk-Ordner von Outlook:
 * Klartext neben dem HTML, Absender "Laden über Stampit", Reply-To info@.
 */
class MailUmschlagTest {

    private final JavaMailSender sender = mock(JavaMailSender.class);
    private final EmailService mailer = new EmailService(sender);

    private void bereit() {
        when(sender.createMimeMessage()).thenAnswer(a -> new JavaMailSenderImpl().createMimeMessage());
        ReflectionTestUtils.setField(mailer, "enabled", true);
        ReflectionTestUtils.setField(mailer, "from", "noreply@stampit-app.de");
        ReflectionTestUtils.setField(mailer, "dailyLimit", 300);
    }

    private MimeMessage gesendet() {
        ArgumentCaptor<MimeMessage> fang = ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        return fang.getValue();
    }

    private static String absender(MimeMessage m) throws Exception {
        return ((InternetAddress) m.getFrom()[0]).getPersonal();
    }

    private static String antwortAn(MimeMessage m) throws Exception {
        return ((InternetAddress) m.getReplyTo()[0]).getAddress();
    }

    private static Shop laden(String sprache) {
        Shop s = Shop.create("laden@test.de", "hash", "Café Mocca", 3);
        s.setLanguage(sprache);
        return s;
    }

    private MimeMessage bestaetigung(Shop shop, String kundenSprache) throws Exception {
        bereit();
        Customer k = Customer.create("Max", "kunde@example.com");
        k.setLanguage(kundenSprache);
        k.requireNewConfirmation();
        mailer.sendConfirmationMail(k, shop, "CARD-1", null);
        return gesendet();
    }

    @Test
    void bestaetigung_absenderMitLadenUeberStampit_replyToInfo() throws Exception {
        MimeMessage m = bestaetigung(laden("de"), "de");
        assertThat(absender(m)).isEqualTo("Café Mocca über Stampit");
        assertThat(((InternetAddress) m.getFrom()[0]).getAddress()).isEqualTo("noreply@stampit-app.de");
        assertThat(antwortAn(m)).isEqualTo("info@stampit-app.de");
    }

    @Test
    void absenderName_inDerSpracheDerMail() throws Exception {
        assertThat(absender(bestaetigung(laden("de"), "en"))).isEqualTo("Café Mocca via Stampit");
    }

    @Test
    void absenderName_alleSprachenUndOhneLaden() {
        assertThat(EmailService.absenderName("de", "Café Mocca")).isEqualTo("Café Mocca über Stampit");
        assertThat(EmailService.absenderName("en", "Café Mocca")).isEqualTo("Café Mocca via Stampit");
        assertThat(EmailService.absenderName("tr", "Kahve")).isEqualTo("Kahve, Stampit üzerinden");
        assertThat(EmailService.absenderName("ar", "قهوة")).isEqualTo("قهوة عبر Stampit");
        assertThat(EmailService.absenderName("de", null)).isEqualTo("Stampit");
        assertThat(EmailService.absenderName("de", "  ")).isEqualTo("Stampit");
        // LadenNameMail faellt bei leerem Namen auf "Stampit" zurueck: kein "Stampit über Stampit".
        assertThat(EmailService.absenderName("de", "Stampit")).isEqualTo("Stampit");
    }

    @Test
    void newsletter_behaeltReplyToDesLadens() throws Exception {
        bereit();
        mailer.sendNewsletterMail(laden("de"), "chef@cafe-mocca.de",
                new EmailService.NewsletterInhalt("Neu bei uns", null, "Text", List.of(), false, null, null),
                new EmailService.NewsletterEmpfaenger("gast@test.de", 1, 10, null,
                        "https://stampit-app.de/mail/unsubscribe?cc=1&t=2", null));
        MimeMessage m = gesendet();
        assertThat(antwortAn(m)).isEqualTo("chef@cafe-mocca.de");
        assertThat(absender(m)).isEqualTo("Café Mocca über Stampit");
    }

    @Test
    void systemMail_absenderStampit_replyToInfo_mitKlartext() throws Exception {
        bereit();
        mailer.sendLoeschungMail("laden@test.de", "Café Mocca", "01.01.2027", EmailService.AboBeiLoeschung.KEINS);
        MimeMessage m = gesendet();
        assertThat(absender(m)).isEqualTo("Stampit");
        assertThat(antwortAn(m)).isEqualTo("info@stampit-app.de");
        assertThat(MailTeile.text(m)).contains("Hallo Café Mocca,").contains("01.01.2027")
                .doesNotContain("<").doesNotContain("&amp;");
    }

    @Test
    void jedeMail_istMultipartAlternativeMitKlartextZuerst() throws Exception {
        MimeMessage m = bestaetigung(laden("de"), "de");
        MimeMultipart teile = (MimeMultipart) m.getContent();
        assertThat(teile.getContentType()).startsWith("multipart/alternative");
        assertThat(teile.getCount()).isEqualTo(2);
        assertThat(teile.getBodyPart(0).getDataHandler().getContentType()).startsWith("text/plain");
        assertThat(teile.getBodyPart(1).getDataHandler().getContentType()).startsWith("text/html");

        // So wie sie rausgeht: Kopfzeilen und Zeichensatz stimmen.
        m.saveChanges();
        ByteArrayOutputStream roh = new ByteArrayOutputStream();
        m.writeTo(roh);
        String quelle = roh.toString(StandardCharsets.UTF_8);
        assertThat(quelle).contains("multipart/alternative")
                .contains("text/plain; charset=UTF-8")
                .contains("text/html; charset=UTF-8")
                .contains("Reply-To: info@stampit-app.de");
    }

    @Test
    void klartext_hatDenInhaltUndLinksAusgeschrieben() throws Exception {
        MimeMessage m = bestaetigung(laden("de"), "de");
        String text = MailTeile.text(m);
        String html = MailTeile.html(m);
        // Knopf: Text und darunter die Adresse, mit echtem & statt &amp;.
        assertThat(text).containsPattern("(?m)^Stempelkarte aufs Handy holen:\\n\\S*/mail/confirm\\?token=\\S+&customerId=\\S+&cardId=CARD-1$");
        assertThat(text).contains("Hallo Max,");
        assertThat(text).contains("Café Mocca");
        assertThat(text).containsPattern("/mail/delete-request\\?c=\\S+&s=");
        assertThat(text).doesNotContain("<").doesNotContain("&amp;").doesNotContain("display:none");
        assertThat(html).contains("<table");
    }

    @Test
    void mailText_ausHtml() {
        String html = "<!doctype html><html><head><meta charset=\"utf-8\"><title>x</title></head><body>"
                + "<div style=\"display:none;max-height:0\">Vorschau</div>"
                + "<table><tr><td><h1 style=\"m\">Überschrift &amp; mehr</h1>"
                + "<p>Zeile 1<br>Zeile  2 mit <b>fett</b> und "
                + "<a href=\"https://x.test/a?b=1&amp;c=2\" style=\"color:#000\">„Dein Preis“</a>.</p></td></tr>"
                + "<tr><td><a href=\"https://x.test/k\" style=\"display:inline-block;padding:1px\">Los</a></td></tr>"
                + "<tr><td><img src=\"https://x.test/bild.png\" alt=\"\"><a href=\"https://x.test/n\">https://x.test/n</a>"
                + " &lt;Name&gt; &#39;x&#39;</td></tr></table></body></html>";
        String text = MailText.ausHtml(html);
        assertThat(text).isEqualTo("Überschrift & mehr\n\n"
                + "Zeile 1\nZeile 2 mit fett und „Dein Preis“ (https://x.test/a?b=1&c=2).\n\n"
                + "Los:\nhttps://x.test/k\n\n"
                + "https://x.test/n <Name> 'x'\n");
        assertThat(MailText.ausHtml(null)).isEmpty();
    }

    /** Hex- und benannte Entitaeten (vom Laden in den Newsletter kopiert), Aufzaehlungen. */
    @Test
    void mailText_hexUndNamenUndListen() {
        String html = "<p>Preis: 5&nbsp;&euro; &ndash; nur heute &mdash; &hellip; &#x2764;&#xFE0F; &#X41; "
                + "&quot;Top&quot; &bdquo;gut&ldquo; &amp;lt; &unbekannt;</p>"
                + "<ul><li>Kaffee</li><li style=\"x\">Kuchen &amp; Tee</li></ul><p>Ende</p>";
        assertThat(MailText.ausHtml(html)).isEqualTo(
                "Preis: 5 € – nur heute — … ❤️ A \"Top\" „gut“ &lt; &unbekannt;\n\n"
                        + "- Kaffee\n- Kuchen & Tee\n\nEnde\n");
    }

    /** Arabischer Laden: Absendername roh als RFC 2047 (=?UTF-8?...?=), gelesen wieder Arabisch. */
    @Test
    void arabischerAbsender_rohKodiert() throws Exception {
        bereit();
        Shop s = Shop.create("laden@test.de", "hash", "مقهى النور", 3);
        s.setLanguage("ar");
        mailer.sendNewsletterMail(s, null,
                new EmailService.NewsletterInhalt("جديد", null, "نص", List.of(), false, null, null),
                new EmailService.NewsletterEmpfaenger("gast@test.de", 1, 10, null,
                        "https://stampit-app.de/mail/unsubscribe?cc=1&t=2", null));
        MimeMessage m = gesendet();
        m.saveChanges();
        ByteArrayOutputStream roh = new ByteArrayOutputStream();
        m.writeTo(roh);
        String quelle = roh.toString(StandardCharsets.US_ASCII);
        assertThat(quelle).containsPattern("(?m)^From: =\\?UTF-8\\?[BQ]\\?")
                .contains("<noreply@stampit-app.de>");
        // Kopfzeilen sind reines ASCII, kein rohes Arabisch.
        String koepfe = quelle.substring(0, quelle.indexOf("\r\n\r\n"));
        assertThat(koepfe.chars().allMatch(c -> c < 128)).isTrue();
        // Der Newsletter nimmt die Sprache aus Texts.sprache(shop); hier zaehlt der arabische Name.
        assertThat(absender(m)).startsWith("مقهى النور").endsWith("Stampit");
    }

    /** MAIL_REPLY_TO leer gesetzt: trotzdem info@, nicht ohne Reply-To. */
    @Test
    void leeresReplyTo_faelltAufInfoZurueck() throws Exception {
        bereit();
        ReflectionTestUtils.setField(mailer, "antwortAn", "");
        mailer.sendLoeschungMail("laden@test.de", "Café Mocca", "01.01.2027", EmailService.AboBeiLoeschung.KEINS);
        assertThat(antwortAn(gesendet())).isEqualTo("info@stampit-app.de");
    }

    /** Newsletter: Abmelden oben in der Mail (Gmail, Yahoo), Ein-Klick per POST. */
    @Test
    void newsletter_hatListUnsubscribe_andereMailsNicht() throws Exception {
        bereit();
        mailer.sendNewsletterMail(laden("de"), null,
                new EmailService.NewsletterInhalt("Neu", null, "Text", List.of(), false, null, null),
                new EmailService.NewsletterEmpfaenger("gast@test.de", 1, 10, null,
                        "https://karte.stampit-app.de/mail/unsubscribe?cc=CC-1&t=T-2", null));
        MimeMessage m = gesendet();
        assertThat(m.getHeader("List-Unsubscribe", null))
                .isEqualTo("<https://karte.stampit-app.de/mail/unsubscribe?cc=CC-1&t=T-2>");
        assertThat(m.getHeader("List-Unsubscribe-Post", null)).isEqualTo("List-Unsubscribe=One-Click");

        MimeMessage bestaetigung = bestaetigungOhneReset();
        assertThat(bestaetigung.getHeader("List-Unsubscribe")).isNull();
    }

    @Test
    void abmeldeKoepfe_einKlickNurMitHttps() throws Exception {
        MimeMessage m = new JavaMailSenderImpl().createMimeMessage();
        EmailService.abmeldeKoepfe(m, "http://localhost:8080/mail/unsubscribe?cc=1&t=2");
        assertThat(m.getHeader("List-Unsubscribe", null)).isEqualTo("<http://localhost:8080/mail/unsubscribe?cc=1&t=2>");
        assertThat(m.getHeader("List-Unsubscribe-Post")).isNull();
        MimeMessage ohne = new JavaMailSenderImpl().createMimeMessage();
        EmailService.abmeldeKoepfe(ohne, " ");
        assertThat(ohne.getHeader("List-Unsubscribe")).isNull();
    }

    private MimeMessage bestaetigungOhneReset() throws Exception {
        org.mockito.Mockito.clearInvocations(sender);
        Customer k = Customer.create("Max", "kunde@example.com");
        k.requireNewConfirmation();
        mailer.sendConfirmationMail(k, laden("de"), "CARD-1", null);
        return gesendet();
    }
}
