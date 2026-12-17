package com.example.stemplekarte.service;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.Shop;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.io.UnsupportedEncodingException;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Versendet alle E-Mails der Plattform über SMTP (z.B. Brevo).
 *
 * Absender-Adresse = MAIL_FROM (zentral, bei Brevo verifiziert).
 * Absender-Name    = "Café Mocca über Stampit" (Mails eines Ladens), sonst "Stampit".
 * Reply-To         = info@stampit-app.de; der Newsletter setzt die E-Mail des Ladens.
 * Jede Mail hat neben dem HTML einen Klartext-Teil (send).
 *
 * Solange MAIL_ENABLED=false ist, wird nur geloggt statt gesendet —
 * so läuft die App auch ohne fertiges Brevo-Setup.
 *
 * BRANDING: Mails, die im Namen eines Ladens verschickt werden
 * (Bestätigung, Newsletter, "Karte voll"), zeigen das Logo des Ladens und
 * ein Markenband in den Farben des Kartendesigns. Kein Hero-Bild mehr: das
 * ist der Wallet-Streifen (1125x369) und in einer Mail ein angeschnittenes
 * Logo.
 *
 * Im Log stehen Empfaenger nur gekuerzt (LogMaske), Betreffzeilen ja.
 */
@Service
public class EmailService {

    private static final Logger log = LoggerFactory.getLogger(EmailService.class);

    /**
     * „Dein Preis“ auf der Website: steht im Profil ganz oben. Die Mails nennen
     * nie "in der App": in der Laden-App ist Bezahlen ausgeblendet (Apple 3.1.1).
     */
    static final String PREIS_PFAD = "/profil";

    private final JavaMailSender mailSender;

    @Value("${stempelkarte.mail.enabled:false}")
    private boolean enabled;

    @Value("${stempelkarte.mail.from:}")
    private String from;

    /** Reply-To jeder Mail, die nicht selbst eins setzt (send). */
    static final String STANDARD_ANTWORT_AN = "info@stampit-app.de";

    @Value("${stempelkarte.mail.reply-to:" + STANDARD_ANTWORT_AN + "}")
    private String antwortAn = STANDARD_ANTWORT_AN;

    /** Absender-Name von Systemmails ohne Laden. */
    static final String STAMPIT = "Stampit";

    @Value("${stempelkarte.base-url:http://localhost:8080}")
    private String baseUrl;

    // Globales Tages-Limit für ALLE versendeten Mails (Schutz gegen
    // verteilte Angriffe + Brevo-Kontingent). Per ENV anpassbar, wenn du
    // den Brevo-Plan upgradest (z.B. von 300 auf 20000).
    // Standard 300 = Brevo-Free-Limit.
    @Value("${stempelkarte.mail.daily-limit:300}")
    private int dailyLimit;

    // Zähler für heute versendete Mails. Wird automatisch zurückgesetzt,
    // sobald ein neuer Tag beginnt. Liegt im Arbeitsspeicher — bei einem
    // Server-Neustart (Render-Deploy) startet der Zähler bei 0, was
    // unkritisch ist (im schlimmsten Fall ein paar Mails mehr).
    private final AtomicInteger sentToday = new AtomicInteger(0);
    private volatile LocalDate counterDate = LocalDate.now();
    // Damit die 80%-Warnung nur einmal pro Tag geloggt wird:
    private volatile boolean warned = false;

    public EmailService(JavaMailSender mailSender) {
        this.mailSender = mailSender;
    }

    // ── 1. Bestätigungs-Mail (Double-Opt-In) ─────────────────────────────
    // Der Bestätigungs-Link bestätigt die E-Mail UND führt direkt zur
    // Stempelkarte (mit Apple/Google Wallet Buttons), da customerId+cardId
    // mitgegeben werden. Zeigt Hero-Bild + Logo des Ladens im Header.
    //
    // willkommenText: gesetzt, solange das Willkommensgeschenk der Karte offen
    // ist. Dann steht es in der Mail - der Grund, warum der Kunde sich
    // angemeldet hat, ist auch der beste Grund, den Link zu klicken.
    @Async
    public void sendConfirmationMail(Customer customer, Shop shop, String cardId,
                                     String willkommenText) {
        if (customer.getConfirmToken() == null) return; // schon bestätigt

        String lang = Texts.sprache(customer, shop);
        // Selbst angemeldet: Name frei gewaehlt, die Mail geht an eine eingetippte Adresse (LadenNameMail).
        String shopName = LadenNameMail.fuer(shop);
        String confirmUrl = com.example.stemplekarte.config.KundenLink.basis(baseUrl) + "/mail/confirm?token=" + customer.getConfirmToken()
                + "&customerId=" + customer.getId() + "&cardId=" + cardId;
        String deleteUrl  = com.example.stemplekarte.config.KundenLink.basis(baseUrl) + "/mail/delete-request?c=" + customer.getId()
                + "&s=" + shop.getId();

        String html = seite(
                lang, shop,
                Texts.t(lang, "mail.confirm_preview"),
                textBlock(Texts.t(lang, "mail.confirm_title", shopName),
                        anrede(Texts.t(lang, "mail.confirm_body", ANREDE, esc(shopName)), customer.getName()))
                        + willkommenBlock(lang, willkommenText)
                        + knopfBlock(Texts.t(lang, "mail.confirm_button"), confirmUrl,
                        shop.getColorBackground() != null ? shop.getColorBackground() : STAMPIT_FARBE)
                        + textBlock(null,
                        "<span style=\"font-size:13px;color:#8a8a95\">"
                                + Texts.t(lang, "mail.confirm_ignore") + "</span>"),
                deleteUrl
        );

        // Kunde ohne E-Mail: die Platzhalter-Adresse nie anschreiben.
        if (customer.isOhneMail()) return;
        send(customer.getEmail(), lang, shopName, null,
                Texts.t(lang, "mail.confirm_subject", shopName), html);
    }

    /** Leer ohne Geschenk - dann ist die Mail Zeichen fuer Zeichen wie vorher. */
    String willkommenBlock(String willkommenText) {
        return willkommenBlock(Texts.STANDARD, willkommenText);
    }

    String willkommenBlock(String lang, String willkommenText) {
        if (willkommenText == null || willkommenText.isBlank()) return "";
        String text = willkommenText.trim();
        // "Erster Kaffee gratis!" soll nicht als "gratis!." enden.
        String ende = text.matches(".*[.!?]$") ? " " : ". ";
        return textBlock(null, "🎁 <b>" + Texts.t(lang, "mail.gift_label") + "</b> " + esc(text)
                + ende + Texts.t(lang, "mail.gift_hint"));
    }

    // ── 2. Lösch-Bestätigungs-Mail (Schritt 2, Sicherheits-Mail) ─────────
    // Generische StampIT-Mail, kein Laden-Branding: was geloescht wird, waehlt
    // der Kunde erst auf der Seite hinter dem Knopf.
    /**
     * Sicherheitsnetz fuer den Newsletter: bei "Newsletter aus"
     * (Shop.mailsAus, vom Admin) geht keiner raus. Die Endpunkte sperren
     * schon vorher (TarifPruefung.pruefeMails). Alle anderen Mails
     * (Bestaetigung, Loeschung, Testphase) laufen normal weiter.
     */
    private static boolean mailsAus(Shop shop) {
        if (shop != null && shop.isMailsAus()) {
            log.info("[MAIL] Nicht gesendet: Newsletter aus fuer Laden {}", shop.getId());
            return true;
        }
        return false;
    }

