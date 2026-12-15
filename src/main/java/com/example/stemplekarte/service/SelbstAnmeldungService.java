package com.example.stemplekarte.service;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.SelbstAnmeldung;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.SelbstAnmeldungRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.Executor;

/**
 * Selbst-Anmeldung eines Ladens auf der Website (Baustein 2, Spec
 * docs/specs/2026-12-07-selbst-anmeldung-design.md).
 *
 * <p>Ablauf: Formular (Name, E-Mail) -> offene Anmeldung (SelbstAnmeldung)
 * + Mail mit Link -> Klick -> Passwort festlegen -> Laden wird ueber
 * ShopService.anlegen angelegt, genau wie beim Admin (Gratis-Monat nur
 * einmal je E-Mail), und ist sofort angemeldet.
 *
 * <p>Das Passwort kommt erst mit dem Klick, nicht schon im Formular. Mit
 * Passwort im Formular ging folgender Angriff: der echte Inhaber meldet sich
 * an, ein Fremder schickt dieselbe E-Mail mit eigenem Passwort hinterher,
 * der Inhaber klickt den neuesten Link in seinem Postfach - und das Konto
 * laeuft mit dem Passwort des Fremden. So legt das Passwort fest, wer das
 * Postfach hat, sonst niemand.
 *
 * <p>Schutz gegen Fake-Anmeldungen ist allein die Bestaetigungs-Mail
 * (Inhaber-Entscheidung): ohne Klick kein Laden. Dazu Drosseln je IP und je
 * E-Mail, ein Tagesdeckel je IP und ein eigenes Tageskontingent fuer diese
 * Mails - sonst koennte ein Bot mit erfundenen Adressen das Brevo-Kontingent
 * leeren, und die Bestaetigungs-Mails echter Kunden der Laeden blieben liegen.
 *
 * <p>Das Formular antwortet immer gleich, ob die E-Mail schon einen Laden
 * hat oder nicht. Der Inhaber eines bestehenden Ladens bekommt stattdessen
 * eine Mail "Du hast schon ein Konto" (hoechstens eine am Tag) - so verraet
 * die Website niemandem, wer Kunde ist. Damit auch die Antwortzeit nichts
 * verraet, gehen alle Mails erst nach dem Commit auf einem anderen Thread
 * raus: kein Weg wartet auf den Mailserver.
 *
 * <p>Alles hinter SELBST_ANMELDUNG_AKTIV (Standard aus): dann antworten die
 * Endpunkte 404, auch der Link aus einer alten Mail. Ebenso, solange
 * AGB_VERSION oder AVV_VERSION fehlt: ohne gueltige Fassung wuerde ein neuer
 * Laden einem Entwurf zustimmen (oder gar nichts), und das darf nie als
 * Vertrag gelten (Rechtspruefung Frage 3, AgbService).
 */
@Service
public class SelbstAnmeldungService {

    private static final Logger log = LoggerFactory.getLogger(SelbstAnmeldungService.class);

