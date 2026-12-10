package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Die Texte der Testphasen- und Zahlungs-Mails: Sperrdatum, Satz ohne
 * Listenpreis, Preis als netto zzgl. MwSt. gekennzeichnet.
 */
class TestphaseMailTextTest {

    // 29.11.2026, 12:00 Uhr Berlin
    private static final Instant ENDE = Instant.parse("2026-11-29T11:00:00Z");

    private final JavaMailSender sender = mock(JavaMailSender.class);
    private final EmailService mailer = new EmailService(sender);

    private String html(EmailService.TestMail art, String preisText) throws Exception {
        when(sender.createMimeMessage()).thenReturn(new JavaMailSenderImpl().createMimeMessage());
        ReflectionTestUtils.setField(mailer, "enabled", true);
        ReflectionTestUtils.setField(mailer, "from", "info@stampit-app.de");
        ReflectionTestUtils.setField(mailer, "dailyLimit", 300);
        Shop shop = Shop.create("laden@test.de", "hash", "Laden", 3);
        assertThat(mailer.sendTestphaseMail(shop, ENDE, art, preisText, "https://app.test/dashboard")).isTrue();
        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        return (String) fang.getValue().getContent();
    }

    @Test
    void vorbeiMail_nenntDasSperrdatumSiebenTageNachTestende() throws Exception {
        String h = html(EmailService.TestMail.VORBEI, "49 € im Monat");
        assertThat(h).contains("dein Gratis-Monat ist seit dem 29.11.2026 vorbei. Bis zum <b>06.12.2026</b> läuft");
        assertThat(h).contains("49 € im Monat");
    }

    /**
     * Stampit ist umsatzsteuerpflichtig, alle Preise sind netto. Stuende nur
     * "49 € im Monat" in der Mail, haelt ein Laden das fuer den Endbetrag und
     * wundert sich ueber 58,31 € auf dem Kontoauszug.
     */
    @Test
    void preisImmerAlsNettoZzglMwStGekennzeichnet() throws Exception {
        String h = html(EmailService.TestMail.WOCHE, "49 € im Monat");
        assertThat(h).contains("<b>49 € im Monat</b> netto zzgl. 19 % MwSt.");
    }

    @Test
    void ohneListenpreis_stehtDerAngebotsSatz() throws Exception {
        String h = html(EmailService.TestMail.WOCHE, "");
        assertThat(h).contains("Wir melden uns mit einem Angebot für deinen Laden.");
        assertThat(h).doesNotContain("Danach kostet Stampit");
    }

    // ── Zahlung selbst einrichten ───────────────────────────────────────

    private String gesendet() throws Exception {
        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        return (String) fang.getValue().getContent();
    }

    private void bereit() {
        when(sender.createMimeMessage()).thenReturn(new JavaMailSenderImpl().createMimeMessage());
        ReflectionTestUtils.setField(mailer, "enabled", true);
        ReflectionTestUtils.setField(mailer, "from", "info@stampit-app.de");
        ReflectionTestUtils.setField(mailer, "dailyLimit", 300);
    }

    @Test
    void wocheMail_mitZahlungSelbstEinrichten_fuehrtZurZahlung() throws Exception {
        bereit();
        Shop shop = Shop.create("laden@test.de", "hash", "Laden", 3);
        assertThat(mailer.sendTestphaseMail(shop, ENDE, EmailService.TestMail.WOCHE, "49 € im Monat",
                "https://app.test/profil", true)).isTrue();
        String h = gesendet();
        assertThat(h).contains("Zahlung einrichten").contains("Abgebucht wird erst, wenn der Gratis-Monat vorbei ist");
        assertThat(h).doesNotContain("Melde dich bei uns");
    }

    @Test
    void zahlungEingerichtet_nenntDieErsteAbbuchung() throws Exception {
        bereit();
        assertThat(mailer.sendZahlungMail("laden@test.de", "Café <Test>", false,
                EmailService.ZahlungMail.EINGERICHTET_SPAETER, "29.12.2026", "https://app.test/profil")).isTrue();
        String h = gesendet();
        assertThat(h).contains("Die erste Abbuchung kommt am <b>29.12.2026</b>, bis dahin ist alles gratis. ");
        assertThat(h).contains("Die Rechnung mit ausgewiesener MwSt.");
        // Der Ladenname ist Nutzereingabe und wird entschaerft.
        assertThat(h).contains("Café &lt;Test&gt;").doesNotContain("<Test>");
    }

    /** Fehler: ein Laden, der vorausbezahlt hat, las "bis dahin ist alles gratis". */
    @Test
    void zahlungEingerichtet_vorausbezahlt_sprichtNichtVonGratis() throws Exception {
        bereit();
        assertThat(mailer.sendZahlungMail("laden@test.de", "Laden", false,
                EmailService.ZahlungMail.EINGERICHTET_BEZAHLT, "01.03.2027", "https://app.test/profil")).isTrue();
        assertThat(gesendet())
                .contains("Die erste Abbuchung kommt am <b>01.03.2027</b>, bis dahin hast du schon bezahlt. ")
                .doesNotContainIgnoringCase("gratis");
    }

