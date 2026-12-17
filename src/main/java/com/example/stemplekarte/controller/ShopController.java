package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.*;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.SentNewsletterRepository;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.service.EmailService;
import com.example.stemplekarte.service.GesperrteKartenAuffrischer;
import com.example.stemplekarte.service.NewsletterService;
import com.example.stemplekarte.service.PointsMath;
import com.example.stemplekarte.service.RewardService;
import com.example.stemplekarte.service.ShopService;
import com.example.stemplekarte.service.StatsService;
import com.example.stemplekarte.wallet.CloudinaryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Tag(name = "Shop", description = "Shop-Profil und Karten-Verwaltung")
@SecurityRequirement(name = "bearerAuth")
@RestController
@RequestMapping("/api/shop")
public class ShopController {

    private final ShopService shopService;
    private final CardService cardService;
    private final CustomerCardRepository customerCardRepo;
    // Zahlung ueber Stripe. Optional, damit bestehende Tests den Controller weiter bauen koennen.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.ZahlungService zahlung;
    // AGB-Zustimmung. Optional wie zahlung: fehlt der Dienst (Tests), steht "agb" nicht in /me.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.AgbService agb;
    private final CloudinaryService cloudinaryService;
    private final EmailService emailService;
    private final SentNewsletterRepository sentNewsletterRepo;
    private final StatsService statsService;
    private final NewsletterService newsletterService;
    private final RewardService rewardService;
    private final GesperrteKartenAuffrischer gesperrteKarten;

    @Value("${stempelkarte.base-url:http://localhost:8080}")
    private String baseUrl;

    public ShopController(ShopService shopService, CardService cardService,
                          CustomerCardRepository customerCardRepo, CloudinaryService cloudinaryService,
                          EmailService emailService, SentNewsletterRepository sentNewsletterRepo,
                          StatsService statsService, NewsletterService newsletterService,
                          RewardService rewardService, GesperrteKartenAuffrischer gesperrteKarten) {
        this.gesperrteKarten = gesperrteKarten;
        this.shopService = shopService;
        this.cardService = cardService;
        this.customerCardRepo = customerCardRepo;
        this.cloudinaryService = cloudinaryService;
        this.emailService = emailService;
        this.sentNewsletterRepo = sentNewsletterRepo;
        this.statsService = statsService;
        this.newsletterService = newsletterService;
        this.rewardService = rewardService;
    }

    public record UpdateProfileRequest(String name, String logoUrl,
                                       String colorBackground, String colorForeground,
                                       String colorLabel) {}

    public record CreateCardRequest(
            @NotBlank String name,
            @NotBlank String description,
            int rewardThreshold,
            @NotBlank String rewardText,
            String walletStyle,
            String stampIconType,
            String stampPreset,
            String stampColor,
            String emptyStampStyle,
            String colorBackground,
            String colorForeground,
            String colorLabel,
            String logoUrl,
            String heroImageUrl,
            String stampIconUrl
    ) {}

    public record CardResponse(
            String id, String name, String description,
            int rewardThreshold, String rewardText,
            String walletStyle, String stampIconType, String stampPreset,
            String stampColor, String emptyStampStyle, String stampIconUrl,
            String colorBackground, String colorForeground, String colorLabel,
            String logoUrl, String heroImageUrl,
            String type, Integer pointsPerEuroX100, String pointsRounding,
            // 10er-Karte: Einheit der Besuche ("Kurse"); rewardThreshold = Paketgroesse.
            String paketEinheit,
            // Alle eigenen Stempel-Bilder in Reihenfolge; stampIconUrl ist das erste.
            java.util.List<String> stampIconUrls,
            // Name neben dem Logo im Apple-Pass; "" = Ladenname.
            String walletName,
            // Darf der Laden gerade Guthaben verkaufen (beide Schalter an)?
            boolean guthabenAktiv
    ) {
        static CardResponse from(Card c, boolean guthabenAktiv) {
            return new CardResponse(
                    c.getId(), c.getName(), c.getDescription(),
                    c.getRewardThreshold(), c.getRewardText(),
                    c.getWalletStyle(), c.getStampIconType(), c.getStampPreset(),
                    c.getStampColor(), c.getEmptyStampStyle(),
                    c.getStampIconUrl() != null ? c.getStampIconUrl() : "",
                    c.getColorBackground(), c.getColorForeground(), c.getColorLabel(),
                    c.getLogoUrl() != null ? c.getLogoUrl() : "",
                    c.getHeroImageUrl() != null ? c.getHeroImageUrl() : "",
                    c.getType().name(),
                    c.getPointsPerEuroX100(),
                    c.isPoints() ? c.getPointsRounding().name() : null,
                    c.isPackage() ? c.getPaketEinheit() : null,
                    c.getStampIconListe(),
                    c.getWalletName() != null ? c.getWalletName() : "",
                    guthabenAktiv
            );
        }
    }

    public record CreatePackageCardRequest(
            @NotBlank String name,
            @NotBlank String description,
            Integer groesse,
            String einheit,
            String colorBackground, String colorForeground, String colorLabel,
            String logoUrl, String heroImageUrl
    ) {}

    public record PaketRequest(Integer groesse, String einheit) {}

    public record CreatePointsCardRequest(
            @NotBlank String name,
            @NotBlank String description,
            int pointsPerEuroX100,
            String pointsRounding,
            String colorBackground, String colorForeground, String colorLabel,
            String logoUrl, String heroImageUrl
    ) {}

    public record CreateMemberCardRequest(
            @NotBlank String name,
            @NotBlank String description,
            String colorBackground, String colorForeground, String colorLabel,
            String logoUrl, String heroImageUrl
    ) {}

    public record RewardRequest(@NotBlank String name, long costPointsX100) {}

    public record RewardResponse(String id, String name, long costPointsX100,
                                 String costText, int sortOrder) {
        static RewardResponse from(Reward r) {
            return new RewardResponse(r.getId(), r.getName(), r.getCostPointsX100(),
                    PointsMath.formatiere(r.getCostPointsX100()), r.getSortOrder());
        }
    }

    // rolle: der Login nimmt fuer das Handy des Inhabers keinen Tablet-Zugang (KIOSK).
    // tokenVerborgen: Support-Zugang, token ist dann leer (wie TeamService.Zugang).
    public record StaffTokenResponse(String token, String label, String rolle, boolean tokenVerborgen) {
        static StaffTokenResponse from(StaffToken t, boolean verborgen) {
            return new StaffTokenResponse(verborgen ? "" : t.getToken(), t.getLabel(), t.getRolle(), verborgen);
        }
    }