    public static final int NAME_MIN = 2;
    public static final int NAME_MAX = 60;
    // Wie AuthController.RegisterRequest. 72 Bytes ist die Grenze von BCrypt:
    // alles dahinter wuerde still abgeschnitten.
    public static final int PASSWORT_MIN = 8;
    public static final int PASSWORT_MAX_BYTES = 72;
    public static final int EMAIL_MAX = 254;
    /** Hoechstens so viele Bestaetigungs-Mails je offener Anmeldung (je Link-Frist). */
    public static final int MAX_MAILS = 5;
    /** Hinweis-Mail "Du hast schon ein Konto" hoechstens einmal in diesem Abstand. */
    public static final Duration HINWEIS_ABSTAND = Duration.ofHours(24);
    /**
     * Anfragen (Anmelden + erneut) je IP und Tag, Standard. Erst 10 - zu knapp,
     * wenn mehrere Laeden hinter einem Netz sitzen (Mobilfunk-NAT, Messe-WLAN).
     * Einstellbar ueber SELBST_ANMELDUNG_PRO_IP_TAG.
     */
    public static final int JE_IP_UND_TAG = 25;
    /** Text zu IP_TAG: ehrlich, dass es erst morgen wieder geht. */
    static final String IP_TAG_TEXT = "Heute sind von diesem Netz zu viele Anmeldungen gekommen. "
            + "Morgen wieder, oder schreib an info@stampit-app.de.";
    /** So lange nach Ablauf des Links bleibt die Zeile, dann loescht aufraeumen() sie. */
    public static final Duration AUFBEWAHRUNG = Duration.ofDays(5);
    /** Neue Laeden starten mit so vielen Scanner-Zugaengen, wie beim Admin ueblich. */
    static final int MAX_TOKENS = 3;

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final DateTimeFormatter UHRZEIT = DateTimeFormatter.ofPattern("dd.MM. 'um' HH:mm 'Uhr'");
    private static final SecureRandom ZUFALL = new SecureRandom();

    /** Fehler mit HTTP-Status und Kennung fuer das Frontend (fehler). */
    public static class AnmeldeFehler extends RuntimeException {
        private final int status;
        private final String code;

        public AnmeldeFehler(int status, String code, String text) {
            super(text);
            this.status = status;
            this.code = code;
        }

        public int status() { return status; }
        public String code() { return code; }
    }

    /** Ergebnis der Bestaetigung: wie ein Login. */
    public record Bestaetigt(String token, String shopId, String name, boolean gratisMonat) {}

    private final SelbstAnmeldungRepository anmeldungen;
    private final ShopRepository shops;
    private final ShopService shopService;
    private final JwtService jwtService;
    private final EmailService mail;
    private final AgbService agb;
    private final Executor versand;
    private final boolean aktiv;
    private final String frontendUrl;
    private final int mailsProTag;

    // Optional: Tests bauen den Dienst ohne.
    @Autowired(required = false)
    private BetreiberHinweisService betreiber;

    private final Drossel anmeldenJeIp = new Drossel(5, Duration.ofHours(1));
    private final Drossel anmeldenJeMail = new Drossel(3, Duration.ofHours(1));
    private final Drossel erneutJeIp = new Drossel(10, Duration.ofHours(1));
    private final Drossel erneutJeMail = new Drossel(3, Duration.ofHours(1));
    // Ueber den Tag, Anmelden und erneut zusammen: mit den Stunden-Drosseln
    // allein kam eine IP auf 15 Mails je Stunde und haette das Tageskontingent
    // (50) in wenigen Stunden allein verbraucht.
    private final Drossel jeIpUndTag;
    // Den Link errat niemand (256 Bit). Die Drossel haelt nur Dauerfeuer ab.
    private final Drossel bestaetigenJeIp = new Drossel(30, Duration.ofMinutes(10));

    private LocalDate kontingentTag;
    private int kontingentVerbraucht;
    private boolean kontingentGemeldet;

    public SelbstAnmeldungService(SelbstAnmeldungRepository anmeldungen, ShopRepository shops,
                                  ShopService shopService, JwtService jwtService, EmailService mail,
                                  AgbService agb,
                                  @Qualifier("applicationTaskExecutor") Executor versand,
                                  @Value("${stempelkarte.selbst-anmeldung.aktiv:false}") boolean aktiv,
                                  @Value("${FRONTEND_URL:https://stempelkarte-frontend.vercel.app}") String frontendUrl,
                                  @Value("${stempelkarte.selbst-anmeldung.mails-pro-tag:50}") int mailsProTag,
                                  @Value("${stempelkarte.selbst-anmeldung.pro-ip-tag:" + JE_IP_UND_TAG + "}") int proIpTag) {
        this.anmeldungen = anmeldungen;
        this.shops = shops;
        this.shopService = shopService;
        this.jwtService = jwtService;
        this.mail = mail;
        this.agb = agb;
        this.versand = versand;
        this.aktiv = aktiv;
        String erste = frontendUrl.split(",")[0].trim();
        this.frontendUrl = erste.endsWith("/") ? erste.substring(0, erste.length() - 1) : erste;
        this.mailsProTag = Math.max(0, mailsProTag);
        this.jeIpUndTag = new Drossel(Math.max(1, proIpTag), Duration.ofDays(1));
        if (aktiv && !agb.fassungenGesetzt()) {
            log.error("SELBST_ANMELDUNG_AKTIV ist an, aber AGB_VERSION oder AVV_VERSION fehlt - "
                    + "die Selbst-Anmeldung bleibt aus, bis beide Fassungen gesetzt sind.");
        }
    }