    @Test
    void zahlungFehlgeschlagen_nenntDasSperrdatum() throws Exception {
        bereit();
        assertThat(mailer.sendZahlungMail("laden@test.de", "Laden", false,
                EmailService.ZahlungMail.FEHLGESCHLAGEN, "08.12.2026", "https://app.test/profil")).isTrue();
        String h = gesendet();
        assertThat(h).contains("Bis zum <b>08.12.2026</b> läuft noch alles weiter")
                .contains("Zahlung prüfen")
                .contains("bleiben vollständig erhalten");
    }

    /**
     * Frueher: "Bitte prüfe deine IBAN". Der Laden aenderte die IBAN dann
     * extra im Kundenportal, obwohl es reicht, die offene Rechnung mit der
     * richtigen IBAN zu zahlen - die gilt seit ZahlungsmittelAbgleich auch
     * fuer die naechsten Abbuchungen.
     */
    @Test
    void zahlungFehlgeschlagen_sagtWieManNachzahlt_undDassDieNeueIbanBleibt() throws Exception {
        bereit();
        assertThat(mailer.sendZahlungMail("laden@test.de", "Laden", false,
                EmailService.ZahlungMail.FEHLGESCHLAGEN, "08.12.2026", "https://app.test/profil")).isTrue();
        String h = gesendet();
        assertThat(h).contains("Bitte zahle die offene Rechnung")
                .contains("„Jetzt zahlen“")
                .contains("gilt dann auch für alle weiteren Abbuchungen")
                .doesNotContain("prüfe deine IBAN")
                .doesNotContain("—");
    }

    @Test
    void betreiberHinweis_gehtAnDieBetreiberAdresse() throws Exception {
        bereit();
        assertThat(mailer.sendBetreiberHinweis("chef@test.de", "Abbuchung fehlgeschlagen: Laden", "Text <b>")).isTrue();
        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        assertThat(fang.getValue().getAllRecipients()[0].toString()).isEqualTo("chef@test.de");
        assertThat((String) fang.getValue().getContent()).contains("Text &lt;b&gt;");
    }

    /** Frueher ging der Hinweis ohne Adresse an MAIL_FROM - die liest keiner. Er steht jetzt im Admin-Panel. */
    @Test
    void betreiberHinweis_ohneAdresse_keinRueckfallAufDenAbsender() throws Exception {
        bereit();
        assertThat(mailer.sendBetreiberHinweis("", "Abbuchung fehlgeschlagen: Laden", "Text")).isFalse();
        assertThat(mailer.sendBetreiberHinweis(null, "Abbuchung fehlgeschlagen: Laden", "Text")).isFalse();
        verify(sender, org.mockito.Mockito.never()).send(org.mockito.ArgumentMatchers.any(MimeMessage.class));
    }

    @Test
    void zahlungMail_ohneAdresse_gehtNichtRaus() {
        assertThat(mailer.sendZahlungMail(" ", "Laden", false, EmailService.ZahlungMail.FEHLGESCHLAGEN, "", "x")).isFalse();
    }

    // ── Bezahlen nur auf der Website ────────────────────────────────────

    private static final String WEBSITE_LINK = "auf unserer Website unter <a href=\"https://app.test/profil\"";

    /**
     * Fehler: alle Mails schickten "in die App unter „Dein Preis“". In der
     * iPhone-App ist Bezahlen aber ausgeblendet, der Laden suchte vergeblich.
     */
    @Test
    void alleMailsZurZahlung_fuehrenAufDieWebsite() throws Exception {
        bereit();
        Shop shop = Shop.create("laden@test.de", "hash", "Laden", 3);
        shop.setGratisMonat(true);
        for (var art : EmailService.TestMail.values()) {
            assertThat(mailer.sendTestphaseMail(shop, ENDE, art, "49 € im Monat", "https://app.test/profil", true)).isTrue();
        }
        for (var art : EmailService.ZahlungMail.values()) {
            assertThat(mailer.sendZahlungMail("laden@test.de", "Laden", false, art, "08.12.2026", "https://app.test/profil")).isTrue();
        }
        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        int anzahl = EmailService.TestMail.values().length + EmailService.ZahlungMail.values().length;
        verify(sender, org.mockito.Mockito.times(anzahl)).send(fang.capture());
        for (MimeMessage m : fang.getAllValues()) {
            String h = (String) m.getContent();
            assertThat(h).as(m.getSubject()).doesNotContain("in der App").doesNotContain("/dashboard")
                    .contains("href=\"https://app.test/profil\" style=\"display:inline-block")
                    .contains("Bist du dort nicht angemeldet, tippe auf „Anmelden“");
            // Zurueckgebucht: der Text bittet um eine Meldung, nur der Knopf fuehrt zur Zahlung.
            if (!m.getSubject().contains("zurückgebucht")) assertThat(h).as(m.getSubject()).contains(WEBSITE_LINK);
        }
    }