    // Request-Objekt für die Base64 Bild-Uploads vom Frontend
    public record ImageUploadRequest(String base64, String extension) {}

    // Guthabenkarte. Optional wie zahlung: ohne den Dienst (Tests) ist sie aus.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.GuthabenService guthaben;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.GuthabenSchalter guthabenSchalter;

    private boolean guthabenAktiv(Shop shop) {
        return guthabenSchalter != null && guthabenSchalter.aktiv(shop);
    }

    private CardResponse antwort(Card card, Shop shop) {
        return CardResponse.from(card, guthabenAktiv(shop));
    }

    private Shop currentShop(Authentication auth) {
        return ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
    }

    // --- BILD UPLOAD ENDPOINTS ---






    // --- STANDARD SHOP ENDPOINTS ---

    @Operation(summary = "Eigenes Shop-Profil abrufen")
    @GetMapping("/me")
    public Map<String, Object> me(Authentication auth) {
        Shop shop = currentShop(auth);
        Map<String, Object> map = new HashMap<>();
        map.put("id", shop.getId());
        map.put("name", shop.getName());
        map.put("email", shop.getEmail());
        map.put("colorBackground", shop.getColorBackground());
        map.put("colorForeground", shop.getColorForeground());
        map.put("colorLabel", shop.getColorLabel());
        map.put("logoUrl", shop.getLogoUrl() != null ? shop.getLogoUrl() : "");
        map.put("heroImageUrl", shop.getHeroImageUrl() != null ? shop.getHeroImageUrl() : "");
        map.put("logoOriginalUrl", shop.getLogoOriginalUrl() != null ? shop.getLogoOriginalUrl() : "");
        map.put("heroOriginalUrl", shop.getHeroOriginalUrl() != null ? shop.getHeroOriginalUrl() : "");
        // Sperrbildschirm-Erinnerung. lockScreenActive sagt, ob sie WIRKLICH
        // greift - eingeschaltet ohne Koordinaten tut nichts.
        map.put("lockScreenEnabled", Boolean.TRUE.equals(shop.getLockScreenEnabled()));
        map.put("lockScreenActive", shop.isLockScreenActive());
        map.put("latitude", shop.getLatitude());
        map.put("longitude", shop.getLongitude());
        // Standort-Pflicht: das Dashboard zeigt daraus Hinweis oder Warnung.
        map.put("standortGesetzt", com.example.stemplekarte.service.StandortPflicht.hatStandort(shop));
        map.put("geoBefreit", shop.isGeoBefreit());
        map.put("scanGesperrt", !com.example.stemplekarte.service.StandortPflicht
                .darfScannen(shop, java.time.Instant.now()));
        map.put("standortFristBis",
                com.example.stemplekarte.service.StandortPflicht.fristEnde().toString());
        map.put("lockScreenTextFull", shop.getLockScreenTextFull());
        map.put("lockScreenTextProgress", shop.getLockScreenTextProgress());
        map.put("lockScreenRadiusMeter",
                com.example.stemplekarte.wallet.ApplePassService.radiusFuer(shop));
        rueckholFelder(map, shop);
        map.put("nameColor", shop.getNameColor());
        map.put("googleReviewUrl", shop.getGoogleReviewUrl() != null ? shop.getGoogleReviewUrl() : "");
        map.put("reviewReminderVisits", shop.getBewertungErinnerungAb());
        map.put("kioskSperreStunden", shop.getKioskSperreStunden());
        map.put("signupBirthday", shop.getSignupBirthday());
        map.put("signupPhone", shop.getSignupPhone());
        map.put("signupOhneMail", shop.isAnmeldungOhneMail());
        // Vom Admin: keine E-Mails fuer diesen Laden. Dann gibt es Karten
        // nur ohne Anmeldung, egal wie signupOhneMail steht.
        map.put("mailsAus", shop.isMailsAus());
        map.put("birthdayGreetingEnabled", shop.isGeburtstagsgrussAktiv());
        map.put("birthdayGreetingText", shop.getBirthdayGreetingText());
        map.put("birthdayGreetingDefault", Shop.GEBURTSTAG_STANDARD);
        map.put("tarif", shop.getTarif().name());
        // Tarif Kette: zaehlt der Hauptstandort als Filiale (sonst immer true).
        map.put("hauptIstFiliale", shop.isHauptIstFiliale());
        // Testphase: testTage null = keine, 0 = zu Ende. Gesperrt ist erst testVorbei (nach der Schonfrist).
        map.put("testBis", shop.getTestBis() != null ? shop.getTestBis().toString() : null);
        // Sonderpreis 0 Euro: dauerhaft frei, nie gesperrt - keine Testphase zeigen.
        map.put("testTage", shop.isKostenlos() ? null : shop.testTageUebrig(java.time.Instant.now()));
        // Nur mit Gratis-Monat heisst es "Dein Gratis-Monat ist vorbei", sonst neutral.
        // Fehlt das Feld (altes Backend), zeigt das Dashboard den neutralen Text.
        map.put("gratisMonat", shop.hatteGratisMonat());
        map.put("testVorbei", com.example.stemplekarte.service.TarifPruefung.testVorbei(shop, java.time.Instant.now()));
        // Schonfrist: Test vorbei, aber noch nichts gesperrt (7 Tage).
        map.put("inSchonfrist", com.example.stemplekarte.service.TarifPruefung.inSchonfrist(shop, java.time.Instant.now()));
        map.put("schonfristTage", shop.schonfristTageUebrig(java.time.Instant.now()));
        // Konto loeschen beantragt: Tag der endgueltigen Loeschung (Profil, Dashboard). Sonst null.
        map.put("loeschungAm", shop.loeschungAm() != null ? shop.loeschungAm().toString() : null);
        // Angaben fuer den AVV (Profil "Angaben fuer den Vertrag", AVV-Seite).
        map.put("inhaber", shop.getInhaber());
        map.put("adresse", shop.getAdresse());
        // AGB: zustimmungNoetig = Dialog zeigen. Sperrt nichts.
        if (agb != null) map.put("agb", agb.stand(shop));
        map.put("guthabenAktiv", guthabenAktiv(shop));
        return map;
    }

    public record KioskRequest(Integer stunden) {}