    public String agbVersion() { return agb.version(); }
    public String avvVersion() { return agb.avvVersion(); }

    /** Schalter an UND gueltige Fassungen von AGB und AVV. */
    public boolean istAktiv() { return aktiv && agb.fassungenGesetzt(); }

    // ── Anmelden ────────────────────────────────────────────────────────

    /**
     * Formular abgeschickt. Wirft AnmeldeFehler (404 aus, 400 Eingabe oder
     * ohne Zustimmung, 429 zu oft, 503 Tageskontingent leer). Kein Fehler =
     * die Mail ist nach dem Commit unterwegs.
     *
     * @param zustimmung Haken im Formular: AGB und AVV zugestimmt. Pflicht,
     *                   gespeichert wird er aber nicht: die E-Mail ist hier
     *                   noch nicht bestaetigt, jeder kann eine fremde Adresse
     *                   eintippen. Es zaehlt der Haken beim Bestaetigen.
     */
    @Transactional
    public void anmelden(String name, String email, String lang, boolean zustimmung, String ip, Instant jetzt) {
        pruefeAktiv();
        String n = name(name);
        String e = email(email);
        if (!zustimmung) throw ohneZustimmung();
        String sprache = Texts.norm(lang);
        drossel(anmeldenJeIp, ip, jetzt);
        ipTag(ip, jetzt);
        drossel(anmeldenJeMail, ShopService.normierteEmail(e), jetzt);
        // Vor dem Nachschauen: ein leeres Kontingent sieht fuer jede E-Mail gleich aus.
        kontingentFrei();

        if (shops.existsByEmail(e)) {
            // Kein neuer Laden, nichts geaendert. Nur ein Hinweis an den Inhaber,
            // und den hoechstens einmal am Tag - der Zaehler steht am Laden.
            if (shops.anmeldeHinweisVermerken(e, jetzt, jetzt.minus(HINWEIS_ABSTAND)) > 0) {
                kontingent();
                nachCommit(e, sprache, EmailService.AnmeldeMail.SCHON_KONTO, frontendUrl + "/login");
                log.info("[ANMELDUNG] E-Mail hat schon einen Laden, Hinweis-Mail vorgemerkt");
            } else {
                log.info("[ANMELDUNG] E-Mail hat schon einen Laden, Hinweis-Mail ging heute schon raus");
            }
            return;
        }

        SelbstAnmeldung a = anmeldungen.findByEmail(e).orElse(null);
        if (a != null && a.istBestaetigt()) {
            // Der Laden von damals ist inzwischen geloescht: neu anfangen.
            anmeldungen.delete(a);
            anmeldungen.flush();
            a = null;
        }
        if (a != null && a.getMails() >= MAX_MAILS) {
            if (!a.istAbgelaufen(jetzt)) throw mailDeckel(a);
            // Letzter Link abgelaufen: neue Runde. Sonst sperrte ein Fremder die
            // Adresse mit fuenf Anmeldungen fuer Tage.
            a.mailsZuruecksetzen();
        }
        kontingent();
        String token = neuerToken();
        if (a == null) {
            a = SelbstAnmeldung.neu(e, n, sprache, tokenHash(token), jetzt);
        } else {
            a.daten(n, sprache);
            a.neuerLink(tokenHash(token), jetzt);
        }
        a.mailGesendet(jetzt);
        anmeldungen.save(a);
        nachCommit(e, sprache, EmailService.AnmeldeMail.BESTAETIGEN, bestaetigenLink(token, sprache));
        log.info("[ANMELDUNG] Offene Anmeldung {} (Mail {})", a.getId(), a.getMails());
    }