    /** shopId: Laden, aus dessen Mail die Anfrage kam. Null = unbekannt (alter Link), dann zeigt die Seite alle. */
    @Async
    public void sendDeletionMail(Customer customer, String shopId) {
        sendDeletionMail(customer, shopId, null);
    }

    /** warnungHtml = welches Guthaben dabei verloren geht, schon escaped. Null = kein Hinweis. */
    public void sendDeletionMail(Customer customer, String shopId, String warnungHtml) {
        String deleteConfirmUrl = com.example.stemplekarte.config.KundenLink.basis(baseUrl) + "/mail/delete-confirm?token=" + customer.getDeleteToken()
                + (shopId == null ? "" : "&s=" + shopId);
        String lang = Texts.sprache(customer, null);
        // Ist der Link benutzt, fuehrt er zu keinem Kunden mehr: die Seite dann trotzdem in seiner Sprache.
        deleteConfirmUrl += "&l=" + lang;

        String html = seite(
                lang, null,
                Texts.t(lang, "mail.delete_preview"),
                textBlock(Texts.t(lang, "mail.delete_title"),
                        anrede(Texts.t(lang, "mail.delete_body", ANREDE), customer.getName()))
                        + (warnungHtml == null ? ""
                        : textBlock(null, "<b style=\"color:#8c1d13\">" + warnungHtml + "</b>"))
                        + knopfBlock(Texts.t(lang, "mail.delete_button"), deleteConfirmUrl, "#c0392b")
                        + textBlock(null,
                        "<span style=\"font-size:13px;color:#8a8a95\">"
                                + Texts.t(lang, "mail.delete_valid") + " "
                                + Texts.t(lang, "mail.delete_ignore") + "</span>"),
                null
        );

        if (customer.isOhneMail()) return;
        send(customer.getEmail(), Texts.t(lang, "mail.delete_subject"), html);
    }

    // ── 3. Newsletter / Werbe-Mail eines Ladens ──────────────────────────

    /**
     * Was der Laden geschrieben hat. Gilt fuer alle Empfaenger gleich.
     *
     * ueberschrift, knopfText und knopfUrl sind optional - leer heisst,
     * der Block faellt weg. Ein Knopf ohne Ziel waere ein toter Klick,
     * deshalb zaehlt nur, wenn beides da ist.
     */
    public record NewsletterInhalt(String subject, String ueberschrift, String text,
                                   List<String> imageUrls, boolean bilderUeberText,
                                   String knopfText, String knopfUrl) {}

    /** Was sich pro Empfaenger unterscheidet. */
    public record NewsletterEmpfaenger(String email, int stempel, int benoetigt,
                                       String belohnung, String unsubscribeUrl,
                                       String deleteUrl) {}

    // unsubscribeUrl ist Pflicht (UWG): jeder Empfänger kann sich abmelden.
    //
    // Bewusst NICHT @Async: der Aufrufer (NewsletterService) laeuft schon im
    // Hintergrund und braucht pro Empfaenger das echte Ergebnis. Gibt true
    // zurueck, wenn der Mailserver die Mail angenommen hat.
    public boolean sendNewsletterMail(Shop shop, String replyTo,
                                      NewsletterInhalt inhalt, NewsletterEmpfaenger e) {
        if (mailsAus(shop)) return false;
        String lang = Texts.sprache(shop);
        String shopName = LadenNameMail.fuer(shop);
        String farbe = (shop.getColorBackground() != null) ? shop.getColorBackground() : STAMPIT_FARBE;

        StringBuilder bilder = new StringBuilder();
        if (inhalt.imageUrls() != null) {
            for (String url : inhalt.imageUrls()) {
                if (url == null || url.isBlank()) continue;
                bilder.append(bildBlock(url));
            }
        }

        String text = textBlock(inhalt.ueberschrift(),
                esc(inhalt.text()).replace("\n", "<br>"));

        StringBuilder inneres = new StringBuilder();
        if (inhalt.bilderUeberText()) inneres.append(bilder).append(text);
        else inneres.append(text).append(bilder);

        inneres.append(stempelstand(lang, e, farbe));

        // Knopf nur, wenn der Laden Text UND Ziel gesetzt hat.
        if (inhalt.knopfText() != null && !inhalt.knopfText().isBlank()
                && inhalt.knopfUrl() != null && !inhalt.knopfUrl().isBlank()) {
            inneres.append(knopfBlock(inhalt.knopfText(), inhalt.knopfUrl(), farbe));
        }

        String html = seite(
                lang, shop,
                inhalt.ueberschrift() != null && !inhalt.ueberschrift().isBlank()
                        ? inhalt.ueberschrift() : inhalt.text(),
                inneres.toString(),
                e.deleteUrl(),
                "<a href=\"" + attr(e.unsubscribeUrl()) + "\" style=\"color:#8a8a95\">"
                        + Texts.t(lang, "mail.unsubscribe", esc(shopName)) + "</a>"
        );

        return send(e.email(), lang, shopName, replyTo, inhalt.subject(), html, e.unsubscribeUrl());
    }

    /**
     * "Dein Stand: 7 von 10 Stempeln". Der Grund, warum diese Mail nicht
     * wie Werbung wirkt: sie sagt dem Gast etwas ueber ihn selbst.
     */
    private String stempelstand(String lang, NewsletterEmpfaenger e, String farbe) {
        if (e.benoetigt() <= 0) return "";
        int stand = Math.min(e.stempel(), e.benoetigt());
        int fehlen = e.benoetigt() - stand;

        String zweiteZeile;
        if (fehlen == 0) {
            zweiteZeile = (e.belohnung() != null && !e.belohnung().isBlank())
                    ? Texts.t(lang, "mail.stand_ready_named", esc(e.belohnung()))
                    : Texts.t(lang, "mail.stand_ready");
        } else if (e.belohnung() != null && !e.belohnung().isBlank()) {
            zweiteZeile = Texts.t(lang, "mail.stand_left_named", fehlen, esc(e.belohnung()));
        } else {
            zweiteZeile = Texts.t(lang, "mail.stand_left", fehlen);
        }

        return infoBlock(Texts.t(lang, "mail.stand") + "<b style=\"color:" + attr(farbe) + ";\">"
                + Texts.t(lang, "mail.stand_of", stand, e.benoetigt()) + "</b><br>"
                + "<span style=\"font-size:14px;color:#70707c;\">" + zweiteZeile + "</span>");
    }

    // ── 4. Testphase: vier Mails an den Laden ─────────────────────────────

    /** Die vier Mails rund um das Ende der Gratis-Testphase. */
    public enum TestMail { WOCHE, MORGEN, VORBEI, GESPERRT }

    /**
     * preisText: z. B. "49 € im Monat" (netto, die Mail haengt "zzgl. MwSt." an);
     * leer = kein Listenpreis (auf Anfrage).
     * bis = Ende der Testphase. Gesperrt wird Shop.SCHONFRIST_TAGE spaeter.
     * Nicht @Async: der Laeufer merkt sich nur eine Mail, die wirklich rausging.
     */
    public boolean sendTestphaseMail(Shop shop, java.time.Instant bis, TestMail art, String preisText,
                                     String dashboardUrl) {
        return sendTestphaseMail(shop, bis, art, preisText, dashboardUrl, false);
    }