    @Operation(summary = "Sperrzeit am Tablet (Selbst-Stempeln) setzen, 0 (keine) bis 24 Stunden")
    @PutMapping("/me/kiosk")
    public Map<String, Object> updateKiosk(@RequestBody KioskRequest req, Authentication auth) {
        // Fehlt die Zahl, nicht still "keine Sperre" (0) setzen.
        if (req == null || req.stunden() == null) throw new IllegalArgumentException("stunden fehlt");
        Shop updated = shopService.updateKioskSperre(currentShop(auth).getId(), req.stunden());
        return Map.of("kioskSperreStunden", updated.getKioskSperreStunden());
    }

    @Operation(summary = "Preis, Kartenzahl und Testphase des Ladens",
            description = "Ein Tarif mit allem. preisArt: NORMAL, FILIALEN, FEST oder ANFRAGE "
                    + "(dann preisCent = null). funktionen ist nur noch fuer alte App-Staende da.")
    @GetMapping("/tarif")
    public com.example.stemplekarte.service.TarifPruefung.Stand tarif(Authentication auth) {
        Shop shop = currentShop(auth);
        return com.example.stemplekarte.service.TarifPruefung.stand(shop,
                customerCardRepo.countDistinctCustomersByShop(shop),
                customerCardRepo.countByCard_Shop(shop),
                zahlung != null && zahlung.moeglich(shop));
    }

    public record GeburtstagRequest(boolean enabled, String text) {}

    @Operation(summary = "Geburtstagsgruss einstellen",
            description = "Ab 9 Uhr bekommt jeder, der heute Geburtstag hat, eine Nachricht auf "
                    + "die Wallet-Karte (als Kampagne, erscheint im Verlauf). Braucht den "
                    + "Geburtstag im Anmeldeformular. Text leer = Standardtext.")
    @PutMapping("/me/geburtstag")
    public Map<String, Object> updateGeburtstag(@RequestBody GeburtstagRequest req, Authentication auth) {
        Shop updated = shopService.updateGeburtstagsgruss(currentShop(auth).getId(), req.enabled(), req.text());
        Map<String, Object> out = new HashMap<>();
        out.put("birthdayGreetingEnabled", updated.isGeburtstagsgrussAktiv());
        out.put("birthdayGreetingText", updated.getBirthdayGreetingText());
        return out;
    }

    public record AnmeldefelderRequest(String birthday, String phone) {}

    @Operation(summary = "Anmeldefelder einstellen",
            description = "Je Feld OFF, OPTIONAL oder REQUIRED. Wirkt auf neue Anmeldungen ueber "
                    + "/karte-neu/{cardId}. Name und E-Mail bleiben immer Pflicht.")
    @PutMapping("/me/anmeldefelder")
    public Map<String, Object> updateAnmeldefelder(@RequestBody AnmeldefelderRequest req, Authentication auth) {
        Shop updated = shopService.updateAnmeldefelder(currentShop(auth).getId(), req.birthday(), req.phone());
        Map<String, Object> out = new HashMap<>();
        out.put("signupBirthday", updated.getSignupBirthday());
        out.put("signupPhone", updated.getSignupPhone());
        return out;
    }

    public record OhneMailRequest(boolean enabled) {}

    @Operation(summary = "Karte ohne Anmeldung ein- oder ausschalten",
            description = "An: auf /karte-neu/{cardId} tippt der Kunde nichts ein, ein Tipp auf "
                    + "\"Karte holen\" reicht. Solche Kunden haben keinen Namen und keine E-Mail "
                    + "(kein Newsletter, keine Wiederherstellung) und bekommen kein Willkommensgeschenk.")
    @PutMapping("/me/anmeldung-ohne-mail")
    public Map<String, Object> updateAnmeldungOhneMail(@RequestBody OhneMailRequest req, Authentication auth) {
        Shop updated = shopService.updateAnmeldungOhneMail(currentShop(auth).getId(), req.enabled());
        return Map.of("signupOhneMail", updated.isAnmeldungOhneMail());
    }

    public record GoogleReviewRequest(String url) {}

    @Operation(summary = "Link zur Google-Bewertung setzen",
            description = "Erscheint als \"Bewerte uns bei Google\" auf der Anmeldeseite und der "
                    + "Kartenseite der Kunden. Leer = Link entfernen. Nur https.")
    @PutMapping("/me/google-review")
    public Map<String, Object> updateGoogleReview(@RequestBody GoogleReviewRequest req, Authentication auth) {
        Shop updated = shopService.updateGoogleReviewUrl(currentShop(auth).getId(), req.url());
        Map<String, Object> out = new HashMap<>();
        out.put("googleReviewUrl", updated.getGoogleReviewUrl() != null ? updated.getGoogleReviewUrl() : "");
        out.put("reviewReminderVisits", updated.getBewertungErinnerungAb());
        return out;
    }

    public record BewertungsErinnerungRequest(int visits) {}

    @Operation(summary = "Bewertungs-Erinnerung einstellen",
            description = "0 = aus. Sonst bekommt jede Karte ab dem so-vielten Besuch einmalig am "
                    + "naechsten Vormittag \"Magst du uns bei Google bewerten?\" mit dem Link "
                    + "(als Kampagne, erscheint im Verlauf). Braucht den Google-Link.")
    @PutMapping("/me/bewertungs-erinnerung")
    public Map<String, Object> updateBewertungsErinnerung(@RequestBody BewertungsErinnerungRequest req,
                                                          Authentication auth) {
        Shop updated = shopService.updateBewertungErinnerung(currentShop(auth).getId(), req.visits());
        return Map.of("reviewReminderVisits", updated.getBewertungErinnerungAb());
    }

    public record NameColorRequest(String color) {}

    @Operation(summary = "Farbe des Ladennamens setzen",
            description = "Wirkt auf der Kundenseite und im Apple-Pass (Name wird dann ins "
                    + "Logo gezeichnet). Leer = automatisch. Google Wallet waehlt die Farbe selbst.")
    @PutMapping("/me/name-color")
    public Map<String, Object> updateNameColor(@RequestBody NameColorRequest req, Authentication auth) {
        Shop updated = shopService.updateNameColor(currentShop(auth).getId(), req.color());
        Map<String, Object> out = new HashMap<>();
        out.put("nameColor", updated.getNameColor());
        return out;
    }

    private static void rueckholFelder(Map<String, Object> map, Shop shop) {
        map.put("winbackEnabled", shop.isRueckholAktiv());
        map.put("winbackDays", com.example.stemplekarte.service.RueckholService.tageFuer(shop));
        map.put("winbackText", shop.getWinbackText());
    }

    public record WinbackRequest(boolean enabled, int days, String text) {}