    /**
     * Link nochmal schicken. Antwortet immer gleich, ob es eine offene
     * Anmeldung gibt oder nicht. Der alte Link gilt danach nicht mehr.
     */
    @Transactional
    public void erneut(String email, String ip, Instant jetzt) {
        pruefeAktiv();
        String e = email(email);
        drossel(erneutJeIp, ip, jetzt);
        ipTag(ip, jetzt);
        drossel(erneutJeMail, ShopService.normierteEmail(e), jetzt);
        // Vor dem Nachschauen: ein leeres Kontingent sieht fuer jede E-Mail gleich aus.
        kontingentFrei();
        SelbstAnmeldung a = anmeldungen.findByEmail(e).orElse(null);
        if (a == null || a.istBestaetigt() || shops.existsByEmail(e)) {
            return;
        }
        if (a.getMails() >= MAX_MAILS) {
            if (!a.istAbgelaufen(jetzt)) return;
            a.mailsZuruecksetzen();
        }
        kontingent();
        String token = neuerToken();
        a.neuerLink(tokenHash(token), jetzt);
        a.mailGesendet(jetzt);
        anmeldungen.save(a);
        nachCommit(e, a.getLanguage(), EmailService.AnmeldeMail.BESTAETIGEN, bestaetigenLink(token, a.getLanguage()));
        log.info("[ANMELDUNG] Link erneut verschickt {} (Mail {})", a.getId(), a.getMails());
    }

    // ── Bestaetigen ─────────────────────────────────────────────────────

    /** Fuer die Seite hinter dem Link: zu welcher Anmeldung gehoert er? Gleiche Fehler wie bestaetigen. */
    public record LinkStand(String email, String name) {}

    @Transactional(readOnly = true)
    public LinkStand link(String token, String ip, Instant jetzt) {
        pruefeAktiv();
        drossel(bestaetigenJeIp, ip, jetzt);
        SelbstAnmeldung a = offen(token, jetzt, false);
        return new LinkStand(a.getEmail(), a.getName());
    }