    /**
     * zahlungMoeglich: der Laden kann die Zahlung selbst einrichten
     * (ZahlungService). Dann fuehrt die Mail dorthin statt zu "melde dich",
     * und url ist die Seite mit „Dein Preis“ (PREIS_PFAD), sonst das Dashboard.
     */
    public boolean sendTestphaseMail(Shop shop, java.time.Instant bis, TestMail art, String preisText,
                                     String url, boolean zahlungMoeglich) {
        java.time.format.DateTimeFormatter f = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")
                .withZone(java.time.ZoneId.of("Europe/Berlin"));
        String datum = f.format(bis);
        String sperrDatum = f.format(bis.plus(java.time.Duration.ofDays(Shop.SCHONFRIST_TAGE)));
        String hallo = "Hallo " + esc(LadenNameMail.fuer(shop)) + ",<br><br>";
        // Ohne Gratis-Monat (E-Mail hatte schon einen): kein Wort davon, sonst gleich.
        boolean gratis = shop.hatteGratisMonat();
        String preis = preisText == null || preisText.isBlank()
                ? "Wir melden uns mit einem Angebot für deinen Laden."
                : (gratis ? "Danach kostet Stampit <b>" : "Stampit kostet <b>")
                        + esc(preisText) + "</b> netto zzgl. 19 % MwSt., alle Funktionen inklusive.";
        String bleibt = "<b>Deine Kunden, Karten und Stempel bleiben vollständig erhalten.</b> ";
        String melden = zahlungMoeglich
                ? "Richte jetzt " + aufDerWebsite(url) + " deine Zahlung ein, dann läuft alles ohne Pause weiter."
                        // Nach dem Ende waere der Satz falsch: dann wird gleich abgebucht.
                        + (gratis && art != TestMail.VORBEI ? " Abgebucht wird erst, wenn der Gratis-Monat vorbei ist." : "")
                : "Melde dich bei uns, dann läuft alles ohne Pause weiter.";
        String weiter = zahlungMoeglich
                ? "Richte " + aufDerWebsite(url) + " deine Zahlung ein, dann geht es sofort weiter."
                : "Melde dich bei uns, dann geht es sofort weiter.";
        String betreff;
        String ueberschrift;
        String text;
        switch (art) {
            case WOCHE -> {
                betreff = "Dein Gratis-Monat endet am " + datum + " – Stampit";
                ueberschrift = "Noch eine Woche gratis";
                text = hallo + "dein Gratis-Monat endet am <b>" + datum + "</b>. " + preis + "<br><br>" + melden;
            }
            case MORGEN -> {
                betreff = "Dein Gratis-Monat endet morgen – Stampit";
                ueberschrift = "Morgen endet dein Gratis-Monat";
                text = hallo + "dein Gratis-Monat endet am <b>" + datum + "</b>. " + preis + "<br><br>" + melden;
            }
            case VORBEI -> {
                // Ohne Gratis-Monat: Betreff passend zum Weg im Text (Zahlung einrichten oder melden).
                ueberschrift = gratis ? "Dein Gratis-Monat ist vorbei"
                        : zahlungMoeglich ? "Richte jetzt die Zahlung ein" : "So geht es mit Stampit weiter";
                betreff = ueberschrift + " – Stampit";
                // Ohne den ersten Satz geht es nach "Hallo ...," klein weiter.
                text = hallo + (gratis ? "dein Gratis-Monat ist seit dem " + datum + " vorbei. Bis" : "bis")
                        + " zum <b>" + sperrDatum + "</b> läuft noch alles weiter. "
                        + "Danach sind Scanner und Nachrichten gesperrt.<br><br>"
                        + preis + "<br><br>" + bleibt + melden;
            }
            default -> {
                betreff = "Scanner und Nachrichten sind gesperrt – Stampit";
                ueberschrift = "Scanner und Nachrichten sind gesperrt";
                text = hallo + (gratis ? "dein Gratis-Monat ist seit dem " + datum + " vorbei. " : "")
                        + "Scanner und Nachrichten sind jetzt gesperrt.<br><br>"
                        + bleibt + weiter;
            }
        }
        // Mail an den Laden, bisher nur Deutsch.
        String html = seite(Texts.STANDARD, null, ueberschrift,
                textBlock(ueberschrift, text)
                        + knopfBlock(zahlungMoeglich ? "Zahlung einrichten" : "Zum Dashboard", url, STAMPIT_FARBE)
                        + (zahlungMoeglich ? textBlock(null, ANMELDE_HINWEIS) : ""),
                null);
        return send(shop.getEmail(), betreff, html);
    }

    // ── 5. Zahlung per Lastschrift: Mails an den Laden ────────────────────

    /** Mails rund um die Zahlung ueber Stripe (ZahlungService). */
    public enum ZahlungMail {
        /** Erste Abbuchung nach dem Gratis-Monat. */
        EINGERICHTET_SPAETER,
        /** Erste Abbuchung spaeter, weil der Laden bis dahin schon bezahlt hat (kein Gratis-Monat). */
        EINGERICHTET_BEZAHLT,
        EINGERICHTET_SOFORT, FEHLGESCHLAGEN, ZURUECKGEHOLT
    }

    /**
     * datum: bei EINGERICHTET die naechste Abbuchung, sonst der Tag, ab dem
     * gesperrt wird (TT.MM.JJJJ, darf leer sein). selbstAngemeldet: Laden kam
     * ueber die Selbst-Anmeldung, dann wird der Name entschaerft (LadenNameMail).
     * preisUrl: Seite mit „Dein Preis“ auf der Website (PREIS_PFAD).
     */
    public boolean sendZahlungMail(String an, String ladenName, boolean selbstAngemeldet, ZahlungMail art, String datum, String preisUrl) {
        if (an == null || an.isBlank()) return false;
        String hallo = "Hallo " + esc(LadenNameMail.fuer(ladenName, selbstAngemeldet)) + ",<br><br>";
        // Preise sind netto: die Abbuchung ist der Betrag zzgl. MwSt., die
        // Rechnung weist sie aus (Steuersatz STRIPE_TAX_RATE im ZahlungService).
        String rechnung = "Die Rechnung mit ausgewiesener MwSt. bekommst du jedes Mal per Mail "
                + "von unserem Zahlungsdienst Stripe.";
        String betreff;
        String ueberschrift;
        String text;
        String knopf;
        switch (art) {
            case EINGERICHTET_SPAETER, EINGERICHTET_BEZAHLT -> {
                betreff = "Deine Zahlung ist eingerichtet – Stampit";
                ueberschrift = "Deine Zahlung ist eingerichtet";
                text = hallo + "danke, die SEPA-Lastschrift für Stampit ist eingerichtet. "
                        + (datum.isBlank() ? "" : "Die erste Abbuchung kommt am <b>" + esc(datum) + "</b>, "
                                + (art == ZahlungMail.EINGERICHTET_SPAETER
                                        ? "bis dahin ist alles gratis. " : "bis dahin hast du schon bezahlt. "))
                        + rechnung + "<br><br>IBAN ändern oder kündigen kannst du jederzeit "
                        + aufDerWebsite(preisUrl) + ".";
                knopf = "Zahlung ansehen";
            }
            case EINGERICHTET_SOFORT -> {
                betreff = "Deine Zahlung ist eingerichtet – Stampit";
                ueberschrift = "Deine Zahlung ist eingerichtet";
                text = hallo + "danke, die SEPA-Lastschrift für Stampit ist eingerichtet. "
                        + "Die erste Abbuchung läuft jetzt"
                        + (datum.isBlank() ? ". " : ", die nächste kommt am <b>" + esc(datum) + "</b>. ")
                        + rechnung + "<br><br>IBAN ändern oder kündigen kannst du jederzeit "
                        + aufDerWebsite(preisUrl) + ".";
                knopf = "Zahlung ansehen";
            }
            case FEHLGESCHLAGEN -> {
                betreff = "Die Abbuchung für Stampit hat nicht geklappt";
                ueberschrift = "Die Abbuchung hat nicht geklappt";
                text = hallo + "wir konnten den Betrag für Stampit nicht von deinem Konto abbuchen. "
                        // Mit der IBAN, mit der der Laden nachzahlt, bucht Stripe auch
                        // kuenftig ab (ZahlungsmittelAbgleich) - kein extra Aendern noetig.
                        + "Bitte zahle die offene Rechnung: Tippe " + aufDerWebsite(preisUrl) + " auf „Zahlung prüfen“ "
                        + "und dann auf „Jetzt zahlen“. Stimmt deine IBAN nicht, gib dabei einfach die richtige ein. "
                        + "Sie gilt dann auch für alle weiteren Abbuchungen."
                        + (datum.isBlank() ? "" : "<br><br>Bis zum <b>" + esc(datum) + "</b> läuft noch alles weiter. "
                        + "Danach sind Scanner und Nachrichten gesperrt.")
                        + "<br><br><b>Deine Kunden, Karten und Stempel bleiben vollständig erhalten.</b>";
                knopf = "Zahlung prüfen";
            }
            default -> {
                betreff = "Eine Lastschrift für Stampit wurde zurückgebucht";
                ueberschrift = "Eine Lastschrift wurde zurückgebucht";
                text = hallo + "eine Abbuchung für Stampit wurde von deiner Bank zurückgebucht. "
                        + "War das ein Versehen, melde dich bitte kurz bei uns."
                        + (datum.isBlank() ? "" : "<br><br>Bis zum <b>" + esc(datum) + "</b> läuft noch alles weiter. "
                        + "Danach sind Scanner und Nachrichten gesperrt.")
                        + "<br><br><b>Deine Kunden, Karten und Stempel bleiben vollständig erhalten.</b>";
                knopf = "Zahlung prüfen";
            }
        }
        String html = seite(Texts.STANDARD, null, ueberschrift,
                textBlock(ueberschrift, text) + knopfBlock(knopf, preisUrl, STAMPIT_FARBE)
                        + textBlock(null, ANMELDE_HINWEIS), null);
        return send(an, betreff, html);
    }

