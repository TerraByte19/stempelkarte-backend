package com.example.stemplekarte.service;

import com.example.stemplekarte.service.EmailService.AboBeiLoeschung;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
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
 *
 * Der Satz zum Abo stimmt mit dem, was bei Stripe geschah. Frueher stand
 * "Dein Abo ist gekündigt, es wird nichts mehr abgebucht" in jeder Mail,
 * auch wenn Stripe die Kuendigung abgelehnt hatte und weiter abbuchte.
 */
class KontoLoeschMailTextTest {

    private static final String GEKUENDIGT_SATZ = "Dein Abo ist gekündigt, es wird nichts mehr abgebucht";

    private JavaMailSender sender;
    private EmailService mailer;

    @BeforeEach
    void aufbau() {
        sender = mock(JavaMailSender.class);
        mailer = new EmailService(sender);
        when(sender.createMimeMessage()).thenReturn(new JavaMailSenderImpl().createMimeMessage());
        ReflectionTestUtils.setField(mailer, "enabled", true);
        ReflectionTestUtils.setField(mailer, "from", "info@stampit-app.de");
        ReflectionTestUtils.setField(mailer, "dailyLimit", 300);
    }

    private String text(AboBeiLoeschung abo) throws Exception {
        assertThat(mailer.sendLoeschungMail("laden@test.invalid", "Café <Nord>", "31.12.2026", abo)).isTrue();
        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        return MailTeile.html(fang.getValue());
    }

    @Test
    void nenntDatumUndWegZurueck() throws Exception {
        String h = text(AboBeiLoeschung.GEKUENDIGT);
        assertThat(h).contains("<b>31.12.2026</b>");
        assertThat(h).contains("rückgängig");
        assertThat(h).contains("Café &lt;Nord&gt;");
        assertThat(h).doesNotContain("Café <Nord>");
    }

    /** Ohne Guthaben genau die Mail wie vor der Guthabenkarte. */
    @Test
    void ohneGuthaben_festesDatum_keinWortVonGuthaben() throws Exception {
        assertThat(text(AboBeiLoeschung.KEINS))
                .contains("Scanner und Nachrichten sind ab sofort gesperrt, deine Kunden können keine Stempel mehr sammeln.<br><br>"
                        + "Am <b>31.12.2026</b> löschen wir deinen Laden mit allen Karten, Kunden und Stempeln endgültig.<br><br>"
                        + "War das ein Versehen?")
                .doesNotContain("Guthaben").doesNotContain("frühestens");
    }

    @Test
    void mitGuthaben_keinFestesDatum_betrag_abbuchenGehtWeiter() throws Exception {
        assertThat(mailer.sendLoeschungMail("laden@test.invalid", "Café", "31.12.2026", AboBeiLoeschung.GEKUENDIGT, 1350))
                .isTrue();
        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        assertThat(MailTeile.html(fang.getValue())).contains("<b>13,50 €</b>")
                .contains("frühestens am <b>31.12.2026</b> und erst, wenn kein Guthaben mehr offen ist")
                .contains("Abbuchen am Scanner geht deshalb weiter").contains(GEKUENDIGT_SATZ)
                .doesNotContain("Am <b>").doesNotContain("Scanner und Nachrichten sind").doesNotContain("—");
    }

    @Test
    void aboGekuendigt_sagtDas() throws Exception {
        assertThat(text(AboBeiLoeschung.GEKUENDIGT)).contains(GEKUENDIGT_SATZ);
    }

    @Test
    void keinAbo_keinSatzZumAbo() throws Exception {
        String h = text(AboBeiLoeschung.KEINS);
        assertThat(h).doesNotContain(GEKUENDIGT_SATZ);
        assertThat(h).doesNotContain("Abo");
        assertThat(h).contains("<b>31.12.2026</b>");
    }

    @Test
    void kuendigungFehlgeschlagen_versprichtNichtsFalsches() throws Exception {
        String h = text(AboBeiLoeschung.FEHLGESCHLAGEN);
        assertThat(h).doesNotContain(GEKUENDIGT_SATZ);
        assertThat(h).doesNotContain("nichts mehr abgebucht");
        assertThat(h).contains("von Hand um die Kündigung");
        assertThat(h).doesNotContain("—");
    }

    @Test
    void ohneEmpfaenger_nichts() {
        assertThat(mailer.sendLoeschungMail(" ", "Laden", "31.12.2026", AboBeiLoeschung.KEINS)).isFalse();
    }
}
