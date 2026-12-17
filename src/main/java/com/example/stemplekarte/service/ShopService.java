package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.GratisMonat;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.GratisMonatRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.security.JwtService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.NoSuchElementException;

@Service
public class ShopService {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ShopService.class);

    private final ShopRepository shopRepo;
    private final StaffTokenRepository staffTokenRepo;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    // Null = ohne Merker (Tests): jeder neue Laden bekommt den Gratis-Monat.
    private final GratisMonatRepository gratisMonate;
    // Geheimer Schluessel fuer den Merker (HMAC). Leer = reiner SHA-256.
    private final String gratisMonatGeheim;
    // Wird geprueft, wenn es das Konto nicht gibt: sonst kaeme die Absage ohne
    // die langsame Passwortpruefung, und an der Zeit saehe man, welche E-Mails
    // ein Konto haben. Gleich beim Start erzeugt, damit auch die erste Anfrage
    // nicht auffaellt.
    private final String platzhalterHash;

    /** Ohne Gratis-Monat-Merker - fuer Tests. */
    public ShopService(ShopRepository shopRepo, StaffTokenRepository staffTokenRepo,
                       PasswordEncoder passwordEncoder, JwtService jwtService) {
        this(shopRepo, staffTokenRepo, passwordEncoder, jwtService, null, "");
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ShopService(ShopRepository shopRepo, StaffTokenRepository staffTokenRepo,
                       PasswordEncoder passwordEncoder, JwtService jwtService,
                       GratisMonatRepository gratisMonate,
                       @org.springframework.beans.factory.annotation.Value("${stempelkarte.gratis-monat-schluessel:}")
                       String gratisMonatGeheim) {
        this.shopRepo = shopRepo;
        this.staffTokenRepo = staffTokenRepo;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.gratisMonate = gratisMonate;
        this.gratisMonatGeheim = gratisMonatGeheim == null ? "" : gratisMonatGeheim.strip();
        this.platzhalterHash = passwordEncoder.encode("kein-konto");
        if (gratisMonate != null && this.gratisMonatGeheim.isEmpty()) {
            log.warn("[ANLAGE] GRATIS_MONAT_SCHLUESSEL fehlt: Gratis-Monat-Merker nur als SHA-256 der E-Mail "
                    + "(per Woerterbuch rueckrechenbar). Bitte setzen - einmal und nie mehr aendern.");
        }
    }

    /** Neuer Laden und ob er den Gratis-Monat bekommen hat. */
    public record Anlage(Shop shop, boolean gratisMonat) {}

    @Transactional
    public Shop register(String email, String password, String name, int maxTokens) {
        return anlegen(email, password, name, maxTokens).shop();
    }

    /**
     * Legt den Laden an. Den Gratis-Monat gibt es nur einmal je E-Mail
     * (Inhaber-Entscheidung 04.12.2026): Wer ihn schon hatte - gekuendigt,
     * Laden geloescht, neu angelegt - startet ohne. Dann ist die Testphase
     * sofort vorbei, es laeuft die normale Schonfrist (Shop.SCHONFRIST_TAGE),
     * danach ist gesperrt, bis die Zahlung eingerichtet ist. Die Bezahlseite
     * bucht dann sofort ab (ZahlungService.ersteAbbuchung). Ausnahme macht
     * der Admin von Hand ueber die Testphase (AdminController.setTest).
     */
    @Transactional
    public Anlage anlegen(String email, String password, String name, int maxTokens) {
        if (shopRepo.existsByEmail(email.toLowerCase().trim())) {
            throw new IllegalArgumentException("E-Mail wird bereits verwendet");
        }
        Shop shop = Shop.create(
                email.toLowerCase().trim(),
                passwordEncoder.encode(password),
                name,
                maxTokens
        );
        java.time.Instant jetzt = java.time.Instant.now();
        String merker = gratisMonate == null ? null : gratisMonatSchluessel(email, gratisMonatGeheim);
        boolean gratis = merker == null || !gratisMonate.existsById(merker);
        // Fuer die Texte (Dashboard, Mails, Scanner): ohne Gratis-Monat nie "Dein Gratis-Monat ist vorbei".
        shop.setGratisMonat(gratis);
        if (gratis) {
            // Der Admin markiert ihn danach als bezahlt (testBis = null) oder verlaengert.
            shop.setTestBis(jetzt.plus(java.time.Duration.ofDays(Shop.TEST_TAGE)));
        } else {
            shop.setTestBis(jetzt);
            // Die Mail "Dein Gratis-Monat ist seit heute vorbei" waere hier
            // Unsinn - es gab ja keinen. Die Mail zur Sperre kommt weiterhin.
            shop.setTestMailStufe(TestphaseErinnerungService.STUFE_VORBEI);
        }
        Shop saved = shopRepo.save(shop);
        staffTokenRepo.save(StaffToken.create(saved, "Standard-Mitarbeiter"));
        // Auch ohne Gratis-Monat neu schreiben: der erneute Versuch ist ein
        // Ereignis, ab dem die 2 Jahre Aufbewahrung wieder laufen.
        if (merker != null) merken(merker, saved.getId());
        if (!gratis) {
            log.info("[ANLAGE] Laden {} ohne Gratis-Monat: E-Mail hatte schon einen", saved.getId());
        }
        return new Anlage(saved, gratis);
    }

    /**
     * Laden wird geloescht: seine E-Mail als "hatte den Gratis-Monat" merken.
     * Noetig fuer Laeden von vor dem Merker und fuer geaenderte E-Mails -
     * sonst bekaeme der neu angelegte Laden wieder 30 Tage.
     */
    public void gratisMonatMerken(Shop shop) {
        if (gratisMonate == null || shop.getEmail() == null || shop.getEmail().isBlank()) return;
        merken(gratisMonatSchluessel(shop.getEmail(), gratisMonatGeheim), shop.getId());
    }

    /**
     * Merker schreiben. Gibt es ihn schon, laeuft seine Aufbewahrungsfrist
     * ab jetzt neu (GratisMonatAufraeumen); der erste Laden bleibt vermerkt.
     */
    private void merken(String merker, String shopId) {
        GratisMonat g = gratisMonate.findById(merker).orElse(null);
        if (g == null) {
            gratisMonate.save(GratisMonat.create(merker, shopId));
        } else {
            g.erneuern();
            gratisMonate.save(g);
        }
    }

    /**
     * Merker zur normierten E-Mail: klein, ohne Leerzeichen, ohne "+zusatz"
     * vor dem @ (sonst waere "laden+2@gmail.com" ein neuer Laden).
     *
     * <p>HMAC-SHA256 mit dem geheimen Schluessel (GRATIS_MONAT_SCHLUESSEL):
     * ein reiner Hash liesse sich mit einer Liste von Adressen
     * zurueckrechnen, ohne den Schluessel nicht. Der Schluessel darf sich nie
     * aendern - sonst erkennt der Merker niemanden mehr wieder. Ohne
     * Schluessel: reiner SHA-256 (Warnung beim Start).
     */
    static String gratisMonatSchluessel(String email, String geheim) {
        String e = normierteEmail(email);
        byte[] text = e.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try {
            byte[] h;
            if (geheim == null || geheim.isBlank()) {
                h = java.security.MessageDigest.getInstance("SHA-256").digest(text);
            } else {
                javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
                mac.init(new javax.crypto.spec.SecretKeySpec(
                        geheim.strip().getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
                h = mac.doFinal(text);
            }
            return java.util.HexFormat.of().formatHex(h);
        } catch (java.security.GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /**
     * E-Mail so, wie der Gratis-Monat-Merker sie sieht: klein, ohne
     * Leerzeichen, ohne "+zusatz" vor dem @. Auch die Drossel der
     * Selbst-Anmeldung zaehlt danach - sonst waeren "laden+1@" bis
     * "laden+99@" hundert verschiedene Absender.
     */
    public static String normierteEmail(String email) {
        String e = email == null ? "" : email.strip().toLowerCase(java.util.Locale.ROOT);
        int at = e.lastIndexOf('@');
        if (at > 0) {
            int plus = e.indexOf('+');
            if (plus > 0 && plus < at) e = e.substring(0, plus) + e.substring(at);
        }
        return e;
    }

    /**
     * Erst das Passwort, dann der Zustand des Kontos: ohne richtiges Passwort
     * gibt es immer dieselbe Antwort, ob das Konto fehlt, deaktiviert ist oder
     * nur das Passwort nicht stimmt.
     */
    public String login(String email, String password) {
        Shop shop = shopRepo.findByEmail(email.toLowerCase().trim()).orElse(null);
        boolean passt = passwordEncoder.matches(password, shop == null ? platzhalterHash : shop.getPasswordHash());
        if (shop == null || !passt) {
            throw new IllegalArgumentException("E-Mail oder Passwort falsch");
        }
        if (!shop.isActive()) {
            throw new AnmeldungAbgelehnt(AnmeldungAbgelehnt.KONTO_DEAKTIVIERT, "Account ist deaktiviert");
        }
        return jwtService.generateToken(shop.getId(), shop.getEmail(), shop.getTokenVersion());
    }

    public Shop getById(String id) {
        return shopRepo.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Shop nicht gefunden"));
    }

    public Shop getByEmail(String email) {
        return shopRepo.findByEmail(email.toLowerCase().trim())
                .orElseThrow(() -> new NoSuchElementException("Shop nicht gefunden"));
    }

    @Transactional
    public Shop updateProfile(String shopId, String name, String logoUrl,
                              String colorBackground, String colorForeground, String colorLabel) {
        Shop shop = getById(shopId);
        shop.update(name, logoUrl, colorBackground, colorForeground, colorLabel);
        return shopRepo.save(shop);
    }

    /**
     * Sperrbildschirm-Erinnerung ein-/ausschalten und Ladenkoordinaten setzen.
     *
     * Wirkt nicht sofort auf schon installierte Waellet-Karten: die Ortsangabe
     * steckt IM Pass, kommt also erst mit dem naechsten Stempel aufs Handy.
     * Genau dann ist sie auch relevant - der Eintrag entsteht ohnehin nur bei
     * voller Karte.
     */
    @Transactional
    public Shop updateLockScreen(String shopId, Boolean enabled,
                                 Double latitude, Double longitude) {
        if (latitude != null && (latitude < -90 || latitude > 90)) {
            throw new IllegalArgumentException("Breitengrad muss zwischen -90 und 90 liegen");
        }
        if (longitude != null && (longitude < -180 || longitude > 180)) {
            throw new IllegalArgumentException("Laengengrad muss zwischen -180 und 180 liegen");
        }
        Shop shop = getById(shopId);
        if (Boolean.TRUE.equals(enabled)
                && (latitude == null && shop.getLatitude() == null)) {
            throw new IllegalArgumentException(
                    "Ohne Koordinaten kann die Erinnerung nicht eingeschaltet werden");
        }
        shop.updateLockScreen(enabled, latitude, longitude);
        return shopRepo.save(shop);
    }

    /** Radius der Sperrbildschirm-Erinnerung. Nur die Werte aus der Auswahl im Profil. */
    @Transactional
    public Shop updateLockScreenRadius(String shopId, int meter) {
        if (!com.example.stemplekarte.wallet.ApplePassService.ERLAUBTE_RADIEN.contains(meter)) {
            throw new IllegalArgumentException("Radius muss 50, 75 oder 100 Meter sein");
        }
        Shop shop = getById(shopId);
        shop.updateLockScreenRadius(meter);
        return shopRepo.save(shop);
    }

    /**
     * Farbe des Ladennamens. Nur #RRGGBB: der Wert landet in CSS auf der
     * Kundenseite und als Zeichenfarbe im Pass-Logo.
     */
    @Transactional
    public Shop updateNameColor(String shopId, String color) {
        if (color != null && !color.isBlank() && !color.trim().matches("#[0-9A-Fa-f]{6}")) {
            throw new IllegalArgumentException("Farbe muss im Format #RRGGBB sein");
        }
        Shop shop = getById(shopId);
        shop.updateNameColor(color);
        return shopRepo.save(shop);
    }

    /**
     * Link zur Google-Bewertung. Leer = Link entfernen. Nur https und ohne
     * Leer- oder Steuerzeichen: der Link landet als href auf Seiten, die
     * fremde Kunden oeffnen - "javascript:" darf dort nie stehen.
     */
    @Transactional
    public Shop updateGoogleReviewUrl(String shopId, String url) {
        String u = (url == null) ? "" : url.trim();
        // Nur die Place-ID eingefuegt (aus Googles "Place ID Finder", z.B.
        // ChIJN1t_tDeuEmsRUsoyG83frY4): daraus den Link bauen, der direkt
        // das Bewertungsfenster oeffnet.
        if (!u.isEmpty() && u.matches("[A-Za-z0-9_-]{15,}")) {
            u = PLACE_ID_LINK + u;
        }
        if (!u.isEmpty()) {
            if (!u.startsWith("https://")) {
                throw new IllegalArgumentException("Der Link muss mit https:// beginnen");
            }
            if (u.length() > 500) {
                throw new IllegalArgumentException("Der Link darf höchstens 500 Zeichen haben");
            }
            if (u.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
                throw new IllegalArgumentException("Der Link darf keine Leerzeichen enthalten");
            }
        }
        Shop shop = getById(shopId);
        shop.updateGoogleReviewUrl(u);
        // Ohne Link gibt es nichts zu erinnern.
        if (u.isEmpty()) shop.updateBewertungErinnerung(0);
        return shopRepo.save(shop);
    }

    public static final String PLACE_ID_LINK = "https://search.google.com/local/writereview?placeid=";
    public static final int BEWERTUNG_ERINNERUNG_MAX = 20;

    /** Bewertungs-Erinnerung: 0 = aus, sonst ab dem wievielten Besuch. Braucht den Google-Link. */
    @Transactional
    public Shop updateBewertungErinnerung(String shopId, int ab) {
        if (ab < 0 || ab > BEWERTUNG_ERINNERUNG_MAX) {
            throw new IllegalArgumentException("Besuche zwischen 0 und " + BEWERTUNG_ERINNERUNG_MAX);
        }
        Shop shop = getById(shopId);
        if (ab > 0 && (shop.getGoogleReviewUrl() == null || shop.getGoogleReviewUrl().isBlank())) {
            throw new IllegalArgumentException("Erst den Google-Link eintragen");
        }
        shop.updateBewertungErinnerung(ab);
        return shopRepo.save(shop);
    }

    /** Sperrzeit am Tablet (Selbst-Stempeln): 0 (keine) bis 24 Stunden. */
    @Transactional
    public Shop updateKioskSperre(String shopId, int stunden) {
        if (stunden < Shop.KIOSK_SPERRE_KEINE || stunden > Shop.KIOSK_SPERRE_MAX) {
            throw new IllegalArgumentException("Sperre zwischen 0 und " + Shop.KIOSK_SPERRE_MAX + " Stunden");
        }
        Shop shop = getById(shopId);
        shop.updateKioskSperre(stunden);
        return shopRepo.save(shop);
    }

    /** Geburtstagsgruss ein/aus, eigener Text bis 160 Zeichen, leer = Standard. */
    @Transactional
    public Shop updateGeburtstagsgruss(String shopId, boolean enabled, String text) {
        String t = (text == null) ? "" : text.replaceAll("\\p{Cntrl}", " ").trim();
        if (t.length() > 160) {
            throw new IllegalArgumentException("Text darf hoechstens 160 Zeichen haben");
        }
        Shop shop = getById(shopId);
        if (enabled) TarifPruefung.pruefe(shop, com.example.stemplekarte.model.Tarif.Funktion.AUTO_NACHRICHTEN);
        shop.updateGeburtstagsgruss(enabled, t);
        return shopRepo.save(shop);
    }

    /** Anmeldefelder: OFF, OPTIONAL oder REQUIRED je Feld. Leer = OFF. */
    @Transactional
    public Shop updateAnmeldefelder(String shopId, String birthday, String phone) {
        Shop shop = getById(shopId);
        shop.updateAnmeldefelder(feldWert(birthday, "Geburtstag"), feldWert(phone, "Handynummer"));
        return shopRepo.save(shop);
    }

    /** Karte ohne Anmeldung (ohne Name und E-Mail) ein- oder ausschalten. */
    @Transactional
    public Shop updateAnmeldungOhneMail(String shopId, boolean an) {
        Shop shop = getById(shopId);
        shop.updateAnmeldungOhneMail(an);
        return shopRepo.save(shop);
    }

    private static String feldWert(String wert, String feld) {
        if (wert == null || wert.isBlank()) return Shop.FELD_AUS;
        String w = wert.trim().toUpperCase(java.util.Locale.ROOT);
        if (!Shop.FELD_AUS.equals(w) && !Shop.FELD_OPTIONAL.equals(w) && !Shop.FELD_PFLICHT.equals(w)) {
            throw new IllegalArgumentException(feld + ": erlaubt sind OFF, OPTIONAL oder REQUIRED");
        }
        return w;
    }

    /** Rueckhol-Nachricht. Tage nur aus der Auswahl im Profil. */
    @Transactional
    public Shop updateRueckhol(String shopId, boolean enabled, int days, String text) {
        if (!RueckholService.ERLAUBTE_TAGE.contains(days)) {
            throw new IllegalArgumentException("Tage muessen 14, 21 oder 30 sein");
        }
        if (text != null && text.length() > 160) {
            throw new IllegalArgumentException("Text darf hoechstens 160 Zeichen haben");
        }
        Shop shop = getById(shopId);
        shop.updateRueckhol(enabled, days, text);
        return shopRepo.save(shop);
    }

    /** Eigener Text fuer die Sperrbildschirm-Erinnerung. Leer = Standardtext. */
    @Transactional
    public Shop updateLockScreenTexts(String shopId, String textFull, String textProgress) {
        if (textFull != null && textFull.length() > 120) {
            throw new IllegalArgumentException("Text darf hoechstens 120 Zeichen haben");
        }
        if (textProgress != null && textProgress.length() > 120) {
            throw new IllegalArgumentException("Text darf hoechstens 120 Zeichen haben");
        }
        Shop shop = getById(shopId);
        shop.updateLockScreenTexts(textFull, textProgress);
        return shopRepo.save(shop);
    }

    @Transactional
    public Shop updateExcludeSundayFromStats(String shopId, boolean enabled) {
        Shop shop = getById(shopId);
        shop.setExcludeSundayFromStats(enabled);
        return shopRepo.save(shop);
    }

    @Transactional
    public StaffToken createStaffToken(String shopId, String label) {
        return createStaffToken(shopId, label, null);
    }

    /** rolle: MITARBEITER oder AUSHILFE, leer = MITARBEITER. */
    @Transactional
    public StaffToken createStaffToken(String shopId, String label, String rolle) {
        Shop shop = getById(shopId);
        List<StaffToken> existing = staffTokenRepo.findByShop(shop);
        if (existing.size() >= shop.getMaxTokens()) {
            throw new IllegalArgumentException(
                    "Maximale Anzahl an Staff-Tokens erreicht (" + shop.getMaxTokens() + ")"
            );
        }
        return staffTokenRepo.save(StaffToken.create(shop, label, rolle));
    }

    public List<StaffToken> getStaffTokens(String shopId) {
        Shop shop = getById(shopId);
        return staffTokenRepo.findByShop(shop);
    }
}