    @Operation(summary = "Rueckhol-Nachricht einstellen",
            description = "Wer so viele Tage (14, 21 oder 30) nicht da war, bekommt einmal "
                    + "eine Nachricht auf seine Wallet-Karte. Text leer = Standardtext.")
    @PutMapping("/me/winback")
    public Map<String, Object> updateWinback(@RequestBody WinbackRequest req, Authentication auth) {
        Shop updated = shopService.updateRueckhol(
                currentShop(auth).getId(), req.enabled(), req.days(), req.text());
        Map<String, Object> out = new HashMap<>();
        rueckholFelder(out, updated);
        return out;
    }

    public record LockScreenRequest(Boolean enabled, Double latitude, Double longitude,
                                    String textFull, String textProgress,
                                    Integer radiusMeter) {}

    @Operation(summary = "Sperrbildschirm-Erinnerung ein-/ausschalten",
            description = "Ist die Karte voll, bietet iOS sie in Ladennaehe auf dem "
                    + "Sperrbildschirm an. Braucht die Koordinaten des Ladens. Wirkt auf "
                    + "bestehende Wallet-Karten erst mit dem naechsten Stempel.")
    @PutMapping("/me/lockscreen")
    public Map<String, Object> updateLockScreen(@RequestBody LockScreenRequest req,
                                                Authentication auth) {
        Shop shop = currentShop(auth);
        Shop updated = shopService.updateLockScreen(
                shop.getId(), req.enabled(), req.latitude(), req.longitude());
        updated = shopService.updateLockScreenTexts(
                shop.getId(), req.textFull(), req.textProgress());
        // Aeltere Oberflaechen schicken keinen Radius - dann bleibt er, wie er ist.
        if (req.radiusMeter() != null) {
            updated = shopService.updateLockScreenRadius(shop.getId(), req.radiusMeter());
        }
        Map<String, Object> out = new HashMap<>();
        out.put("lockScreenEnabled", Boolean.TRUE.equals(updated.getLockScreenEnabled()));
        out.put("lockScreenActive", updated.isLockScreenActive());
        out.put("latitude", updated.getLatitude());
        out.put("longitude", updated.getLongitude());
        out.put("lockScreenTextFull", updated.getLockScreenTextFull());
        out.put("lockScreenTextProgress", updated.getLockScreenTextProgress());
        out.put("lockScreenRadiusMeter",
                com.example.stemplekarte.wallet.ApplePassService.radiusFuer(updated));
        return out;
    }

    public record ExcludeSundayRequest(boolean enabled) {}

    @Operation(summary = "Sonntag aus der Statistik ausschliessen (Ø/Tag, staerkster/ruhigster Tag)",
            description = "Wirkt auf /stats/summary - auch die Ansicht im Admin-Panel, die "
                    + "denselben Wert nur anzeigt, ohne eigenen Schalter.")
    @PutMapping("/stats/exclude-sunday")
    public Map<String, Object> updateExcludeSunday(@RequestBody ExcludeSundayRequest req,
                                                    Authentication auth) {
        Shop shop = currentShop(auth);
        Shop updated = shopService.updateExcludeSundayFromStats(shop.getId(), req.enabled());
        return Map.of("excludeSunday", Boolean.TRUE.equals(updated.getExcludeSundayFromStats()));
    }

    @Operation(summary = "Shop-Profil aktualisieren")
    @PutMapping("/me")
    public Map<String, Object> updateProfile(@RequestBody UpdateProfileRequest req,
                                             Authentication auth) {
        Shop shop = currentShop(auth);
        com.example.stemplekarte.service.BildUrl.pruefe(req.logoUrl(), "logoUrl");
        Shop updated = shopService.updateProfile(shop.getId(), req.name(), req.logoUrl(),
                req.colorBackground(), req.colorForeground(), req.colorLabel());
        return Map.of(
                "id", updated.getId(),
                "name", updated.getName(),
                "colorBackground", updated.getColorBackground(),
                "colorForeground", updated.getColorForeground(),
                "colorLabel", updated.getColorLabel()
        );
    }

    @Operation(summary = "Neue Stempelkarte erstellen")
    @PostMapping("/cards")
    public CardResponse createCard(@RequestBody CreateCardRequest req, Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.create(shop, req.name(), req.description(),
                req.rewardThreshold(), req.rewardText());
        card.updateDesign(req.walletStyle(), req.stampIconType(), req.stampPreset(),
                req.stampColor(), req.emptyStampStyle());
        card.updateColors(req.colorBackground(), req.colorForeground(), req.colorLabel());

        // URLs setzen, falls sie beim Erstellen mitgeschickt wurden. Der
        // Server laedt diese Adressen spaeter beim Bauen des Passes, deshalb
        // zuerst pruefen.
        com.example.stemplekarte.service.BildUrl.pruefe(req.logoUrl(), "logoUrl");
        com.example.stemplekarte.service.BildUrl.pruefe(req.heroImageUrl(), "heroImageUrl");
        com.example.stemplekarte.service.BildUrl.pruefe(req.stampIconUrl(), "stampIconUrl");
        if (req.logoUrl() != null) card.setLogoUrl(req.logoUrl());
        if (req.heroImageUrl() != null) card.setHeroImageUrl(req.heroImageUrl());
        if (req.stampIconUrl() != null) card.setStampIconUrl(req.stampIconUrl());

        cardService.save(card);
        return antwort(card, shop);
    }

    @Operation(summary = "Neue Mitgliedskarte erstellen",
            description = "Ausweis im Wallet ohne Stempel und Punkte. Der Scan zaehlt den Besuch.")
    @PostMapping("/cards/member")
    public CardResponse createMemberCard(@Valid @RequestBody CreateMemberCardRequest req, Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.createMember(shop, req.name(), req.description());
        card.updateColors(req.colorBackground(), req.colorForeground(), req.colorLabel());
        com.example.stemplekarte.service.BildUrl.pruefe(req.logoUrl(), "logoUrl");
        com.example.stemplekarte.service.BildUrl.pruefe(req.heroImageUrl(), "heroImageUrl");
        if (req.logoUrl() != null) card.setLogoUrl(req.logoUrl());
        if (req.heroImageUrl() != null) card.setHeroImageUrl(req.heroImageUrl());
        cardService.save(card);
        return antwort(card, shop);
    }

    public record CreateBalanceCardRequest(
            @NotBlank String name,
            @NotBlank String description,
            String colorBackground, String colorForeground, String colorLabel,
            String logoUrl, String heroImageUrl
    ) {}

