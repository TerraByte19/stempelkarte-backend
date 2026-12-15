package com.example.stemplekarte.service;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ZustimmungNachweis;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.ZustimmungNachweisRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;

/**
 * Zustimmung des Ladens zu AGB und AVV (Rechtspruefung Frage 3 und 4).
 *
 * <p>Fassungen: AGB_VERSION und AVV_VERSION. Solange eine fehlt, gilt der
 * Text als Entwurf: niemand kann zustimmen, die Selbst-Anmeldung bleibt aus
 * (SelbstAnmeldungService.istAktiv) und /agb zeigt "Entwurf". So wird nie eine
 * Zustimmung zu einem Entwurf gespeichert, die spaeter als gueltig gilt. Die
 * Kennungen muessen zu AGB_FASSUNG und AVV_FASSUNG im Frontend passen; das
 * Frontend prueft das und zeigt sonst weder Haken noch Dialog.
 *
 * <p>Schalter AGB_PFLICHT (Standard aus) gilt nur fuer Laeden, die schon da
 * sind: Dialog nach dem Login. Neue Laeden stimmen bei der Selbst-Anmeldung
 * zu, dafuer braucht es den Schalter nicht (Betreiber 15.12.2026: erst neue
 * Laeden, Bestandslaeden spaeter auf Kommando). Wird eine Fassung spaeter
 * geaendert, gilt die alte Zustimmung nicht mehr und der Dialog fragt neu.
 *
 * <p>Bewusst KEINE Sperre: fehlt die Zustimmung, laufen API, Scanner und
 * Dashboard weiter. Das Frontend zeigt nur den Dialog. Filial-Logins
 * (/api/filiale) und Scanner (Staff-Token) werden nie gefragt - zustimmen
 * muss nur der Inhaber, und er tut es fuer den ganzen Laden.
 */
@Service
public class AgbService {

    private static final Logger log = LoggerFactory.getLogger(AgbService.class);

    /** Laenge der Spalten shops.agb_version und avv_version. */
    static final int MAX_VERSION_LAENGE = 40;

    private final boolean pflichtSchalter;
    private final String version;
    private final String avvVersion;
    private final ShopRepository shopRepo;
    private final ZustimmungNachweisRepository nachweise;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public AgbService(@Value("${stempelkarte.agb.pflicht:false}") boolean pflichtSchalter,
                      @Value("${stempelkarte.agb.version:}") String version,
                      @Value("${stempelkarte.avv.version:}") String avvVersion,
                      ShopRepository shopRepo, ZustimmungNachweisRepository nachweise) {
        this(pflichtSchalter, version, avvVersion, shopRepo, nachweise, Clock.systemUTC());
    }

    AgbService(boolean pflichtSchalter, String version, String avvVersion, ShopRepository shopRepo,
               ZustimmungNachweisRepository nachweise, Clock clock) {
        this.pflichtSchalter = pflichtSchalter;
        this.version = fassung("AGB_VERSION", version);
        this.avvVersion = fassung("AVV_VERSION", avvVersion);
        this.shopRepo = shopRepo;
        this.nachweise = nachweise;
        this.clock = clock;
        if (pflichtSchalter && !fassungenGesetzt()) {
            log.warn("AGB_PFLICHT ist an, aber AGB_VERSION oder AVV_VERSION ist leer - der Dialog bleibt aus.");
        }
    }

    /** Leer oder zu lang = keine Fassung. Die Spalte fasst 40 Zeichen, dann lieber aus und laut im Log. */
    private static String fassung(String name, String wert) {
        String v = wert == null ? "" : wert.trim();
        if (v.length() > MAX_VERSION_LAENGE) {
            log.error("{} ist laenger als {} Zeichen ({}) - die Zustimmung bleibt aus.", name, MAX_VERSION_LAENGE, v.length());
            return "";
        }
        return v;
    }

    /** Beide Fassungen gesetzt: es gibt einen gueltigen Text, dem man zustimmen kann. */
    public boolean fassungenGesetzt() {
        return !version.isEmpty() && !avvVersion.isEmpty();
    }

    /** Dialog fuer Bestandslaeden wirklich an: Schalter an UND beide Fassungen gesetzt. */
    public boolean pflicht() {
        return pflichtSchalter && fassungenGesetzt();
    }

    /** Aktuelle AGB-Fassung, leer = keine gesetzt. */
    public String version() {
        return version;
    }

    /** Aktuelle AVV-Fassung, leer = keine gesetzt. */
    public String avvVersion() {
        return avvVersion;
    }