    // ── 6. Loeschung nach Vertragsende (LadenLoeschService) ──────────────

    /**
     * Eine Woche vor der Loeschung: an den Laden, mit dem Datum und wie er
     * seine Kundendaten vorher bekommt. vertragEnde und loeschDatum als
     * TT.MM.JJJJ. exportInApp: der CSV-Export ist in der App (sonst: "melde
     * dich", AGB § 12 Abs. 8). Nicht @Async: der Laeufer merkt sich nur eine
     * Mail, die wirklich rausging.
     */
    public boolean sendLoeschHinweisMail(Shop shop, String vertragEnde, String loeschDatum, int fristTage,
                                         String dashboardUrl, String preisUrl, boolean exportInApp) {
        if (shop == null || shop.getEmail() == null || shop.getEmail().isBlank()) return false;
        String betreff = "Deine Daten bei Stampit werden am " + loeschDatum + " gelöscht";
        String ueberschrift = "Deine Daten werden bald gelöscht";
        String export = exportInApp
                ? "Möchtest du die Daten deiner Kunden behalten, lade sie vorher herunter: "
                        + "in der App unter „Kunden“ mit „Kundendaten exportieren (CSV)“. "
                        + "Das geht bis zur Löschung, auch wenn Scanner und Nachrichten gesperrt sind."
                : "Möchtest du die Daten deiner Kunden behalten, melde dich bis dahin bei uns. "
                        + "Wir stellen sie dir dann bereit.";
        String text = "Hallo " + esc(LadenNameMail.fuer(shop)) + ",<br><br>"
                + "dein Vertrag mit Stampit ist seit dem " + esc(vertragEnde) + " beendet. "
                + fristTage + " Tage nach Vertragsende löschen wir alle Daten deines Ladens: "
                + "Karten, Kunden, Stempel und Bilder. Die Wallet-Karten deiner Kunden werden dann ungültig.<br><br>"
                + "<b>Die Löschung ist am " + esc(loeschDatum) + ".</b> Sie lässt sich nicht rückgängig machen.<br><br>"
                + export + "<br><br>"
                + "Möchtest du Stampit weiter nutzen, richte " + aufDerWebsite(preisUrl) + " die Zahlung wieder ein. "
                + "Dann wird nichts gelöscht. " + ANMELDE_HINWEIS;
        String html = seite(Texts.STANDARD, null, ueberschrift,
                textBlock(ueberschrift, text) + knopfBlock("Zum Dashboard", dashboardUrl, STAMPIT_FARBE), null);
        return send(shop.getEmail(), betreff, html);
    }

    /**
     * Eine Woche vor der Loeschung eines Ladens, der seit fast drei Monaten
     * wegen fehlender Zahlung gesperrt ist (NichtzahlerLoeschung). In der
     * Sprache des Ladens. Datumsangaben als TT.MM.JJJJ. Nicht @Async: der
     * Laeufer merkt sich nur eine Mail, die wirklich rausging.
     * preisUrl: Seite mit „Dein Preis“ auf der Website (PREIS_PFAD).
     */
    public boolean sendNichtzahlerMail(Shop shop, String gesperrtSeit, String loeschDatum,
                                       String preisUrl, boolean exportInApp) {
        if (shop == null || shop.getEmail() == null || shop.getEmail().isBlank()) return false;
        String lang = Texts.norm(shop.getLanguage());
        String ueberschrift = Texts.t(lang, "mail.nz_title");
        String text = Texts.t(lang, "mail.nz_body", esc(LadenNameMail.fuer(shop)), esc(gesperrtSeit), esc(loeschDatum))
                + "<br><br>" + Texts.t(lang, "mail.nz_pay")
                + "<br><br>" + Texts.t(lang, exportInApp ? "mail.nz_export_app" : "mail.nz_export_melden");
        String html = seite(lang, null, ueberschrift,
                textBlock(ueberschrift, text) + knopfBlock(Texts.t(lang, "mail.nz_button"), preisUrl, STAMPIT_FARBE)
                        + textBlock(null, Texts.t(lang, "mail.nz_login")),
                null);
        return send(shop.getEmail(), Texts.t(lang, "mail.nz_subject", loeschDatum), html);
    }

    /**
     * Kurzer Hinweis an den Betreiber (fehlgeschlagene Abbuchung, beendetes
     * Abo). Nur ueber BetreiberHinweisService, der ihn auch speichert.
     * an leer = keine Mail (kein Rueckfall auf MAIL_FROM, die liest keiner).
     */
    public boolean sendBetreiberHinweis(String an, String betreff, String text) {
        if (an == null || an.isBlank()) {
            log.info("Betreiber-Hinweis ohne Empfänger, nur im Admin-Panel: '{}'", betreff);
            return false;
        }
        String html = seite(Texts.STANDARD, null, betreff, textBlock(betreff, esc(text)), null);
        return send(an.strip(), betreff, html);
    }

    // ── 7. Selbst-Anmeldung (SelbstAnmeldungService) ──────────────────────

