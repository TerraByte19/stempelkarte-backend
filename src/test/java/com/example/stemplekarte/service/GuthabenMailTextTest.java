package com.example.stemplekarte.service;

import com.example.stemplekarte.service.GuthabenAuffaellig.Geraet;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Was in den Mails zum Guthaben steht: Betraege, Geraete und Tage richtig, der
 * Geraetename (Fremdtext) entschaerft. Ist das Tageskontingent leer, sagt die
 * Tagesmail das dem Aufrufer, damit er es am naechsten Morgen nachholt.
 */
class GuthabenMailTextTest {

    private final JavaMailSender sender = mock(JavaMailSender.class);
    private final EmailService mailer = new EmailService(sender);

    private void bereit(int limit) {
        when(sender.createMimeMessage()).thenReturn(new JavaMailSenderImpl().createMimeMessage());
        ReflectionTestUtils.setField(mailer, "enabled", true);
        ReflectionTestUtils.setField(mailer, "from", "info@stampit-app.de");
        ReflectionTestUtils.setField(mailer, "dailyLimit", limit);
    }

    private MimeMessage geschickt() {
        ArgumentCaptor<MimeMessage> fang = ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        return fang.getValue();
    }

    private static String teil(MimeMessage m, int i) throws Exception {
        return (String) ((MimeMultipart) m.getContent()).getBodyPart(i).getContent();
    }

    @Test
    void tagesmail_jeGeraetMitAnzahlUndSumme() throws Exception {
        bereit(300);
        LocalDate gestern = LocalDate.of(2028, 4, 3);
        assertThat(mailer.sendGuthabenAuffaelligMail("laden@test.de", "Café <Mocca>", gestern, gestern, List.of(
                new Geraet("Kasse <b>1", 2, 1300, 1, 2000, 1, 0, 0, 0), new Geraet("Bar", 1, 500, 2, 7000, 2, 0, 0, 0),
                new Geraet("Dashboard", 0, 0, 0, 0, 0, 1, 3750, 1), new Geraet("Alt", 0, 0, 0, 0, 0, 0, 0, 2)))).isTrue();
        MimeMessage m = geschickt();
        assertThat(m.getSubject()).isEqualTo("Guthaben: bitte kurz prüfen");
        assertThat(teil(m, 0)).contains("am 03.04.2028 gab es",
                "Kasse <b>1: 2 Rücknahmen (13,00 €), 1 neuer Gutschein-Code (20,00 €), 1 Kartenlink gezeigt",
                "Bar: 1 Rücknahme (5,00 €), 2 neue Gutschein-Codes (70,00 €), 2 Kartenlinks gezeigt",
                "Dashboard: 1 Karte ersetzt (37,50 €), alle Geräte abgemeldet", "Alt: 2-mal alle Geräte abgemeldet");
        assertThat(teil(m, 1)).contains("Kasse &lt;b&gt;1").doesNotContain("Kasse <b>1", "<Mocca>");
    }

    @Test
    void tagesmail_mehrereTage_langeListeGekuerzt() throws Exception {
        bereit(300);
        List<Geraet> viele = new ArrayList<>();
        for (int i = 0; i < 23; i++) viele.add(new Geraet("Geraet " + i, 1, 100, 0, 0, 0, 0, 0, 0));
        mailer.sendGuthabenAuffaelligMail("laden@test.de", "Laden", LocalDate.of(2028, 4, 1), LocalDate.of(2028, 4, 3), viele);
        assertThat(teil(geschickt(), 0)).contains("vom 01.04.2028 bis 03.04.2028", "Geraet 19", "und 3 weitere")
                .doesNotContain("Geraet 20");
    }

    @Test
    void tagesmail_kontingentLeer_oderKeineAdresse_false() {
        bereit(0);
        LocalDate t = LocalDate.of(2028, 4, 3);
        List<Geraet> g = List.of(new Geraet("Bar", 1, 100, 0, 0, 0, 0, 0, 0));
        assertThat(mailer.sendGuthabenAuffaelligMail("laden@test.de", "Laden", t, t, g)).isFalse();
        assertThat(mailer.sendGuthabenAuffaelligMail(" ", "Laden", t, t, g)).isFalse();
        verify(sender, never()).send(org.mockito.ArgumentMatchers.any(MimeMessage.class));
    }

    @Test
    void grenzeErhoeht_nenntWelcheUndBeideBetraege() throws Exception {
        bereit(300);
        mailer.sendGrenzeErhoehtMail("laden@test.de", "Laden", true, 150_000, 2_000_000);
        assertThat(teil(geschickt(), 0)).contains("des ganzen Ladens von " + Geld.text(150_000) + " auf " + Geld.text(2_000_000));
    }

    @Test
    void ladengrenzeErreicht_nenntVerkauftUndGrenze() throws Exception {
        bereit(300);
        mailer.sendLadengrenzeMail("laden@test.de", "Laden", 149_900, 150_000);
        assertThat(teil(geschickt(), 0)).contains(Geld.text(149_900), Geld.text(150_000), "Abbuchen geht weiter");
    }
}
