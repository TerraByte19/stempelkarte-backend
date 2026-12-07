package com.example.stemplekarte.service;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.SelbstAnmeldung;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.SelbstAnmeldungRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;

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
 * E-Mail und ein eigenes Tageskontingent fuer diese Mails - sonst koennte
 * ein Bot mit erfundenen Adressen das Brevo-Kontingent leeren, und die
 * Bestaetigungs-Mails echter Kunden der Laeden blieben liegen.
 *
 * <p>Das Formular antwortet immer gleich, ob die E-Mail schon einen Laden
 * hat oder nicht. Der Inhaber eines bestehenden Ladens bekommt stattdessen
 * eine Mail "Du hast schon ein Konto" - so verraet die Website niemandem,
 * wer Kunde ist.
 *
 * <p>Alles hinter SELBST_ANMELDUNG_AKTIV (Standard aus): dann antworten die
 * Endpunkte 404, auch der Link aus einer alten Mail.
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
    /** Hoechstens so viele Bestaetigungs-Mails je offener Anmeldung. */
    public static final int MAX_MAILS = 5;
    /** So lange nach Ablauf des Links bleibt die Zeile, dann loescht aufraeumen() sie. */
    public static final Duration AUFBEWAHRUNG = Duration.ofDays(5);
    /** Neue Laeden starten mit so vielen Scanner-Zugaengen, wie beim Admin ueblich. */
    static final int MAX_TOKENS = 3;

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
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
    private final boolean aktiv;
    private final String frontendUrl;
    private final int mailsProTag;

    private final Drossel anmeldenJeIp = new Drossel(5, Duration.ofHours(1));
    private final Drossel anmeldenJeMail = new Drossel(3, Duration.ofHours(1));
    private final Drossel erneutJeIp = new Drossel(10, Duration.ofHours(1));
    private final Drossel erneutJeMail = new Drossel(3, Duration.ofHours(1));
    // Den Link errat niemand (256 Bit). Die Drossel haelt nur Dauerfeuer ab.
    private final Drossel bestaetigenJeIp = new Drossel(30, Duration.ofMinutes(10));

    private LocalDate kontingentTag;
    private int kontingentVerbraucht;

    public SelbstAnmeldungService(SelbstAnmeldungRepository anmeldungen, ShopRepository shops,
                                  ShopService shopService, JwtService jwtService, EmailService mail,
                                  @Value("${stempelkarte.selbst-anmeldung.aktiv:false}") boolean aktiv,
                                  @Value("${FRONTEND_URL:https://stempelkarte-frontend.vercel.app}") String frontendUrl,
                                  @Value("${stempelkarte.selbst-anmeldung.mails-pro-tag:50}") int mailsProTag) {
        this.anmeldungen = anmeldungen;
        this.shops = shops;
        this.shopService = shopService;
        this.jwtService = jwtService;
        this.mail = mail;
        this.aktiv = aktiv;
        String erste = frontendUrl.split(",")[0].trim();
        this.frontendUrl = erste.endsWith("/") ? erste.substring(0, erste.length() - 1) : erste;
        this.mailsProTag = Math.max(0, mailsProTag);
    }

    public boolean istAktiv() { return aktiv; }

    // ── Anmelden ────────────────────────────────────────────────────────

    /**
     * Formular abgeschickt. Wirft AnmeldeFehler (404 aus, 400 Eingabe,
     * 429 zu oft, 503 Mail ging nicht raus). Kein Fehler = Mail ist raus.
     */
    @Transactional
    public void anmelden(String name, String email, String lang, String ip, Instant jetzt) {
        pruefeAktiv();
        String n = name(name);
        String e = email(email);
        String sprache = Texts.norm(lang);
        drossel(anmeldenJeIp, ip, jetzt);
        drossel(anmeldenJeMail, ShopService.normierteEmail(e), jetzt);

        if (shops.existsByEmail(e)) {
            // Kein neuer Laden, nichts geaendert. Nur ein Hinweis an den Inhaber.
            kontingent();
            schicke(e, sprache, null, EmailService.AnmeldeMail.SCHON_KONTO, frontendUrl + "/login");
            log.info("[ANMELDUNG] E-Mail hat schon einen Laden, Hinweis-Mail verschickt");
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
            throw new AnmeldeFehler(429, "ZU_OFT", Drossel.TEXT);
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
        schicke(e, sprache, n, EmailService.AnmeldeMail.BESTAETIGEN, bestaetigenLink(token));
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
        drossel(erneutJeMail, ShopService.normierteEmail(e), jetzt);
        // Vor dem Nachschauen: ein leeres Kontingent sieht fuer jede E-Mail gleich aus.
        kontingentFrei();
        SelbstAnmeldung a = anmeldungen.findByEmail(e).orElse(null);
        if (a == null || a.istBestaetigt() || a.getMails() >= MAX_MAILS || shops.existsByEmail(e)) {
            return;
        }
        kontingent();
        String token = neuerToken();
        a.neuerLink(tokenHash(token), jetzt);
        a.mailGesendet(jetzt);
        anmeldungen.save(a);
        schicke(e, a.getLanguage(), a.getName(), EmailService.AnmeldeMail.BESTAETIGEN, bestaetigenLink(token));
        log.info("[ANMELDUNG] Link erneut verschickt {} (Mail {})", a.getId(), a.getMails());
    }

    // ── Bestaetigen ─────────────────────────────────────────────────────

    /** Fuer die Seite hinter dem Link: zu welcher Anmeldung gehoert er? Gleiche Fehler wie bestaetigen. */
    public record LinkStand(String email, String name) {}

    @Transactional(readOnly = true)
    public LinkStand link(String token, String ip, Instant jetzt) {
        pruefeAktiv();
        drossel(bestaetigenJeIp, ip, jetzt);
        SelbstAnmeldung a = offen(token, jetzt);
        return new LinkStand(a.getEmail(), a.getName());
    }

    /**
     * Klick auf den Link und Passwort festgelegt: Laden anlegen und gleich
     * anmelden. Fehler: 400 UNGUELTIG oder PASSWORT, 410 ABGELAUFEN,
     * 409 SCHON_BESTAETIGT oder KONTO_GIBT_ES.
     */
    @Transactional
    public Bestaetigt bestaetigen(String token, String passwort, String ip, Instant jetzt) {
        pruefeAktiv();
        drossel(bestaetigenJeIp, ip, jetzt);
        SelbstAnmeldung a = offen(token, jetzt);
        pruefePasswort(passwort);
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
        shops.save(shop);
        a.bestaetigt(shop.getId(), jetzt);
        anmeldungen.save(a);
        log.info("[ANMELDUNG] Laden {} selbst angemeldet, Gratis-Monat={}", shop.getId(), anlage.gratisMonat());
        return new Bestaetigt(jwtService.generateToken(shop.getId(), shop.getEmail()),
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
    private SelbstAnmeldung offen(String token, Instant jetzt) {
        if (token == null || token.isBlank() || token.length() > 100) {
            throw ungueltig();
        }
        SelbstAnmeldung a = anmeldungen.findByTokenHash(tokenHash(token.strip())).orElseThrow(this::ungueltig);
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

    private void pruefeAktiv() {
        if (!aktiv) throw new AnmeldeFehler(404, "AUS", "Die Anmeldung ist gerade nicht möglich.");
    }

    private AnmeldeFehler ungueltig() {
        return new AnmeldeFehler(400, "UNGUELTIG",
                "Der Link stimmt nicht. Nimm bitte den Link aus der neuesten Mail.");
    }

    private AnmeldeFehler kontoGibtEs() {
        return new AnmeldeFehler(409, "KONTO_GIBT_ES",
                "Für diese E-Mail gibt es schon ein Konto. Melde dich einfach an.");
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

    /** Ist heute noch eine Anmelde-Mail frei? Sonst 503 (zaehlt nicht). */
    private synchronized void kontingentFrei() {
        LocalDate heute = LocalDate.now(BERLIN);
        if (!heute.equals(kontingentTag)) {
            kontingentTag = heute;
            kontingentVerbraucht = 0;
        }
        if (kontingentVerbraucht >= mailsProTag) {
            log.warn("[ANMELDUNG] Tageskontingent fuer Anmelde-Mails erschoepft ({})", mailsProTag);
            throw mailGehtNicht();
        }
    }

    /** Eine Anmelde-Mail vom Tageskontingent nehmen, sonst 503. */
    private synchronized void kontingent() {
        kontingentFrei();
        kontingentVerbraucht++;
    }

    private void schicke(String an, String lang, String name, EmailService.AnmeldeMail art, String link) {
        int stunden = (int) SelbstAnmeldung.GUELTIG.toHours();
        if (!mail.sendAnmeldeMail(an, lang, name, art, link, stunden)) {
            // Rollt die offene Anmeldung zurueck: ohne Mail kaeme nie jemand an den Link.
            throw mailGehtNicht();
        }
    }

    private static AnmeldeFehler mailGehtNicht() {
        return new AnmeldeFehler(503, "MAIL",
                "Gerade können wir keine Mail verschicken. Bitte versuch es später noch einmal.");
    }

    private String bestaetigenLink(String token) {
        return frontendUrl + "/anmeldung/bestaetigen?token=" + token;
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