    /**
     * Klick auf den Link und Passwort festgelegt: Laden anlegen und gleich
     * anmelden. Fehler: 400 UNGUELTIG, PASSWORT oder ZUSTIMMUNG,
     * 410 ABGELAUFEN, 409 SCHON_BESTAETIGT oder KONTO_GIBT_ES.
     *
     * @param zustimmung  Haken AGB und AVV auf der Seite hinter dem Link.
     *                    Pflicht. Erst hier ist klar, dass der Inhaber des
     *                    Postfachs zustimmt - deshalb wird diese Zustimmung am
     *                    Laden gespeichert, mit Zeitpunkt jetzt.
     * @param unternehmer eigener Haken "als Unternehmer, nicht als
     *                    Privatperson" (Rechtspruefung Frage 27). Pflicht.
     * @param sprache     Sprache der Oberflaeche beim Klick (fuer den Nachweis
     *                    des Haken-Texts), sonst die der Anmeldung.
     */
    @Transactional
    public Bestaetigt bestaetigen(String token, String passwort, boolean zustimmung, boolean unternehmer,
                                  String sprache, String ip, Instant jetzt) {
        pruefeAktiv();
        drossel(bestaetigenJeIp, ip, jetzt);
        // Mit Zeilensperre: zwei Tabs laufen nacheinander, der zweite sieht
        // danach "schon bestaetigt".
        SelbstAnmeldung a = offen(token, jetzt, true);
        pruefePasswort(passwort);
        if (!zustimmung) throw ohneZustimmung();
        if (!unternehmer) {
            throw new AnmeldeFehler(400, "UNTERNEHMER",
                    "Bitte bestätige, dass du deinen Laden als Unternehmer anmeldest.");
        }
        ShopService.Anlage anlage;
        try {
            anlage = shopService.anlegen(a.getEmail(), passwort, a.getName(), MAX_TOKENS);
        } catch (IllegalArgumentException ex) {
            throw kontoGibtEs();
        }
        Shop shop = anlage.shop();
        // Tarif bleibt der Standard: Kette (KETTE) gibt es nur ueber den Admin.
        shop.setLanguage(Texts.norm(a.getLanguage()));
        shop.setSelbstAngemeldetAm(jetzt);
        String oberflaeche = Texts.gewaehlt(sprache) != null ? Texts.gewaehlt(sprache) : Texts.norm(a.getLanguage());
        agb.anmeldungZustimmen(shop, a.getEmail(), oberflaeche, jetzt);
        shops.save(shop);
        try {
            // Jetzt schreiben, nicht erst beim Commit: legt der Admin den Laden
            // im selben Moment an, kommt die doppelte E-Mail hier als 409 an
            // und nicht als 500 nach dem Ende der Methode.
            shops.flush();
        } catch (DataIntegrityViolationException ex) {
            throw kontoGibtEs();
        }
        a.bestaetigt(shop.getId(), jetzt);
        anmeldungen.save(a);
        log.info("[ANMELDUNG] Laden {} selbst angemeldet, Gratis-Monat={}", shop.getId(), anlage.gratisMonat());
        return new Bestaetigt(jwtService.generateToken(shop.getId(), shop.getEmail(), shop.getTokenVersion()),
                shop.getId(), shop.getName(), anlage.gratisMonat());
    }

    // ── Aufraeumen ──────────────────────────────────────────────────────

    /** Nachts: offene und bestaetigte Anmeldungen 5 Tage nach Ablauf des Links loeschen. */
    @Scheduled(cron = "0 40 3 * * *", zone = "Europe/Berlin")
    public void aufraeumen() {
        try {
            aufraeumen(Instant.now());
        } catch (Exception e) {
            log.warn("[ANMELDUNG] Aufraeumen abgebrochen: {}", e.getMessage());
        }
    }

    public int aufraeumen(Instant jetzt) {
        int weg = anmeldungen.loescheAelterAls(jetzt.minus(AUFBEWAHRUNG));
        if (weg > 0) log.info("[ANMELDUNG] {} alte Anmeldungen geloescht", weg);
        return weg;
    }

    // ── intern ──────────────────────────────────────────────────────────

    /** Anmeldung zum Link, die noch bestaetigt werden kann - sonst AnmeldeFehler. */
    private SelbstAnmeldung offen(String token, Instant jetzt, boolean sperren) {
        if (token == null || token.isBlank() || token.length() > 100) {
            throw ungueltig();
        }
        String hash = tokenHash(token.strip());
        SelbstAnmeldung a = (sperren ? anmeldungen.sperreNachTokenHash(hash) : anmeldungen.findByTokenHash(hash))
                .orElseThrow(this::ungueltig);
        if (a.istBestaetigt()) {
            throw new AnmeldeFehler(409, "SCHON_BESTAETIGT",
                    "Deine E-Mail ist schon bestätigt. Melde dich einfach an.");
        }
        if (a.istAbgelaufen(jetzt)) {
            throw new AnmeldeFehler(410, "ABGELAUFEN",
                    "Der Link ist abgelaufen. Lass dir einen neuen schicken.");
        }
        if (shops.existsByEmail(a.getEmail())) {
            // Zwischendurch hat der Admin den Laden angelegt.
            throw kontoGibtEs();
        }
        return a;
    }