    /** BESTAETIGEN: Link zum Bestaetigen. SCHON_KONTO: E-Mail hat schon einen Laden, Link zum Login. */
    public enum AnmeldeMail { BESTAETIGEN, SCHON_KONTO }

    /**
     * Mail an jemanden, der sich auf der Website anmelden will. In der
     * Sprache der Website (de, en, ar, tr), Stampit-Farben, weil es den
     * Laden noch nicht gibt. Nicht @Async: SelbstAnmeldungService ruft sie
     * schon nach dem Commit auf dem Task-Pool auf und loggt, wenn sie nicht
     * rausging (Tageslimit, Mail aus).
     */
    public boolean sendAnmeldeMail(String an, String lang, AnmeldeMail art, String link, int stundenGueltig) {
        if (an == null || an.isBlank()) return false;
        String l = Texts.norm(lang);
        AnmeldeMailTexte.Text t = art == AnmeldeMail.BESTAETIGEN
                ? AnmeldeMailTexte.bestaetigen(l) : AnmeldeMailTexte.schonKonto(l);
        // Kein Ladenname: der kaeme ungeprueft aus dem Formular (AnmeldeMailTexte).
        String text = t.text().replace("{1}", String.valueOf(stundenGueltig));
        String html = seite(l, null, t.ueberschrift(),
                textBlock(t.ueberschrift(), text) + knopfBlock(t.knopf(), link, STAMPIT_FARBE), null);
        return send(an, t.betreff(), html);
    }

    /** Was beim Antrag "Konto loeschen" mit dem Stripe-Abo geschah. */
    public enum AboBeiLoeschung {
        /** Kein laufendes Abo (Ueberweisung, Testphase, laengst beendet). */
        KEINS,
        /** Bei Stripe sofort beendet. */
        GEKUENDIGT,
        /** Stripe hat abgelehnt oder war nicht erreichbar: Betreiber kuendigt von Hand. */
        FEHLGESCHLAGEN
    }

    /**
     * Bestaetigung an den Laden nach "Konto loeschen". datum = Tag der
     * endgueltigen Loeschung (TT.MM.JJJJ). Bis dahin nimmt der Betreiber
     * sie auf Zuruf im Admin-Panel zurueck.
     *
     * abo: frueher stand hier immer "Dein Abo ist gekündigt" - auch wenn
     * Stripe die Kuendigung abgelehnt hatte und weiter abbuchte. Der Satz
     * steht deshalb nur noch, wenn er stimmt.
     */
    public boolean sendLoeschungMail(String an, String ladenName, String datum, AboBeiLoeschung abo) {
        return sendLoeschungMail(an, ladenName, datum, abo, 0);
    }

    /**
     * offenCents: Guthaben, das Kunden bei dem Laden noch haben. Ist es nicht
     * 0, gibt es kein festes Datum: der Laden wird erst geloescht, wenn nichts
     * mehr offen ist, und abbuchen geht bis dahin weiter.
     */
    public boolean sendLoeschungMail(String an, String ladenName, String datum, AboBeiLoeschung abo, long offenCents) {
        if (an == null || an.isBlank()) return false;
        String ueberschrift = "Dein Konto wird gelöscht";
        String aboSatz = switch (abo == null ? AboBeiLoeschung.KEINS : abo) {
            case GEKUENDIGT -> "Dein Abo ist gekündigt, es wird nichts mehr abgebucht.";
            case FEHLGESCHLAGEN -> "Dein Abo konnten wir nicht automatisch kündigen. "
                    + "Wir kümmern uns von Hand um die Kündigung.";
            case KEINS -> "";
        };
        boolean offen = offenCents > 0;
        String text = "Hallo " + esc(ladenName) + ",<br><br>"
                + "wir haben deinen Wunsch erhalten, dein Stampit-Konto zu löschen. "
                + (offen ? "Stempeln, Aufladen und Nachrichten sind" : "Scanner und Nachrichten sind")
                + " ab sofort gesperrt, deine Kunden können keine Stempel mehr sammeln."
                + (aboSatz.isEmpty() ? "" : " " + aboSatz) + "<br><br>"
                + (offen
                ? "Deine Kunden haben bei dir noch <b>" + Geld.text(offenCents) + "</b> Guthaben, nicht abgeholte "
                        + "Gutscheine mitgezählt. Abbuchen am Scanner geht deshalb weiter.<br><br>"
                        + "Wir löschen deinen Laden mit allen Karten, Kunden und Stempeln frühestens am <b>" + esc(datum)
                        + "</b> und erst, wenn kein Guthaben mehr offen ist.<br><br>"
                : "Am <b>" + esc(datum) + "</b> löschen wir deinen Laden mit allen Karten, Kunden und Stempeln endgültig.<br><br>")
                + "War das ein Versehen? Bis dahin können wir die Löschung rückgängig machen. "
                + "Antworte einfach auf diese Mail oder schreib an info@stampit-app.de.";
        String html = seite(Texts.STANDARD, null, ueberschrift, textBlock(ueberschrift, text), null);
        return send(an, "Dein Stampit-Konto wird gelöscht", html);
    }

    /**
     * Ein Geraet hat die Tagesgrenze fuer Guthaben erreicht, oder ein Verkauf
     * wurde deswegen abgelehnt (GuthabenTagesgrenze, hoechstens eine Mail je
     * Geraet und Tag). Warnt den Inhaber, falls jemand ohne Bezahlung auflaedt.
     */
    @Async
    public void sendTagesgrenzeMail(String an, String ladenName, String geraet, long verkauftCents, long grenzeCents) {
        if (an == null || an.isBlank()) return;
        String ueberschrift = "Tagesgrenze für Guthaben erreicht";
        String text = "Hallo " + esc(ladenName) + ",<br><br>"
                + "am Gerät „" + esc(geraet) + "“ wurde heute Guthaben für <b>" + Geld.text(verkauftCents)
                + "</b> aufgeladen oder als Gutschein verkauft. Erlaubt sind <b>" + Geld.text(grenzeCents)
                + "</b> je Gerät und Tag. Was darüber geht, lehnt Stampit bis morgen ab. Abbuchen geht weiter.<br><br>"
                + "Stimmt der Betrag mit deiner Kasse überein? Dann ist alles in Ordnung, und du kannst die Grenze im "
                + "Dashboard unter „Guthaben“ ändern.<br><br>"
                + "Stimmt er nicht, lösche das Gerät im Dashboard unter „Team“ und sieh dir die Buchungen an.";
        String html = seite(Texts.STANDARD, null, ueberschrift, textBlock(ueberschrift, text), null);
        send(an, ueberschrift, html);
    }

    /** Dasselbe fuer die Grenze des ganzen Ladens, hoechstens eine Mail am Tag. */
    @Async
    public void sendLadengrenzeMail(String an, String ladenName, long verkauftCents, long grenzeCents) {
        if (an == null || an.isBlank()) return;
        String ueberschrift = "Tagesgrenze deines Ladens für Guthaben erreicht";
        String text = "Hallo " + esc(ladenName) + ",<br><br>"
                + "an allen Geräten zusammen wurde heute Guthaben für <b>" + Geld.text(verkauftCents)
                + "</b> aufgeladen oder als Gutschein verkauft. Erlaubt sind <b>" + Geld.text(grenzeCents)
                + "</b> am Tag. Was darüber geht, lehnt Stampit bis morgen ab. Abbuchen geht weiter.<br><br>"
                + "Stimmt der Betrag mit deiner Kasse überein? Dann ist alles in Ordnung, und du kannst die Grenze im "
                + "Dashboard unter „Guthaben“ ändern.<br><br>"
                + "Stimmt er nicht, sieh dir dort die Buchungen und Geräte an.";
        send(an, ueberschrift, seite(Texts.STANDARD, null, ueberschrift, textBlock(ueberschrift, text), null));
    }