    @Operation(summary = "Neue Guthabenkarte erstellen",
            description = "Hoechstens eine aktive je Laden. 404, solange Guthaben fuer den Laden nicht eingeschaltet ist.")
    @PostMapping("/cards/balance")
    public CardResponse createBalanceCard(@Valid @RequestBody CreateBalanceCardRequest req, Authentication auth) {
        Shop shop = currentShop(auth);
        com.example.stemplekarte.service.BildUrl.pruefe(req.logoUrl(), "logoUrl");
        com.example.stemplekarte.service.BildUrl.pruefe(req.heroImageUrl(), "heroImageUrl");
        return antwort(guthaben.karteAnlegen(shop, req.name(), req.description(),
                new com.example.stemplekarte.service.GuthabenService.KartenDesign(req.colorBackground(),
                        req.colorForeground(), req.colorLabel(), req.logoUrl(), req.heroImageUrl())), shop);
    }

    @Operation(summary = "Neue 10er-Karte erstellen",
            description = "Besuchspaket: groesse Besuche je Paket (1-100), einheit z. B. \"Kurse\" (leer = Besuche). "
                    + "Der Scan bucht ab, das Personal laedt an der Kasse auf.")
    @PostMapping("/cards/package")
    public CardResponse createPackageCard(@Valid @RequestBody CreatePackageCardRequest req, Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.createPackage(shop, req.name(), req.description(), req.groesse(), req.einheit());
        card.updateColors(req.colorBackground(), req.colorForeground(), req.colorLabel());
        com.example.stemplekarte.service.BildUrl.pruefe(req.logoUrl(), "logoUrl");
        com.example.stemplekarte.service.BildUrl.pruefe(req.heroImageUrl(), "heroImageUrl");
        if (req.logoUrl() != null) card.setLogoUrl(req.logoUrl());
        if (req.heroImageUrl() != null) card.setHeroImageUrl(req.heroImageUrl());
        cardService.save(card);
        return antwort(card, shop);
    }

    @Operation(summary = "Paketgroesse und Einheit einer 10er-Karte aendern",
            description = "Wirkt nur auf kuenftige Aufladungen; bestehende Guthaben bleiben.")
    @PutMapping("/cards/{cardId}/paket")
    public CardResponse updatePaket(@PathVariable String cardId, @RequestBody PaketRequest req, Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.getByIdAndShop(cardId, shop);
        if (!card.isPackage()) {
            throw new IllegalArgumentException("Das ist keine 10er-Karte");
        }
        com.example.stemplekarte.service.PaketService.Einstellung e =
                com.example.stemplekarte.service.PaketService.pruefe(req.groesse(), req.einheit());
        card.updatePaket(e.groesse(), e.einheit());
        cardService.save(card);
        return antwort(card, shop);
    }