    private static AnmeldeFehler ohneZustimmung() {
        return new AnmeldeFehler(400, "ZUSTIMMUNG", "Bitte stimme den AGB und dem AVV zu.");
    }

    private void pruefeAktiv() {
        if (!istAktiv()) throw new AnmeldeFehler(404, "AUS", "Die Anmeldung ist gerade nicht möglich.");
    }

    private AnmeldeFehler ungueltig() {
        return new AnmeldeFehler(400, "UNGUELTIG",
                "Der Link stimmt nicht. Nimm bitte den Link aus der neuesten Mail.");
    }

    private AnmeldeFehler kontoGibtEs() {
        return new AnmeldeFehler(409, "KONTO_GIBT_ES",
                "Für diese E-Mail gibt es schon ein Konto. Melde dich einfach an.");
    }

    /**
     * Deckel der offenen Anmeldung erreicht. Ehrlich sagen, was los ist und
     * ab wann es wieder geht - "in ein paar Minuten" stimmte hier nicht.
     */
    private static AnmeldeFehler mailDeckel(SelbstAnmeldung a) {
        String ab = UHRZEIT.format(a.getGueltigBis().atZone(BERLIN));
        return new AnmeldeFehler(429, "MAIL_DECKEL",
                "Für diese E-Mail haben wir schon " + MAX_MAILS + " Links verschickt. Nimm bitte den Link "
                        + "aus der neuesten Mail. Ab " + ab + " kannst du dich hier neu anmelden. Kommt keine "
                        + "Mail an? Schreib uns an " + AnmeldeMailTexte.HILFE_MAIL + ".");
    }

    static String name(String name) {
        String n = name == null ? "" : name.replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").strip();
        if (n.length() < NAME_MIN || n.length() > NAME_MAX) {
            throw new AnmeldeFehler(400, "NAME",
                    "Der Name des Ladens muss " + NAME_MIN + " bis " + NAME_MAX + " Zeichen haben.");
        }
        return n;
    }