    /** Mehr Geraete nennt die Mail nicht einzeln. */
    private static final int MAX_GERAETE = 20;

    /**
     * Ruecknahmen, neue Codes, Kartenlinks, ersetzte Karten und Abmeldungen von gestern je Geraet
     * (GuthabenAuffaellig). Ohne Kundendaten. Nicht @Async: der Aufrufer muss
     * wissen, ob die Mail raus ist.
     */
    public boolean sendGuthabenAuffaelligMail(String an, String ladenName, LocalDate von, LocalDate bis,
                                              java.util.List<GuthabenAuffaellig.Geraet> geraete) {
        if (an == null || an.isBlank()) return false;
        String ueberschrift = "Guthaben: bitte kurz prüfen";
        StringBuilder liste = new StringBuilder();
        for (GuthabenAuffaellig.Geraet g : geraete.subList(0, Math.min(MAX_GERAETE, geraete.size()))) {
            java.util.List<String> teile = new java.util.ArrayList<>();
            if (g.ruecknahmen() > 0) {
                teile.add((g.ruecknahmen() == 1 ? "1 Rücknahme" : g.ruecknahmen() + " Rücknahmen") + " ("
                        + Geld.text(g.ruecknahmenCents()) + ")");
            }
            if (g.neueCodes() > 0) {
                teile.add((g.neueCodes() == 1 ? "1 neuer Gutschein-Code" : g.neueCodes() + " neue Gutschein-Codes") + " ("
                        + Geld.text(g.neueCodesCents()) + ")");
            }
            if (g.kartenlinks() > 0) {
                teile.add(g.kartenlinks() == 1 ? "1 Kartenlink gezeigt" : g.kartenlinks() + " Kartenlinks gezeigt");
            }
            if (g.ersetzteKarten() > 0) {
                teile.add((g.ersetzteKarten() == 1 ? "1 Karte ersetzt" : g.ersetzteKarten() + " Karten ersetzt") + " ("
                        + Geld.text(g.ersetzteKartenCents()) + ")");
            }
            if (g.abmeldungen() > 0) {
                teile.add(g.abmeldungen() == 1 ? "alle Geräte abgemeldet" : g.abmeldungen() + "-mal alle Geräte abgemeldet");
            }
            liste.append("<b>").append(esc(g.geraet())).append("</b>: ").append(String.join(", ", teile)).append("<br>");
        }
        if (geraete.size() > MAX_GERAETE) liste.append("und ").append(geraete.size() - MAX_GERAETE).append(" weitere<br>");
        String wann = von.equals(bis) ? "am " + GuthabenRegeln.DATUM.format(bis)
                : "vom " + GuthabenRegeln.DATUM.format(von) + " bis " + GuthabenRegeln.DATUM.format(bis);
        String text = "Hallo " + esc(ladenName) + ",<br><br>"
                + wann + " gab es beim Guthaben diese Vorgänge:<br><br>" + liste + "<br>"
                + "Meist ist das in Ordnung, zum Beispiel nach einem Tippfehler. Kommt dir etwas komisch vor, sieh dir im "
                + "Dashboard unter „Guthaben“ die Buchungen und den Verlauf an.";
        return send(an, ueberschrift, seite(Texts.STANDARD, null, ueberschrift, textBlock(ueberschrift, text), null));
    }

    /** Sicherheitshinweis: jemand mit dem Login des Inhabers hat eine Tagesgrenze erhoeht (GuthabenTagesgrenze). */
    @Async
    public void sendGrenzeErhoehtMail(String an, String ladenName, boolean laden, long vorherCents, long nachherCents) {
        if (an == null || an.isBlank()) return;
        String ueberschrift = "Tagesgrenze für Guthaben erhöht";
        String text = "Hallo " + esc(ladenName) + ",<br><br>"
                + "im Dashboard wurde die Tagesgrenze für Guthaben " + (laden ? "des ganzen Ladens" : "je Gerät")
                + " von <b>" + Geld.text(vorherCents) + "</b> auf <b>" + Geld.text(nachherCents) + "</b> erhöht.<br><br>"
                + "Warst du das? Dann musst du nichts tun.<br><br>"
                + "Warst du es nicht, hat jemand Zugang zu deinem Dashboard. Antworte dann bitte sofort auf diese Mail.";
        send(an, ueberschrift, seite(Texts.STANDARD, null, ueberschrift, textBlock(ueberschrift, text), null));
    }

    // ── intern ────────────────────────────────────────────────────────────

    /** Systemmail ohne Laden: Absender "Stampit", Antworten an info@. */
    private boolean send(String to, String subject, String html) {
        return send(to, null, null, null, subject, html);
    }

    /**
     * Zentraler Versand, fuer jede Mail gleich (gegen den Junk-Ordner von
     * Outlook, Dezember 2026):
     * <ul>
     *   <li>Neben dem HTML immer ein Klartext-Teil aus demselben Inhalt
     *       (multipart/alternative, MailText). Reine HTML-Mails werten
     *       Spamfilter ab.</li>
     *   <li>Absender-Name "Laden über Stampit" in der Sprache der Mail
     *       (absenderName). Nur der Laden-Name sah fuer Outlook aus wie
     *       ein fremder Absender auf unserer Adresse.</li>
     *   <li>Reply-To info@stampit-app.de (stempelkarte.mail.reply-to), ausser
     *       die Mail setzt bewusst ein eigenes (Newsletter: der Laden).</li>
     * </ul>
     *
     * @param lang      Sprache der Mail, nur fuer den Absender-Namen
     * @param ladenName Mail im Namen eines Ladens, null = Systemmail
     * @param replyTo   null = Standard (info@)
     * @return true, wenn der Mailserver die Mail angenommen hat. false heisst:
     *         nicht rausgegangen (deaktiviert, Limit, Fehler) - der Aufrufer
     *         kann das dem Laden ehrlich anzeigen statt stillschweigend
     *         "versendet" zu melden.
     */
    private boolean send(String to, String lang, String ladenName, String replyTo, String subject, String html) {
        return send(to, lang, ladenName, replyTo, subject, html, null);
    }