    @Operation(summary = "Neue Punktekarte erstellen")
    @PostMapping("/cards/points")
    public CardResponse createPointsCard(@Valid @RequestBody CreatePointsCardRequest req,
                                         Authentication auth) {
        Shop shop = currentShop(auth);
        // Fehlt die Rundung, gilt GENAU - das ist der Normalfall und die
        // Regel, die am wenigsten ueberrascht: nichts verfaellt.
        PointsRounding rundung;
        try {
            rundung = req.pointsRounding() == null
                    ? PointsRounding.GENAU
                    : PointsRounding.valueOf(req.pointsRounding());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "Unbekannte Rundungsregel: " + req.pointsRounding());
        }
        Card card = cardService.createPoints(shop, req.name(), req.description(),
                req.pointsPerEuroX100(), rundung);
        card.updateColors(req.colorBackground(), req.colorForeground(), req.colorLabel());
        com.example.stemplekarte.service.BildUrl.pruefe(req.logoUrl(), "logoUrl");
        com.example.stemplekarte.service.BildUrl.pruefe(req.heroImageUrl(), "heroImageUrl");
        if (req.logoUrl() != null) card.setLogoUrl(req.logoUrl());
        if (req.heroImageUrl() != null) card.setHeroImageUrl(req.heroImageUrl());
        cardService.save(card);
        return antwort(card, shop);
    }

    @Operation(summary = "Alle eigenen Karten auflisten")
    @GetMapping("/cards")
    public List<CardResponse> listCards(Authentication auth) {
        Shop shop = currentShop(auth);
        return cardService.getByShop(shop).stream().map(c -> antwort(c, shop)).toList();
    }

    // ── Willkommensgeschenk ─────────────────────────────────────────────
    // Eigene Route statt Felder in CardResponse: die Zaehler kosten je eine
    // Abfrage, und die Kartenliste soll dafuer nicht pro Karte zahlen.

    // Design-Felder: null = unveraendert (aelterer Client), leer = Standard.
    public record WillkommenRequest(boolean enabled, String text,
                                    String title, String hint, String imageUrl,
                                    String colorBackground, String colorForeground,
                                    String colorLabel,
                                    Boolean showTitle, Boolean showGift, Boolean showHint) {
        public WillkommenRequest(boolean enabled, String text) {
            this(enabled, text, null, null, null, null, null, null, null, null, null);
        }
    }

    // Design-Felder roh (null = Standard), damit das Panel leere Felder mit
    // Platzhalter zeigt statt den Standard als eigenen Text.
    public record WillkommenResponse(boolean enabled, String text,
                                     long offen, long eingeloest,
                                     String title, String hint, String imageUrl,
                                     String colorBackground, String colorForeground,
                                     String colorLabel,
                                     boolean showTitle, boolean showGift, boolean showHint) {}

    private static final java.util.regex.Pattern FARBE = java.util.regex.Pattern.compile("^#[0-9A-Fa-f]{6}$");

    @Operation(summary = "Willkommensgeschenk einer Karte abrufen",
            description = "Schalter, Text und was der Aushang gebracht hat: offene und "
                    + "eingeloeste Geschenke.")
    @GetMapping("/cards/{cardId}/willkommen")
    public WillkommenResponse willkommen(@PathVariable String cardId, Authentication auth) {
        return willkommenStand(cardService.getByIdAndShop(cardId, currentShop(auth)));
    }

    @Operation(summary = "Willkommensgeschenk ein-/ausschalten",
            description = "Nur Stempelkarten. Wirkt nur auf NEUE Anmeldungen. Ausschalten "
                    + "laesst bereits vergebene Geschenke einloesbar. Text leer = Standard.")
    @PutMapping("/cards/{cardId}/willkommen")
    public WillkommenResponse updateWillkommen(@PathVariable String cardId,
                                               @RequestBody WillkommenRequest req,
                                               Authentication auth) {
        Card card = cardService.getByIdAndShop(cardId, currentShop(auth));
        if (!card.isStamp()) {
            throw new IllegalArgumentException("Das Willkommensgeschenk gibt es nur für Stempelkarten");
        }
        // Steuerzeichen raus: der Text steht im Wallet-Pass, in einer Mail
        // und auf zwei Webseiten - ein Zeilenumbruch zerlegt mindestens eins davon.
        String text = sauber(req.text(), Card.WILLKOMMEN_MAX, "Der Text");
        // Alles pruefen, bevor irgendetwas an der Karte geaendert wird.
        String titel = sauber(req.title(), Card.WILLKOMMEN_TITEL_MAX, "Die Überschrift");
        String hinweis = sauber(req.hint(), Card.WILLKOMMEN_HINWEIS_MAX, "Der Hinweis");
        String bg = farbe(req.colorBackground(), "Hintergrund");
        String fg = farbe(req.colorForeground(), "Text");
        String label = farbe(req.colorLabel(), "Beschriftung");
        com.example.stemplekarte.service.BildUrl.pruefe(req.imageUrl(), "imageUrl");

        List<Object> designVorher = designStand(card);
        card.updateWillkommen(req.enabled(), text);
        card.updateWillkommenDesign(titel, hinweis, req.imageUrl(), bg, fg, label);
        card.updateWillkommenSichtbar(req.showTitle(), req.showGift(), req.showHint());
        cardService.save(card);
        // Nur bei echter Design-Aenderung: jeder Push zaehlt bei Apple gegen
        // das Tageslimit des Passes.
        if (!designStand(card).equals(designVorher)) {
            gesperrteKarten.auffrischen(card);
        }
        return willkommenStand(card);
    }

    // Steuerzeichen raus: der Text steht im Wallet-Pass, in einer Mail und
    // auf zwei Webseiten - ein Zeilenumbruch zerlegt mindestens eins davon.
    private static String sauber(String s, int max, String feld) {
        if (s == null) return null;
        String t = s.replaceAll("\\p{Cntrl}", " ").trim();
        if (t.length() > max) {
            throw new IllegalArgumentException(feld + " darf höchstens " + max + " Zeichen haben");
        }
        return t;
    }

    private static String farbe(String s, String feld) {
        if (s == null || s.isBlank()) return s;
        if (!FARBE.matcher(s.trim()).matches()) {
            throw new IllegalArgumentException("Ungültige Farbe (" + feld + "), erwartet #RRGGBB");
        }
        return s.trim();
    }

    private static List<Object> designStand(Card card) {
        return java.util.Arrays.asList(card.getWelcomeTitle(), card.getWelcomeHint(),
                card.getWelcomeImageUrl(), card.getWelcomeColorBackground(),
                card.getWelcomeColorForeground(), card.getWelcomeColorLabel(),
                card.zeigtWillkommenTitel(), card.zeigtWillkommenGeschenk(),
                card.zeigtWillkommenHinweis());
    }

    private WillkommenResponse willkommenStand(Card card) {
        return new WillkommenResponse(card.isWillkommenAktiv(), card.getWillkommenText(),
                customerCardRepo.countByCardAndWelcomePendingTrue(card),
                customerCardRepo.countByCardAndWelcomeRedeemedAtIsNotNull(card),
                card.getWelcomeTitle(), card.getWelcomeHint(), card.getWelcomeImageUrl(),
                card.getWelcomeColorBackground(), card.getWelcomeColorForeground(),
                card.getWelcomeColorLabel(), card.zeigtWillkommenTitel(),
                card.zeigtWillkommenGeschenk(), card.zeigtWillkommenHinweis());
    }

    // ── NFC-Karte fuer den Tresen ─────────────────────────────────────────
    // Die Adresse, die auf den NFC-Tag geschrieben wird. Beim ersten Abruf
    // entsteht der Schluessel; Bestandskarten haben keinen.

    public record NfcResponse(String url, String token) {}

    /** Der NFC-Weg stempelt. Eine Guthabenkarte hat nichts zu stempeln. */
    private static void keineGuthabenkarte(Card card) {
        if (card.isBalance()) {
            throw new IllegalArgumentException("Für die Guthabenkarte gibt es keinen NFC-Link. Guthaben buchst du im Scanner.");
        }
    }

    static final String NFC_KETTE =
            "Im Tarif Kette bekommt jede Filiale eigene NFC-Karten (unter „NFC-Karten der Filialen“).";

    @Operation(summary = "NFC-Adresse der Karte holen (legt beim ersten Mal den Schluessel an, im Tarif Kette nie)")
    @GetMapping("/cards/{cardId}/nfc")
    public NfcResponse nfcUrl(@PathVariable String cardId, Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.getByIdAndShop(cardId, shop);
        keineGuthabenkarte(card);
        if (card.getNfcToken() == null) {
            // Kette: kein stiller Einzel-Link. Er zaehlte als Hauptstandort,
            // stuende in keiner Filial-Verwaltung und liesse sich nach dem
            // Abschalten durch blosses Neuladen einer alten Seite wiederbeleben.
            if (com.example.stemplekarte.service.OrteService.kette(shop)) {
                throw new IllegalArgumentException(NFC_KETTE);
            }
            card.neuerNfcToken();
            cardService.save(card);
        }
        return new NfcResponse(com.example.stemplekarte.config.KundenLink.nfc(baseUrl, card.getNfcToken()), card.getNfcToken());
    }

    @Operation(summary = "Neuen NFC-Schluessel erzeugen",
            description = "Fuer verlorene Karten: die alte NFC-Karte stempelt danach nicht mehr. "
                    + "Die neue Adresse muss auf einen Tag geschrieben werden.")
    @PostMapping("/cards/{cardId}/nfc/neu")
    public NfcResponse nfcNeu(@PathVariable String cardId, Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.getByIdAndShop(cardId, shop);
        keineGuthabenkarte(card);
        // Kette: auch kein neuer Einzel-Link auf Knopfdruck - aus demselben
        // Grund wie oben. Verlorene NFC-Karten sperrt die Kette je Filiale.
        if (com.example.stemplekarte.service.OrteService.kette(shop)) {
            throw new IllegalArgumentException(NFC_KETTE);
        }
        String token = card.neuerNfcToken();
        cardService.save(card);
        return new NfcResponse(com.example.stemplekarte.config.KundenLink.nfc(baseUrl, token), token);
    }

    @Operation(summary = "Praemien einer Karte auflisten")
    @GetMapping("/cards/{cardId}/rewards")
    public List<RewardResponse> listRewards(@PathVariable String cardId, Authentication auth) {
        Card card = cardService.getByIdAndShop(cardId, currentShop(auth));
        return rewardService.list(card).stream().map(RewardResponse::from).toList();
    }

    @Operation(summary = "Praemie hinzufuegen")
    @PostMapping("/cards/{cardId}/rewards")
    public RewardResponse addReward(@PathVariable String cardId,
                                    @Valid @RequestBody RewardRequest req,
                                    Authentication auth) {
        Card card = cardService.getByIdAndShop(cardId, currentShop(auth));
        return RewardResponse.from(rewardService.add(card, req.name(), req.costPointsX100()));
    }

    @Operation(summary = "Praemie entfernen")
    @DeleteMapping("/cards/{cardId}/rewards/{rewardId}")
    public ResponseEntity<Map<String, String>> deleteReward(@PathVariable String cardId,
                                                            @PathVariable String rewardId,
                                                            Authentication auth) {
        Card card = cardService.getByIdAndShop(cardId, currentShop(auth));
        rewardService.deactivate(rewardId, card);
        return ResponseEntity.ok(Map.of("message", "Praemie entfernt"));
    }

    @Operation(summary = "Karte deaktivieren")
    @DeleteMapping("/cards/{cardId}")
    public ResponseEntity<Map<String, String>> deleteCard(@PathVariable String cardId,
                                                          Authentication auth) {
        Shop shop = currentShop(auth);
        cardService.deactivate(cardId, shop);
        return ResponseEntity.ok(Map.of("message", "Karte deaktiviert"));
    }

    @Operation(summary = "Statistiken pro Karte")
    @GetMapping("/stats")
    public List<Map<String, Object>> stats(Authentication auth) {
        Shop shop = currentShop(auth);
        return cardService.getByShop(shop).stream().map(card -> {
            List<CustomerCard> customerCards = customerCardRepo.findByCard(card);
            int totalStamps = customerCards.stream().mapToInt(CustomerCard::getStamps).sum();
            int totalRewards = customerCards.stream().mapToInt(CustomerCard::getTotalRewards).sum();
            Map<String, Object> map = new HashMap<>();
            map.put("cardId", card.getId());
            map.put("cardName", card.getName());
            map.put("customerCount", customerCards.size());
            map.put("totalStamps", totalStamps);
            map.put("totalRewards", totalRewards);
            // scansToday / scans7d: wird der QR-Code der Karte benutzt?
            map.putAll(statsService.scanZaehler(card));
            return map;
        }).toList();
    }

    @Operation(summary = "Gesamt-Statistik des Shops (aggregiert über alle Karten)")
    @GetMapping("/stats/summary")
    public Map<String, Object> statsSummary(Authentication auth) {
        return statsService.summary(currentShop(auth));
    }

    @Operation(summary = "Letzte Aktivitaeten: juengste Scans und neueste Kunden (Dashboard)")
    @GetMapping("/stats/aktivitaet")
    public Map<String, Object> statsAktivitaet(Authentication auth) {
        return statsService.aktivitaet(currentShop(auth));
    }

    // Tages-Detail: Stunden-Verteilung der Stempel fuer EINEN Tag. Wird
    // aufgerufen, wenn im Verlaufs-Diagramm ein Balken angetippt wird.
    @Operation(summary = "Stempel eines einzelnen Tages nach Stunde")
    @GetMapping("/stats/day")
    public Map<String, Object> statsDay(@RequestParam String date, Authentication auth) {
        Shop shop = currentShop(auth);
        try {
            return statsService.day(shop, java.time.LocalDate.parse(date));
        } catch (java.time.format.DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ungueltiges Datum (erwartet JJJJ-MM-TT)");
        }
    }

    @Operation(summary = "Staff-Token erstellen")
    @com.example.stemplekarte.security.NichtImSupport(TeamController.SUPPORT_LEGT_NICHTS_AN)
    @PostMapping("/staff-token")
    public StaffTokenResponse createStaffToken(@RequestBody Map<String, String> body,
                                               Authentication auth) {
        Shop shop = currentShop(auth);
        String label = body.getOrDefault("label", "Mitarbeiter");
        StaffToken token = shopService.createStaffToken(shop.getId(), label);
        return StaffTokenResponse.from(token, false);
    }

    @Operation(summary = "Alle Staff-Tokens auflisten")
    @GetMapping("/staff-tokens")
    public List<StaffTokenResponse> listStaffTokens(Authentication auth) {
        Shop shop = currentShop(auth);
        boolean verborgen = com.example.stemplekarte.security.SupportSperre.istSupport(auth);
        return shopService.getStaffTokens(shop.getId()).stream()
                .map(t -> StaffTokenResponse.from(t, verborgen)).toList();
    }

    // --- NEWSLETTER ---

    // imageUrls ist optional: Liste von URLs der via /api/shop/newsletter/image
    // hochgeladenen Bilder, die im Newsletter angezeigt werden.
    // Längen-Limits schützen Server/DB vor übergroßen Eingaben.
    public record NewsletterRequest(
            @NotBlank @Size(max = 200) String subject,
            @Size(max = 120) String headline,
            @NotBlank @Size(max = 10000) String body,
            @Size(max = 10) java.util.List<String> imageUrls,
            boolean imagesAbove,
            @Size(max = 40) String buttonText,
            @Size(max = 500) String buttonUrl) {}

    /**
     * Baut aus der Anfrage den Mail-Inhalt und prueft dabei das Knopf-Ziel.
     *
     * Der Laden tippt die Adresse selbst ein. Ohne Pruefung landet
     * "javascript:..." als klickbarer Link in fremden Postfaechern.
     */
    private EmailService.NewsletterInhalt inhaltAus(NewsletterRequest req, String betreff) {
        String url = (req.buttonUrl() != null) ? req.buttonUrl().trim() : null;
        if (url != null && !url.isBlank()
                && !url.startsWith("https://") && !url.startsWith("http://")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Das Ziel des Knopfes muss mit https:// beginnen.");
        }
        return new EmailService.NewsletterInhalt(
                betreff, req.headline(), req.body(), req.imageUrls(),
                req.imagesAbove(), req.buttonText(), url);
    }

    @Operation(summary = "Anzahl Kunden mit Werbe-Einwilligung (Vorschau für Newsletter)")
    @GetMapping("/newsletter/recipients")
    public Map<String, Object> newsletterRecipients(Authentication auth) {
        Shop shop = currentShop(auth);
        List<CustomerCard> empfaenger = newsletterService.empfaenger(shop);
        // Bestätigte (Double-Opt-In) zählen separat, nur die bekommen wirklich Mails
        long confirmed = empfaenger.stream()
                .filter(cc -> cc.getCustomer().isEmailConfirmed())
                .count();
        return Map.of(
                "total", empfaenger.size(),
                "confirmed", confirmed
        );
    }

    @Operation(summary = "Test-Newsletter nur an die eigene Shop-E-Mail senden (Vorschau)")
    @PostMapping("/newsletter/test")
    public Map<String, Object> sendTestNewsletter(@Valid @org.springframework.web.bind.annotation.RequestBody
                                                  NewsletterRequest req,
                                                  Authentication auth) {
        Shop shop = currentShop(auth);
        com.example.stemplekarte.service.TarifPruefung.pruefe(shop,
                com.example.stemplekarte.model.Tarif.Funktion.NEWSLETTER);
        // Mails aus (Admin): hier abweisen, bevor etwas in die Warteschlange geht.
        com.example.stemplekarte.service.TarifPruefung.pruefeMails(shop);

        // Test-Versand geht NUR an die eigene Shop-E-Mail, wird NICHT im
        // Verlauf gespeichert und zählt nicht als echter Kunden-Versand.
        // Die Abmelde-/Lösch-Links zeigen auf Beispielwerte, damit die Mail
        // exakt wie eine echte aussieht (Buttons sind im Test nicht aktiv).
        String unsubscribeUrl = baseUrl + "/mail/unsubscribe?cc=TEST&t=TEST";
        String deleteUrl = baseUrl + "/mail/delete-request?c=TEST&s=" + shop.getId();

        // Eine einzige Mail — die kann direkt gesendet werden, und der Laden
        // erfaehrt sofort, ob sie rausging. Genau dafuer ist der Test da.
        // Der Stempelstand zeigt Beispielwerte: der Laden selbst hat keine
        // Karte bei sich, echte Kunden sehen hier ihren eigenen Stand.
        boolean ok = emailService.sendNewsletterMail(
                shop,                          // Branding (Logo + Farben)
                shop.getEmail(),               // Reply-To
                inhaltAus(req, "[TEST] " + req.subject()),
                new EmailService.NewsletterEmpfaenger(
                        shop.getEmail(), 7, 10, null, unsubscribeUrl, deleteUrl)
        );

        return Map.of("sentTo", shop.getEmail(), "ok", ok);
    }

    @Operation(summary = "Newsletter an alle Kunden mit Einwilligung versenden")
    @PostMapping("/newsletter")
    public Map<String, Object> sendNewsletter(@Valid @org.springframework.web.bind.annotation.RequestBody
                                              NewsletterRequest req,
                                              Authentication auth) {
        Shop shop = currentShop(auth);
        com.example.stemplekarte.service.TarifPruefung.pruefe(shop,
                com.example.stemplekarte.model.Tarif.Funktion.NEWSLETTER);
        // Mails aus (Admin): hier abweisen, bevor etwas in die Warteschlange geht.
        com.example.stemplekarte.service.TarifPruefung.pruefeMails(shop);

        int alle = newsletterService.empfaenger(shop).size();
        // Double-Opt-In: nur an bestätigte E-Mails senden (gesetzlich Pflicht)
        List<NewsletterService.Empfaenger> empfaenger = newsletterService.bestaetigteEmpfaenger(shop);
        int skipped = alle - empfaenger.size();

        // Verlaufs-Eintrag zuerst anlegen (auch bei 0 Empfängern — dann sieht
        // der Laden trotzdem, dass/was er versendet hat), dann im Hintergrund
        // senden. Synchron zu senden wuerde bei mehreren hundert Empfaengern
        // in den Gateway-Timeout laufen.
        EmailService.NewsletterInhalt inhalt = inhaltAus(req, req.subject());

        SentNewsletter eintrag = sentNewsletterRepo.save(
                SentNewsletter.starte(shop, req.subject(), req.headline(), req.body(),
                        req.imageUrls(), req.buttonText(), inhalt.knopfUrl()));

        newsletterService.versendeImHintergrund(eintrag.getId(), shop, empfaenger, inhalt);

        // "queued", nicht "sent": zum Zeitpunkt der Antwort ist noch keine
        // Mail draussen. Das echte Ergebnis steht danach im Verlauf.
        return Map.of("queued", empfaenger.size(),
                "skippedUnconfirmed", skipped,
                "newsletterId", eintrag.getId());
    }

    // Ein Eintrag im Newsletter-Verlauf. recipientCount = tatsaechlich
    // zugestellte Mails, status = RUNNING solange der Versand laeuft.
    public record NewsletterHistoryItem(String id, String subject, String headline, String body,
                                        List<String> imageUrls, String buttonText, String buttonUrl,
                                        int recipientCount,
                                        int failedCount, String status, String failedSample,
                                        String sentAt) {}

    @Operation(summary = "Newsletter-Verlauf (seitenweise, neueste zuerst)")
    @GetMapping("/newsletter/history")
    public Map<String, Object> newsletterHistory(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "5") int size,
            Authentication auth) {
        Shop shop = currentShop(auth);
        Page<SentNewsletter> result = sentNewsletterRepo
                .findByShopOrderBySentAtDesc(shop, PageRequest.of(page, size));

        List<NewsletterHistoryItem> items = result.getContent().stream()
                .map(n -> new NewsletterHistoryItem(
                        n.getId(), n.getSubject(), n.getHeadline(), n.getBody(),
                        n.getImageUrls(), n.getButtonText(), n.getButtonUrl(),
                        n.getRecipientCount(),
                        n.getFailedCount(), n.getStatus(), n.getFailedSample(),
                        n.getSentAt().toString()))
                .toList();

        Map<String, Object> map = new HashMap<>();
        map.put("items", items);
        map.put("page", result.getNumber());
        map.put("totalPages", result.getTotalPages());
        map.put("totalItems", result.getTotalElements());
        return map;
    }

    @Operation(summary = "Bild für Newsletter hochladen")
    @PostMapping("/newsletter/image")
    public Map<String, String> uploadNewsletterImage(@org.springframework.web.bind.annotation.RequestBody
                                                     ImageUploadRequest req,
                                                     Authentication auth) {
        Shop shop = currentShop(auth);
        // Eindeutige public_id pro Upload (Shop + Zeitstempel), damit sich
        // mehrere Newsletter-Bilder nicht gegenseitig überschreiben.
        String publicId = "newsletter-" + shop.getId() + "-" + System.currentTimeMillis();
        String url = cloudinaryService.upload(req.base64(), publicId, CloudinaryService.ImageType.NEWSLETTER);
        return Map.of("url", url);
    }
}