    /**
     * Stand fuer das Dashboard (steckt in GET /api/shop/me unter "agb").
     *
     * @param zustimmungNoetig true = das Frontend zeigt den Dialog. Nur bei
     *                         eingeschalteter Pflicht und fehlender oder
     *                         veralteter Zustimmung zu AGB oder AVV, oder wenn
     *                         Inhaber oder Anschrift fehlen (die fragt der
     *                         Dialog mit ab; nicht, solange der Assistent
     *                         eines neuen Ladens offen ist).
     * @param angabenFehlen    Inhaber oder Anschrift fehlen - der Dialog
     *                         zeigt dann die Felder dafuer.
     */
    public record Stand(boolean pflicht, String version, boolean akzeptiert,
                        String akzeptierteVersion, String akzeptiertAm,
                        boolean zustimmungNoetig,
                        String avvVersion, boolean avvAkzeptiert, String akzeptierteAvvVersion,
                        boolean angabenFehlen) {}

    public Stand stand(Shop shop) {
        boolean akzeptiert = shop.hatAgbAkzeptiert(version);
        boolean avvOk = shop.hatAvvAkzeptiert(avvVersion);
        boolean angabenFehlen = shop.vertragsAngabenFehlen();
        // Laeuft noch der Assistent (neuer Laden), fragt der nach Inhaber und
        // Anschrift - der Dialog wuerde sich sonst ueber Schritt 1 legen.
        boolean angabenNoetig = angabenFehlen && !shop.isAssistentOffen();
        return new Stand(pflicht(), version, akzeptiert,
                shop.getAgbVersion(),
                shop.getAgbAkzeptiertAm() != null ? shop.getAgbAkzeptiertAm().toString() : null,
                pflicht() && (!akzeptiert || !avvOk || angabenNoetig),
                avvVersion, avvOk, shop.getAvvVersion(), angabenFehlen);
    }

    /**
     * Oeffentlich (Seite /agb, Footer). In Kraft, sobald beide Fassungen
     * gesetzt sind - auch ohne AGB_PFLICHT: neue Laeden stimmen dann bei der
     * Selbst-Anmeldung zu, und /agb darf nicht "Entwurf" zeigen.
     */
    public record Oeffentlich(boolean inKraft, String version, String avvVersion) {}

    public Oeffentlich oeffentlich() {
        boolean inKraft = fassungenGesetzt();
        return new Oeffentlich(inKraft, inKraft ? version : null, inKraft ? avvVersion : null);
    }

    /**
     * Was der Dialog mitschickt. Inhaber und Anschrift nur, wenn sie fehlten.
     * unternehmer = der eigene Haken "als Unternehmer" (Rechtspruefung Frage 27).
     */
    public record Zustimmung(String version, String avvVersion, String inhaber,
                             String strasse, String plz, String ort, String sprache, Boolean unternehmer) {
        public Zustimmung(String version) {
            this(version, null, null, null, null, null, null, null);
        }
    }

    /** Alter Aufruf (nur AGB), fuer Tests und als Kurzform. */
    @Transactional
    public Stand akzeptieren(String shopId, String gezeigteVersion, String login) {
        return akzeptieren(shopId, new Zustimmung(gezeigteVersion), login);
    }

    /**
     * Der Inhaber stimmt im Dialog nach dem Login zu.
     *
     * <p>Ohne avvVersion kommt der Aufruf von einer aelteren App, deren Dialog
     * nur "Ich habe die AGB gelesen" kannte: dann zaehlt nur die AGB, der AVV
     * bleibt offen und der Dialog fragt beim naechsten Mal wieder. Mit
     * avvVersion muessen Inhaber und Anschrift danach feststehen - ein AVV
     * ohne bestimmten Verantwortlichen taugt nichts.
     *
     * @param z     die Fassungen, die der Dialog gezeigt hat. Weicht eine ab
     *              (inzwischen geaendert), gibt es 409 und der Dialog laedt neu.
     * @param login E-Mail des Inhaber-Logins
     */
    @Transactional
    public Stand akzeptieren(String shopId, Zustimmung z, String login) {
        if (!pflicht()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Die AGB-Zustimmung ist noch nicht eingeschaltet.");
        }
        if (z.version() == null || !version.equals(z.version().trim())) {
            throw geaendert();
        }
        Shop shop = shopRepo.findById(shopId)
                .orElseThrow(() -> new java.util.NoSuchElementException("Laden nicht gefunden"));
        Instant jetzt = Instant.now(clock);

        if (z.avvVersion() == null || z.avvVersion().isBlank()) {
            // Aeltere App: nur die AGB. Sie schickt keine Sprache mit, also
            // bleibt sie im Nachweis leer (nicht geraten). Art LOGIN_DIALOG_NUR_AGB
            // kennzeichnet den alten Dialog, der Text ist sein deutscher Haken.
            if (!shop.hatAgbAkzeptiert(version)) {
                shop.agbAkzeptieren(version, login, jetzt);
                shopRepo.save(shop);
                nachweis(shop, ZustimmungNachweis.Art.LOGIN_DIALOG_NUR_AGB, null, null, login, null,
                        ZustimmungTexte.LOGIN_DIALOG_NUR_AGB, jetzt);
                log.info("AGB {} akzeptiert (alter Dialog ohne AVV): Laden {} durch {}", version, shopId, login);
            }
            return stand(shop);
        }
        if (!avvVersion.equals(z.avvVersion().trim())) {
            throw geaendert();
        }
        // Eigener, deutlicher Haken fuer die Unternehmer-Eigenschaft: die
        // Zustimmung zu den AGB allein reicht dafuer nicht (Frage 27, OLG Hamm).
        if (!Boolean.TRUE.equals(z.unternehmer())) {
            throw new IllegalArgumentException("Bitte bestätige, dass du deinen Laden als Unternehmer führst.");
        }

        boolean geaendert = angabenUebernehmen(shop, z);
        if (shop.vertragsAngabenFehlen()) {
            throw new IllegalArgumentException("Bitte trag Inhaber und Anschrift deines Ladens ein.");
        }
        if (!shop.hatAgbAkzeptiert(version) || !shop.hatAvvAkzeptiert(avvVersion) || geaendert) {
            String sprache = Texts.norm(z.sprache());
            shop.vertragZustimmen(version, avvVersion, login, jetzt);
            shopRepo.save(shop);
            nachweis(shop, ZustimmungNachweis.Art.LOGIN_DIALOG, avvVersion, true, login, sprache,
                    ZustimmungTexte.loginDialog(sprache), jetzt);
            log.info("AGB {} und AVV {} akzeptiert: Laden {} durch {}", version, avvVersion, shopId, login);
        }
        return stand(shop);
    }