    /**
     * abmeldeUrl: nur Newsletter. Dann List-Unsubscribe (RFC 2369) und, bei
     * https, List-Unsubscribe-Post (RFC 8058, Ein-Klick): Gmail und Yahoo
     * verlangen das fuer Werbemails und zeigen dann "Abmelden" oben in der
     * Mail. Der Mailanbieter schickt ein POST an dieselbe Adresse
     * (PublicEmailController#unsubscribe), das ohne Rueckfrage abmeldet.
     */
    private boolean send(String to, String lang, String ladenName, String replyTo, String subject, String html,
                         String abmeldeUrl) {
        String an = LogMaske.mail(to);
        if (!enabled) {
            log.info("MAIL deaktiviert (MAIL_ENABLED=false) — würde senden an {}: '{}'", an, subject);
            return false;
        }
        if (from == null || from.isBlank()) {
            log.warn("MAIL_FROM fehlt — Mail an {} nicht gesendet", an);
            return false;
        }
        // Globales Tages-Limit prüfen (Schutz fürs Mail-Kontingent).
        if (!reserveDailySlot()) {
            log.error("TAGES-MAILLIMIT erreicht ({}/{}) — Mail an {} NICHT gesendet: '{}'",
                    dailyLimit, dailyLimit, an, subject);
            return false;
        }
        try {
            MimeMessage msg = mailSender.createMimeMessage();
            MimeMessageHelper h = new MimeMessageHelper(msg, "UTF-8");
            h.setFrom(new InternetAddress(from, absenderName(lang, ladenName), "UTF-8"));
            h.setTo(to);
            // MAIL_REPLY_TO leer gesetzt (statt weggelassen) ergibt "": dann info@, nicht gar keins.
            String standard = (antwortAn != null && !antwortAn.isBlank()) ? antwortAn : STANDARD_ANTWORT_AN;
            String antwort = (replyTo != null && !replyTo.isBlank()) ? replyTo : standard;
            if (antwort != null && !antwort.isBlank()) h.setReplyTo(antwort.strip());
            h.setSubject(subject);
            msg.setContent(textUndHtml(html));
            abmeldeKoepfe(msg, abmeldeUrl);
            mailSender.send(msg);
            log.info("Mail gesendet an {}: '{}'", an, subject);
            return true;
        } catch (MessagingException | UnsupportedEncodingException | MailException e) {
            // Die Meldung des Mailservers nennt die Adresse oft selbst: auch sie gekuerzt.
            log.error("Mail-Versand an {} fehlgeschlagen: {} {}", an, e.getClass().getSimpleName(),
                    LogMaske.text(e.getMessage()));
            return false;
        }
    }

    /** List-Unsubscribe-Koepfe, siehe send. Ohne Adresse: nichts. */
    static void abmeldeKoepfe(MimeMessage msg, String abmeldeUrl) throws MessagingException {
        if (abmeldeUrl == null || abmeldeUrl.isBlank()) return;
        String url = abmeldeUrl.strip();
        msg.setHeader("List-Unsubscribe", "<" + url + ">");
        // Ein-Klick nur ueber https (RFC 8058).
        if (url.startsWith("https://")) {
            msg.setHeader("List-Unsubscribe-Post", "List-Unsubscribe=One-Click");
        }
    }

    /**
     * multipart/alternative: erst Klartext, dann HTML. Der letzte Teil ist
     * der bevorzugte, Mail-Programme zeigen also das HTML.
     */
    static MimeMultipart textUndHtml(String html) throws MessagingException {
        MimeMultipart teile = new MimeMultipart("alternative");
        MimeBodyPart text = new MimeBodyPart();
        text.setText(MailText.ausHtml(html), "UTF-8");
        MimeBodyPart htmlTeil = new MimeBodyPart();
        htmlTeil.setContent(html, "text/html; charset=UTF-8");
        teile.addBodyPart(text);
        teile.addBodyPart(htmlTeil);
        return teile;
    }

    /**
     * Absender-Name: "Café Mocca über Stampit" (Sprache der Mail), ohne Laden
     * nur "Stampit". Der Name kommt schon entschaerft (LadenNameMail).
     */
    static String absenderName(String lang, String ladenName) {
        if (ladenName == null || ladenName.isBlank() || STAMPIT.equals(ladenName.strip())) return STAMPIT;
        return Texts.t(lang, "mail.sender_via", ladenName.strip());
    }

    /**
     * Reserviert einen Platz im heutigen Mail-Kontingent. Gibt true zurück,
     * wenn noch Platz ist (Mail darf raus), sonst false (Limit erreicht).
     *
     * - Setzt den Zähler automatisch zurück, wenn ein neuer Tag begonnen hat.
     * - Loggt eine Warnung, sobald 80% des Limits erreicht sind (einmal/Tag),
     *   damit du rechtzeitig den Brevo-Plan upgraden kannst.
     * synchronized, damit Tageswechsel + Zählung threadsicher sind.
     */
    private synchronized boolean reserveDailySlot() {
        LocalDate today = LocalDate.now();
        if (!today.equals(counterDate)) {
            // Neuer Tag → Zähler zurücksetzen
            counterDate = today;
            sentToday.set(0);
            warned = false;
        }

        int current = sentToday.get();
        if (current >= dailyLimit) {
            return false; // Limit erreicht
        }

        int afterThis = sentToday.incrementAndGet();

        // Warnung bei 80% (nur einmal pro Tag)
        if (!warned && afterThis >= (int) (dailyLimit * 0.8)) {
            warned = true;
            log.warn("⚠️ MAIL-KONTINGENT zu 80% ausgeschöpft ({}/{}). "
                    + "Bei weiterem Wachstum Brevo-Plan upgraden und "
                    + "stempelkarte.mail.daily-limit erhöhen.", afterThis, dailyLimit);
        }
        return true;
    }

    // ── Mail-Layout ───────────────────────────────────────────────────────
    //
    // Mail-Clients sind kein Browser. Gmail und Outlook werfen display:flex,
    // gap und die meisten modernen Eigenschaften weg - deshalb liegt das
    // Layout auf verschachtelten Tabellen mit Inline-Styles. Sieht nach 2005
    // aus, ist aber das Einzige, was ueberall gleich ankommt.

    private static final String SCHRIFT =
            "-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif";
    private static final String STAMPIT_FARBE = "#3C3489";

    /**
     * Rahmen der Mail: Grundgeruest, Markenband des Ladens, Inhalt, Fuss.
     *
     * vorschauzeile ist der Text, den die Inbox neben dem Betreff anzeigt.
     * Ohne den zeigt sie den Anfang des Fliesstextes - oft "Hallo Alex,".
     */
    private String seite(String lang, Shop shop, String vorschauzeile, String inhalt,
                         String deleteUrl, String... extraFooter) {
        StringBuilder fuss = new StringBuilder();
        fuss.append(Texts.t(lang, "mail.footer"));
        for (String zeile : extraFooter) {
            fuss.append("<br>").append(zeile);
        }
        if (deleteUrl != null) {
            fuss.append("<br><a href=\"").append(attr(deleteUrl)).append("\" style=\"color:#8a8a95\">")
                    .append(Texts.t(lang, "mail.footer_delete")).append("</a>");
        }

        // Gmail wirft das html-Element weg: die Leserichtung muss deshalb
        // auch an den Tabellen stehen.
        String dir = Texts.isRtl(lang) ? " dir=\"rtl\"" : "";
        return "<!doctype html><html" + Texts.htmlAttrs(lang) + "><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                // Haelt Gmail und Apple Mail davon ab, die Mail im Dark Mode
                // selbst umzufaerben - sonst weisse Bilder auf invertiertem Text.
                + "<meta name=\"color-scheme\" content=\"light only\">"
                + "<meta name=\"supported-color-schemes\" content=\"light only\">"
                + "</head><body style=\"margin:0;padding:0;background:#ececed;\">"
                + vorschau(vorschauzeile)
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"" + dir + " "
                + "style=\"background:#ececed;\"><tr><td align=\"center\" style=\"padding:20px 10px;\">"
                + "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"" + dir + " "
                + "style=\"width:100%;max-width:600px;background:#ffffff;border-radius:16px;"
                + "overflow:hidden;font-family:" + SCHRIFT + ";\">"
                + markenband(shop)
                + inhalt
                + "<tr><td style=\"padding:28px 22px 26px;\">"
                + "<div style=\"border-top:1px solid #ececf0;padding-top:16px;font-size:12px;"
                + "line-height:1.8;color:#8a8a95;\">" + fuss + "</div>"
                + "</td></tr>"
                + "</table></td></tr></table></body></html>";
    }