    static String email(String email) {
        String e = email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
        int at = e.indexOf('@');
        boolean ok = e.length() <= EMAIL_MAX
                && at > 0 && at == e.lastIndexOf('@') && at < e.length() - 1
                && e.indexOf('.', at) > at + 1 && !e.endsWith(".")
                && e.chars().noneMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c));
        if (!ok) throw new AnmeldeFehler(400, "EMAIL", "Bitte gib eine gültige E-Mail-Adresse ein.");
        return e;
    }

    static void pruefePasswort(String passwort) {
        if (passwort == null || passwort.length() < PASSWORT_MIN
                || passwort.getBytes(StandardCharsets.UTF_8).length > PASSWORT_MAX_BYTES) {
            throw new AnmeldeFehler(400, "PASSWORT",
                    "Das Passwort muss mindestens " + PASSWORT_MIN + " Zeichen haben (höchstens 72).");
        }
    }

    private static void drossel(Drossel d, String key, Instant jetzt) {
        try {
            d.pruefe(key, jetzt);
        } catch (IllegalArgumentException ex) {
            throw new AnmeldeFehler(429, "ZU_OFT", Drossel.TEXT);
        }
    }

    /**
     * Tagesgrenze je IP. Eigene Kennung IP_TAG: "in ein paar Minuten" (ZU_OFT)
     * stimmte hier nicht, es geht erst nach einem Tag wieder.
     */
    private void ipTag(String ip, Instant jetzt) {
        try {
            jeIpUndTag.pruefe(ip, jetzt);
        } catch (IllegalArgumentException ex) {
            throw new AnmeldeFehler(429, "IP_TAG", IP_TAG_TEXT);
        }
    }

    /** Ist heute noch eine Anmelde-Mail frei? Sonst 503 (zaehlt nicht). */
    private void kontingentFrei() {
        boolean melden;
        synchronized (this) {
            LocalDate heute = LocalDate.now(BERLIN);
            if (!heute.equals(kontingentTag)) {
                kontingentTag = heute;
                kontingentVerbraucht = 0;
                kontingentGemeldet = false;
            }
            if (kontingentVerbraucht < mailsProTag) return;
            melden = !kontingentGemeldet;
            kontingentGemeldet = true;
        }
        log.warn("[ANMELDUNG] Tageskontingent fuer Anmelde-Mails erschoepft ({})", mailsProTag);
        if (melden) betreiberMelden();
        throw mailGehtNicht();
    }

    /** Eine Anmelde-Mail vom Tageskontingent nehmen, sonst 503. */
    private void kontingent() {
        synchronized (this) {
            kontingentFrei();
            kontingentVerbraucht++;
        }
    }

    /**
     * Einmal am Tag Bescheid geben, wenn das Kontingent leer ist: dann kommt
     * bis Mitternacht kein neuer Laden mehr durch, und das soll nicht erst
     * auffallen, wenn sich jemand beschwert.
     */
    private void betreiberMelden() {
        BetreiberHinweisService b = betreiber;
        if (b == null) return;
        try {
            versand.execute(() -> b.melden("ANMELDUNG_KONTINGENT", null, null,
                    "Selbst-Anmeldung: Tageskontingent erschöpft",
                    "Heute sind schon " + mailsProTag + " Anmelde-Mails rausgegangen. Bis Mitternacht "
                            + "bekommt das Formular 503. Viele Anmeldungen ohne Bestätigung sprechen für einen Bot."));
        } catch (RuntimeException e) {
            log.warn("[ANMELDUNG] Betreiber-Hinweis nicht abgesetzt: {}", e.getMessage());
        }
    }

    /**
     * Mail erst nach dem Commit und auf einem anderen Thread verschicken.
     * Vorher ging sie mitten in der Transaktion raus: verlor die Anfrage danach
     * (zwei gleichzeitige Anmeldungen, Rollback), hatte der Inhaber einen Link,
     * den es nie gab. Und die Antwortzeit verriet, ob eine Mail rausging.
     * Klappt der Versand nicht, hilft "Link erneut schicken".
     */
    private void nachCommit(String an, String lang, EmailService.AnmeldeMail art, String link) {
        int stunden = (int) SelbstAnmeldung.GUELTIG.toHours();
        Runnable senden = () -> {
            try {
                if (!mail.sendAnmeldeMail(an, lang, art, link, stunden)) {
                    log.warn("[ANMELDUNG] Mail {} ging nicht raus (Limit oder Mail aus)", art);
                }
            } catch (RuntimeException e) {
                log.warn("[ANMELDUNG] Mail {} fehlgeschlagen: {}", art, e.getMessage());
            }
        };
        Runnable starten = () -> {
            try {
                versand.execute(senden);
            } catch (RuntimeException e) {
                log.warn("[ANMELDUNG] Mail {} nicht eingereiht: {}", art, e.getMessage());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { starten.run(); }
            });
        } else {
            starten.run();
        }
    }

    private static AnmeldeFehler mailGehtNicht() {
        return new AnmeldeFehler(503, "MAIL",
                "Gerade können wir keine Mail verschicken. Bitte versuch es später noch einmal.");
    }

    /**
     * Mit Sprache im Link: die Mail wird oft auf einem anderen Geraet geoeffnet,
     * und wer sich auf Arabisch angemeldet hat, sah dort die Seite auf Deutsch.
     * Deutsch ist der Standard der Website und steht nicht im Link.
     */
    private String bestaetigenLink(String token, String sprache) {
        String l = Texts.norm(sprache);
        return frontendUrl + "/anmeldung/bestaetigen?"
                + (Texts.STANDARD.equals(l) ? "" : "lang=" + l + "&") + "token=" + token;
    }

    private static String neuerToken() {
        byte[] b = new byte[32];
        ZUFALL.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static String tokenHash(String token) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