    /**
     * Inhaber und Anschrift aus dem Dialog. Nur, was geschickt wurde - und
     * nichts ueberschreiben, was der Laden schon hat und hier nicht sieht
     * (der Dialog zeigt die Felder nur, wenn etwas fehlt). true = geaendert.
     */
    private static boolean angabenUebernehmen(Shop shop, Zustimmung z) {
        boolean geaendert = false;
        if (!LadenAngaben.sauber(z.inhaber()).isEmpty()) {
            String name = LadenAngaben.inhaber(z.inhaber());
            if (!name.equals(shop.getInhaber())) {
                shop.setInhaber(name);
                geaendert = true;
            }
        }
        if (LadenAngaben.adresseGeschickt(z.strasse(), z.plz(), z.ort())) {
            String adresse = LadenAngaben.adresse(z.strasse(), z.plz(), z.ort());
            if (!adresse.equals(shop.getAdresse())) {
                shop.setAdresse(adresse);
                geaendert = true;
            }
        }
        return geaendert;
    }

    /**
     * Selbst-Anmeldung: der neue Laden stimmt AGB und AVV zu und bestaetigt,
     * Unternehmer zu sein. Ohne gueltige Fassungen kommt man gar nicht hierher
     * (SelbstAnmeldungService.istAktiv) - zur Sicherheit trotzdem 409.
     */
    public void anmeldungZustimmen(Shop shop, String email, String sprache, Instant jetzt) {
        if (!fassungenGesetzt()) {
            throw new IllegalStateException("Ohne AGB_VERSION und AVV_VERSION gibt es nichts, dem zugestimmt wird.");
        }
        String l = Texts.norm(sprache);
        shop.vertragZustimmen(version, avvVersion, email, jetzt);
        nachweis(shop, ZustimmungNachweis.Art.ANMELDUNG, avvVersion, true, email, l,
                ZustimmungTexte.anmeldung(l), jetzt);
    }

    /** Inhaber und Anschrift aus dem Profil aendern. Beides Pflicht, es gibt sie ja schon oder soll sie geben. */
    @Transactional
    public Shop angabenSpeichern(String shopId, String inhaber, String strasse, String plz, String ort) {
        String name = LadenAngaben.inhaber(inhaber);
        String adresse = LadenAngaben.adresse(strasse, plz, ort);
        Shop shop = shopRepo.findById(shopId)
                .orElseThrow(() -> new java.util.NoSuchElementException("Laden nicht gefunden"));
        shop.setInhaber(name);
        shop.setAdresse(adresse);
        Shop gespeichert = shopRepo.save(shop);
        // Ohne Inhalt: Name und Anschrift gehoeren nicht ins Log.
        log.info("Vertragsangaben geaendert, Laden {}", shopId);
        return gespeichert;
    }

    private void nachweis(Shop shop, ZustimmungNachweis.Art art, String avv, Boolean unternehmer,
                          String email, String sprache, String text, Instant jetzt) {
        nachweise.save(ZustimmungNachweis.neu(shop, art, version, avv, unternehmer, email, sprache, text, jetzt));
    }

    private static ResponseStatusException geaendert() {
        return new ResponseStatusException(HttpStatus.CONFLICT,
                "Die AGB oder der AVV wurden inzwischen geändert. Bitte lade die Seite neu.");
    }
}