    /** Unsichtbare Vorschauzeile fuer die Inbox-Liste. */
    private String vorschau(String text) {
        if (text == null || text.isBlank()) return "";
        return "<div style=\"display:none;max-height:0;overflow:hidden;opacity:0\">"
                + esc(kuerzen(text, 120)) + "</div>";
    }

    /**
     * Farbiges Band mit Logo und Laden-Name. Die Farben kommen aus dem
     * Kartendesign des Ladens, damit Mail und Wallet-Karte zusammenpassen.
     *
     * Das Hero-Bild taucht hier bewusst NICHT auf: es ist der Apple-Wallet-
     * Streifen, hart auf 1125x369 zugeschnitten. In einer Mail waere es ein
     * angeschnittenes Logo.
     */
    private String markenband(Shop shop) {
        String hintergrund = (shop != null && shop.getColorBackground() != null)
                ? shop.getColorBackground() : STAMPIT_FARBE;
        String vordergrund = (shop != null && shop.getColorForeground() != null)
                ? shop.getColorForeground() : "#FFFFFF";
        String name = (shop != null) ? LadenNameMail.fuer(shop) : "Stampit";
        String logoUrl = (shop != null) ? shop.getLogoUrl() : null;

        StringBuilder b = new StringBuilder();
        b.append("<tr><td style=\"background:").append(attr(hintergrund)).append(";padding:16px 22px;\">")
                .append("<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>");
        if (logoUrl != null && !logoUrl.isBlank()) {
            b.append("<td width=\"46\" style=\"padding-right:12px;\">")
                    .append("<img src=\"").append(attr(logoUrl)).append("\" width=\"46\" height=\"46\" alt=\"\" ")
                    .append("style=\"display:block;width:46px;height:46px;border-radius:12px;background:#ffffff;\">")
                    .append("</td>");
        }
        b.append("<td style=\"color:").append(attr(vordergrund))
                .append(";font-size:17px;font-weight:700;letter-spacing:0.2px;\">")
                .append(esc(name)).append("</td>");
        b.append("</tr></table></td></tr>");
        return b.toString();
    }

    /** Ueberschrift (optional) und Fliesstext. */
    private String textBlock(String ueberschrift, String textHtml) {
        StringBuilder b = new StringBuilder("<tr><td style=\"padding:28px 22px 0;\">");
        if (ueberschrift != null && !ueberschrift.isBlank()) {
            b.append("<h1 style=\"margin:0 0 10px;font-size:22px;line-height:1.3;")
                    .append("color:#15151a;font-weight:700;\">").append(esc(ueberschrift)).append("</h1>");
        }
        b.append("<p style=\"margin:0;font-size:16px;line-height:1.65;color:#3b3b44;\">")
                .append(textHtml).append("</p></td></tr>");
        return b.toString();
    }

    /**
     * Bild in voller Breite. Der duenne Rahmen ist kein Zierrat: Produktfotos
     * sind meist freigestellt auf Weiss und wuerden sonst randlos in die
     * weisse Karte auslaufen.
     */
    private String bildBlock(String url) {
        return "<tr><td style=\"padding:22px 22px 0;\">"
                + "<img src=\"" + attr(url) + "\" alt=\"\" width=\"556\" "
                + "style=\"display:block;width:100%;height:auto;border-radius:12px;"
                + "border:1px solid #e6e6ea;\"></td></tr>";
    }

    /** Grauer Kasten, z.B. fuer den Stempelstand. */
    private String infoBlock(String innenHtml) {
        return "<tr><td style=\"padding:24px 22px 0;\">"
                + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" "
                + "style=\"background:#f5f5f8;border-radius:12px;\"><tr>"
                + "<td style=\"padding:15px 18px;font-size:15px;line-height:1.5;color:#3b3b44;\">"
                + innenHtml + "</td></tr></table></td></tr>";
    }

    /** Knopf. Tabelle statt Link mit Padding, sonst bleibt Outlook die Flaeche schuldig. */
    private String knopfBlock(String text, String url, String farbe) {
        return "<tr><td style=\"padding:22px 22px 0;\">"
                + "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\"><tr>"
                + "<td style=\"background:" + attr(farbe) + ";border-radius:10px;\">"
                + "<a href=\"" + attr(url) + "\" style=\"display:inline-block;padding:14px 26px;"
                + "color:#ffffff;text-decoration:none;font-weight:600;font-size:15px;\">"
                + esc(text) + "</a></td></tr></table></td></tr>";
    }

    /**
     * Wer im Browser nicht angemeldet ist (Laden-App auf dem Handy), sieht unter
     * dem Link zuerst die Startseite; nach dem Login geht es aufs Dashboard.
     */
    private static final String ANMELDE_HINWEIS = "Die Seite öffnet sich im Browser. Bist du dort nicht angemeldet, "
            + "tippe auf „Anmelden“ und öffne danach „Profil“ (am Handy unter „Mehr“).";

    /** Link im Satz: auf der Website unter „Dein Preis“. */
    private String aufDerWebsite(String preisUrl) {
        return "auf unserer Website unter <a href=\"" + attr(preisUrl) + "\" style=\"color:" + attr(STAMPIT_FARBE)
                + ";font-weight:600;\">„Dein Preis“</a>";
    }

    private String kuerzen(String s, int max) {
        String t = s.replace("\n", " ").trim();
        return (t.length() <= max) ? t : t.substring(0, max - 1) + "…";
    }

    /** Wert fuer ein HTML-Attribut entschaerfen (URLs, Farben aus Nutzereingaben). */
    private String attr(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("\"", "&quot;")
                .replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Platzhalter fuer den Namen in der Anrede, ersetzt von {@link #anrede}. */
    static final String ANREDE = "{{ANREDE}}";

    /**
     * Name des Kunden in die Anrede ("Hallo Max,") - aber nur, wenn er nach
     * einem Namen aussieht. Der Name kommt aus einem offenen Formular (Anmeldung
     * am Laden), die Mail geht an eine Adresse, die jeder eintippen kann. Mit
     * "Hallo Konto gesperrt: evil.example," liesse sich unsere Absenderadresse
     * fuer Phishing-Text an Fremde nutzen (Review 07.12.). Ohne Doppelpunkt,
     * Schraegstrich und Punkt mitten im Wort passt keine Adresse und kein Link
     * hinein; sonst einfach "Hallo," - in allen vier Sprachen steht der Name
     * hinter einem Leerzeichen direkt vor dem Komma.
     *
     * Erlaubt sind ein Punkt vor Leerzeichen oder am Ende ("Max M.", wie in
     * LadenNameMail) und Ziffern ("Anna2") - beides fiel anfangs weg, und
     * echte Kunden bekamen kein "Hallo Max" mehr. Ziffern aber hoechstens 4:
     * eine Telefonnummer ("Max 0800 123") bleibt draussen.
     */
    static String anrede(String text, String name) {
        String n = name == null ? "" : name.strip();
        boolean sicher = !n.isEmpty() && n.length() <= 30
                && n.matches("[\\p{L}\\p{M}](?:[\\p{L}\\p{M}\\p{N} '\u2019-]|\\.(?=\\s|$))*")
                && n.codePoints().filter(Character::isDigit).count() <= 4;
        return sicher ? text.replace(ANREDE, n) : text.replace(" " + ANREDE, "").replace(ANREDE, "");
    }

    /** HTML-Sonderzeichen entschärfen (Nutzereingaben in Mails). */
    private String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}