    /** Fehler: "ist vorbei" und im selben Text "Abgebucht wird erst, wenn der Gratis-Monat vorbei ist". */
    @Test
    void vorbeiMail_versprichtKeineSpaetereAbbuchung() throws Exception {
        bereit();
        Shop shop = Shop.create("laden@test.de", "hash", "Laden", 3);
        shop.setGratisMonat(true);
        assertThat(mailer.sendTestphaseMail(shop, ENDE, EmailService.TestMail.VORBEI, "49 € im Monat",
                "https://app.test/profil", true)).isTrue();
        assertThat(gesendet()).contains("dein Gratis-Monat ist seit dem 29.11.2026 vorbei")
                .doesNotContain("Abgebucht wird erst");
    }

    /** Kann der Laden nicht selbst zahlen, bleibt es beim Dashboard und "Melde dich". */
    @Test
    void ohneSelbstZahlen_bleibtDasDashboard() throws Exception {
        assertThat(html(EmailService.TestMail.WOCHE, "49 € im Monat"))
                .contains("href=\"https://app.test/dashboard\"").contains("Melde dich bei uns")
                .doesNotContain("Dein Preis").doesNotContain("nicht angemeldet");
    }

    // ── Laden ohne Gratis-Monat (E-Mail hatte schon einen) ──────────────

    private String ohneGratisMonat(EmailService.TestMail art, boolean zahlungMoeglich) throws Exception {
        bereit();
        Shop shop = Shop.create("laden@test.de", "hash", "Laden", 3);
        shop.setGratisMonat(false);
        assertThat(mailer.sendTestphaseMail(shop, ENDE, art, "49 € im Monat",
                zahlungMoeglich ? "https://app.test/profil" : "https://app.test/dashboard", zahlungMoeglich)).isTrue();
        var fang = org.mockito.ArgumentCaptor.forClass(MimeMessage.class);
        verify(sender).send(fang.capture());
        String betreff = fang.getValue().getSubject();
        return betreff + " | " + fang.getValue().getContent();
    }

    /** Fehler: "dein Gratis-Monat ist seit dem ... vorbei" an einen Laden, der nie einen hatte. */
    @Test
    void gesperrtMail_ohneGratisMonat_sprichtNichtVomGratisMonat() throws Exception {
        String h = ohneGratisMonat(EmailService.TestMail.GESPERRT, true);
        assertThat(h).doesNotContainIgnoringCase("gratis");
        assertThat(h).contains("Scanner und Nachrichten sind jetzt gesperrt")
                .contains("bleiben vollständig erhalten")
                .contains("Zahlung einrichten");
    }

    @Test
    void vorbeiMail_ohneGratisMonat_nenntSperrdatumOhneGratisMonat() throws Exception {
        String h = ohneGratisMonat(EmailService.TestMail.VORBEI, true);
        assertThat(h).doesNotContainIgnoringCase("gratis");
        // Nach "Hallo Laden," geht der Satz klein weiter.
        assertThat(h).contains("Hallo Laden,<br><br>bis zum <b>06.12.2026</b>")
                .contains("<b>49 € im Monat</b> netto zzgl. 19 % MwSt.")
                .contains("Richte jetzt " + WEBSITE_LINK)
                .contains(" deine Zahlung ein, dann läuft alles");
    }

    /** Review: Kann der Laden nicht selbst zahlen, sagt der Text "Melde dich" - der Betreff darf nicht "Zahlung einrichten" sagen. */
    @Test
    void vorbeiMail_ohneGratisMonat_ohneSelbstZahlen_betreffNeutral() throws Exception {
        String h = ohneGratisMonat(EmailService.TestMail.VORBEI, false);
        assertThat(h).doesNotContainIgnoringCase("gratis")
                .doesNotContain("Richte jetzt die Zahlung ein")
                .contains("So geht es mit Stampit weiter – Stampit | ")
                .contains("Melde dich bei uns");
    }

    @Test
    void gesperrtMail_mitGratisMonat_wieBisher() throws Exception {
        bereit();
        Shop shop = Shop.create("laden@test.de", "hash", "Laden", 3);
        shop.setGratisMonat(true);
        assertThat(mailer.sendTestphaseMail(shop, ENDE, EmailService.TestMail.GESPERRT, "49 € im Monat",
                "https://app.test/profil", true)).isTrue();
        assertThat(gesendet()).contains("dein Gratis-Monat ist seit dem 29.11.2026 vorbei");
    }
}
