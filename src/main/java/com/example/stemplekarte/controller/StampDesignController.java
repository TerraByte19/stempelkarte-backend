package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.wallet.CloudinaryService;
import com.example.stemplekarte.wallet.GoogleWalletService;
import com.example.stemplekarte.wallet.KartenPaesseAuffrischer;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.Map;

@Tag(name = "Design", description = "Karten-Design pro Karte")
@RestController
@RequestMapping("/api/shop")
public class StampDesignController {

    private final ShopRepository shopRepo;
    private final CardService cardService;
    private final CloudinaryService cloudinary;
    private final GoogleWalletService googleWalletService;
    private final KartenPaesseAuffrischer paesseAuffrischer;

    public StampDesignController(ShopRepository shopRepo, CardService cardService,
                                 CloudinaryService cloudinary,
                                 GoogleWalletService googleWalletService,
                                 KartenPaesseAuffrischer paesseAuffrischer) {
        this.shopRepo = shopRepo;
        this.cardService = cardService;
        this.cloudinary = cloudinary;
        this.googleWalletService = googleWalletService;
        this.paesseAuffrischer = paesseAuffrischer;
    }

    // Optional, damit Tests den Controller ohne diesen Teil bauen koennen.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.OriginalBilder originalBilder;

    /** Nach dem Speichern: das vorige Original loeschen, wenn es keiner mehr braucht. */
    private void altesOriginalWeg(Shop shop, String frueher) {
        if (originalBilder != null) originalBilder.aufraeumen(shop, frueher);
    }

    private Shop currentShop(Authentication auth) {
        return ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();
    }

    public record DesignRequest(
            String walletStyle, String stampIconType, String stampPreset,
            String stampColor, String emptyStampStyle,
            String colorBackground, String colorForeground, String colorLabel,
            String stripImageUrl,
            // Name neben dem Logo im Apple-Pass. null = unveraendert (aelteres
            // Panel schickt das Feld nicht), leer = zurueck zum Ladennamen.
            String walletName
    ) {}

    // originalBase64 (optional): unbeschnittenes Bild fuers spaetere
    // erneute Zuschneiden. originalUrl (optional): Adresse des gespeicherten
    // Originals, aus dem neu zugeschnitten wurde - dann bleibt es stehen.
    public record ImageUploadRequest(String base64, String extension, String originalBase64,
                                     String originalUrl) {}

    /** Original zum neuen Bild; null = keines, dann faellt auch das alte weg. */
    private String original(ImageUploadRequest req, String bisher, String publicId) {
        return BildOriginal.zumNeuenBild(cloudinary, req.originalBase64(), req.originalUrl(),
                bisher, publicId);
    }

    // ── Design einer Karte abrufen ────────────────────────────────────────
    @GetMapping("/cards/{cardId}/design")
    public Map<String, Object> getCardDesign(@PathVariable String cardId, Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.getByIdAndShop(cardId, shop);
        return toMap(card);
    }

    // ── Komplettes Design einer Karte speichern ───────────────────────────
    @PutMapping("/cards/{cardId}/design")
    public Map<String, Object> updateCardDesign(@PathVariable String cardId,
                                                @RequestBody DesignRequest req,
                                                Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.getByIdAndShop(cardId, shop);
        // Zuerst pruefen: ist der Name zu lang, bleibt die Karte unberuehrt (400).
        if (req.walletName() != null) Card.sauberWalletName(req.walletName());
        card.updateDesign(req.walletStyle(), req.stampIconType(), req.stampPreset(),
                req.stampColor(), req.emptyStampStyle());
        card.updateColors(req.colorBackground(), req.colorForeground(), req.colorLabel());
        // Leerer String entfernt das Bild, null laesst es unberuehrt.
        if (req.stripImageUrl() != null) {
            com.example.stemplekarte.service.BildUrl.pruefe(req.stripImageUrl(), "stripImageUrl");
            card.setStripImageUrl(req.stripImageUrl().isBlank() ? null : req.stripImageUrl());
        }
        boolean walletNameNeu = req.walletName() != null && card.updateWalletName(req.walletName());
        cardService.save(card);
        // Der Name steht oben im Apple-Pass. Direkt nach dem save (committet)
        // und vor Google: updatedAt aller Kundenkarten sofort anheben, der
        // Push folgt verzoegert. Nur bei echter Aenderung - jeder Push zaehlt
        // gegen Apples Tageslimit. Wirft Google, ist Apple schon erledigt.
        if (walletNameNeu) paesseAuffrischer.auffrischen(card);
        // Google Wallet Class neu schreiben → Farb-/Design-Änderung kommt bei gespeicherten Karten an
        googleWalletService.refreshClassForCard(card);
        return toMap(card);
    }

    public record CardInfoRequest(String name, String rewardText, Integer rewardThreshold) {}

    // Dieselbe Grenze wie das Namensfeld beim Anlegen im Panel. Google
    // Wallet zeigt den Namen gross als Titel, laengere Namen werden auf
    // kleinen Android-Bildschirmen abgeschnitten.
    static final int MAX_NAME = 18;

    // ── Name, Karten-Text (Belohnung) und Stempelzahl einer bestehenden ───
    // Karte aendern. Die Stempelzahl wirkt sofort auf bestehende
    // Kundenkarten: hochsetzen heisst, volle Karten sind nicht mehr voll;
    // runtersetzen heisst, wer schon drueber liegt, loest beim naechsten
    // Scan ein.
    @PutMapping("/cards/{cardId}/info")
    public Map<String, Object> updateCardInfo(@PathVariable String cardId,
                                              @RequestBody CardInfoRequest req,
                                              Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.getByIdAndShop(cardId, shop);
        // Leer heisst "nicht aendern", wie beim Belohnungstext - eine Karte
        // ohne Namen stuende in Google Wallet ohne Titel da.
        if (req.name() != null && !req.name().isBlank()) {
            String name = req.name().trim();
            if (name.length() > MAX_NAME) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Kartenname darf hoechstens " + MAX_NAME + " Zeichen haben");
            }
            card.setName(name);
        }
        if (req.rewardText() != null && !req.rewardText().isBlank()) {
            card.setRewardText(req.rewardText().trim());
        }
        if (req.rewardThreshold() != null) {
            int t = req.rewardThreshold();
            if (t < 1 || t > 100) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Stempelzahl muss zwischen 1 und 100 liegen");
            }
            card.setRewardThreshold(t);
        }
        cardService.save(card);
        // Der Name ist der programName der Google-Wallet-Class -> neu
        // schreiben, dann zeigen auch schon gespeicherte Android-Karten den
        // neuen Namen. Apple aktualisiert beim naechsten Pass-Abruf
        // (latestPass baut aus dem aktuellen Stand); dort steht der Name nur
        // in der description, sichtbar ist oben der Ladenname.
        googleWalletService.refreshClassForCard(card);
        // "name" in der Antwort zeigt dem Panel, dass der Server das Feld
        // kennt - ein aelterer Server ignoriert es stillschweigend.
        return Map.of(
                "name", card.getName(),
                "rewardText", card.getRewardText(),
                "rewardThreshold", card.getRewardThreshold());
    }

    // ── Logo für eine Karte hochladen ─────────────────────────────────────
    @PostMapping("/cards/{cardId}/logo")
    public Map<String, String> uploadCardLogo(@PathVariable String cardId,
                                              @RequestBody ImageUploadRequest req,
                                              Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.getByIdAndShop(cardId, shop);
        String url = cloudinary.upload(req.base64(), "logo-" + card.getId(),
                CloudinaryService.ImageType.LOGO);
        card.setLogoUrl(url);
        Map<String, String> out = new HashMap<>();
        out.put("logoUrl", url);
        String origAlt = card.getLogoOriginalUrl();
        String orig = original(req, origAlt, "logo-orig-" + card.getId());
        card.setLogoOriginalUrl(orig);
        out.put("logoOriginalUrl", orig != null ? orig : "");
        cardService.save(card);
        altesOriginalWeg(shop, origAlt);
        googleWalletService.refreshClassForCard(card);
        return out;
    }

    // ── Hero/Banner für eine Karte hochladen ──────────────────────────────
    @PostMapping("/cards/{cardId}/hero")
    public Map<String, String> uploadCardHero(@PathVariable String cardId,
                                              @RequestBody ImageUploadRequest req,
                                              Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.getByIdAndShop(cardId, shop);
        String url = cloudinary.upload(req.base64(), "hero-" + card.getId(),
                CloudinaryService.ImageType.HERO);
        card.setHeroImageUrl(url);
        Map<String, String> out = new HashMap<>();
        out.put("heroImageUrl", url);
        String origAlt = card.getHeroOriginalUrl();
        String orig = original(req, origAlt, "hero-orig-" + card.getId());
        card.setHeroOriginalUrl(orig);
        out.put("heroOriginalUrl", orig != null ? orig : "");
        cardService.save(card);
        altesOriginalWeg(shop, origAlt);
        googleWalletService.refreshClassForCard(card);
        return out;
    }

    // ── Streifenbild für eine Karte hochladen ─────────────────────────────
    @PostMapping("/cards/{cardId}/strip")
    public Map<String, String> uploadCardStrip(@PathVariable String cardId,
                                               @RequestBody ImageUploadRequest req,
                                               Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.getByIdAndShop(cardId, shop);
        String url = cloudinary.upload(req.base64(), "strip-" + card.getId(),
                CloudinaryService.ImageType.STRIP);
        card.setStripImageUrl(url);
        Map<String, String> out = new HashMap<>();
        out.put("stripImageUrl", url);
        String origAlt = card.getStripOriginalUrl();
        String orig = original(req, origAlt, "strip-orig-" + card.getId());
        card.setStripOriginalUrl(orig);
        out.put("stripOriginalUrl", orig != null ? orig : "");
        cardService.save(card);
        altesOriginalWeg(shop, origAlt);
        // Nur der Apple-Streifen, Google zeigt weiter das Banner.
        return out;
    }

    // ── Willkommensbild (gesperrte Karte) hochladen ───────────────────────
    // Speichert NICHT an der Karte: das passiert mit dem Speichern-Knopf
    // ueber PUT /willkommen, erst dann werden die gesperrten Paesse
    // aufgefrischt. Eigene Public-ID pro Upload, damit ein verworfener Upload
    // das gespeicherte Bild nicht ueberschreibt.
    @PostMapping("/cards/{cardId}/welcome-image")
    public Map<String, String> uploadWelcomeImage(@PathVariable String cardId,
                                                  @RequestBody ImageUploadRequest req,
                                                  Authentication auth) {
        Card card = cardService.getByIdAndShop(cardId, currentShop(auth));
        String url = cloudinary.upload(req.base64(),
                "welcome-" + card.getId() + "-" + System.currentTimeMillis(),
                CloudinaryService.ImageType.STRIP);
        return Map.of("welcomeImageUrl", url);
    }

    // ── Stempel-Icon für eine Karte hochladen ─────────────────────────────
    @PostMapping("/cards/{cardId}/stamp-icon")
    public Map<String, String> uploadCardStampIcon(@PathVariable String cardId,
                                                   @RequestBody ImageUploadRequest req,
                                                   Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.getByIdAndShop(cardId, shop);
        String url = cloudinary.upload(req.base64(), "stamp-" + card.getId(),
                CloudinaryService.ImageType.STAMP);
        card.setStampIconUrl(url);
        Map<String, String> out = new HashMap<>();
        out.put("stampIconUrl", url);
        String origAlt = card.getStampIconOriginalUrl();
        String orig = original(req, origAlt, "stamp-orig-" + card.getId());
        card.setStampIconOriginalUrl(orig);
        out.put("stampIconOriginalUrl", orig != null ? orig : "");
        cardService.save(card);
        altesOriginalWeg(shop, origAlt);
        // Stempel-Icon betrifft nur Apple-Strip, kein Google-Class-Refresh nötig
        return out;
    }

    // ── Weiteres Stempel-Bild anhaengen ───────────────────────────────────
    // Die Bilder wechseln sich im Raster der Reihe nach ab (Feld 1 = Bild 1,
    // Feld 2 = Bild 2, ..., danach von vorn). Eigene Public-ID je Upload,
    // damit kein Bild ein anderes ueberschreibt.
    @PostMapping("/cards/{cardId}/stamp-icons")
    public Map<String, Object> addCardStampIcon(@PathVariable String cardId,
                                                @RequestBody ImageUploadRequest req,
                                                Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.getByIdAndShop(cardId, shop);
        java.util.List<String> liste = new java.util.ArrayList<>(card.getStampIconListe());
        // Vor dem Hochladen pruefen - sonst liegt das Bild schon bei
        // Cloudinary, obwohl es abgelehnt wird.
        if (liste.size() >= Card.MAX_STEMPEL_BILDER) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Hoechstens " + Card.MAX_STEMPEL_BILDER + " Stempel-Bilder");
        }
        String url = cloudinary.upload(req.base64(),
                "stamp-" + card.getId() + "-" + System.currentTimeMillis(),
                CloudinaryService.ImageType.STAMP);
        liste.add(url);
        String origAlt = card.getStampIconOriginalUrl();
        card.setStampIconListe(liste);
        cardService.save(card);
        altesOriginalWeg(shop, origAlt);
        // Wie beim einzelnen Stempel-Bild: nur Apple-Streifen, Google unberuehrt.
        return stempelBilder(card);
    }

    public record StampIconsRequest(java.util.List<String> urls) {}

    // ── Reihenfolge aendern oder Bilder entfernen ─────────────────────────
    // Nimmt nur Adressen an, die schon an dieser Karte haengen. Neue Bilder
    // kommen ausschliesslich ueber den Upload - so kann hier niemand eine
    // fremde Adresse unterschieben, die der Server spaeter abruft.
    @PutMapping("/cards/{cardId}/stamp-icons")
    public Map<String, Object> setCardStampIcons(@PathVariable String cardId,
                                                 @RequestBody StampIconsRequest req,
                                                 Authentication auth) {
        Shop shop = currentShop(auth);
        Card card = cardService.getByIdAndShop(cardId, shop);
        if (req == null || req.urls() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "urls fehlt");
        }
        java.util.List<String> vorhanden = card.getStampIconListe();
        java.util.Set<String> gesehen = new java.util.HashSet<>();
        for (String url : req.urls()) {
            if (url == null || !vorhanden.contains(url) || !gesehen.add(url)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Unbekanntes oder doppeltes Stempel-Bild");
            }
        }
        // Wechselt das erste Bild, verwirft die Karte das Original dazu.
        String origAlt = card.getStampIconOriginalUrl();
        card.setStampIconListe(req.urls());
        cardService.save(card);
        altesOriginalWeg(shop, origAlt);
        return stempelBilder(card);
    }

    private Map<String, Object> stempelBilder(Card card) {
        Map<String, Object> out = new HashMap<>();
        out.put("stampIconUrls", card.getStampIconListe());
        out.put("stampIconUrl", card.getStampIconUrl() != null ? card.getStampIconUrl() : "");
        out.put("stampIconOriginalUrl",
                card.getStampIconOriginalUrl() != null ? card.getStampIconOriginalUrl() : "");
        return out;
    }

    // ── Alte Shop-weite Endpoints (Rückwärtskompatibilität) ────────────────
    @GetMapping("/design")
    public Map<String, Object> getShopDesign(Authentication auth) {
        Shop shop = currentShop(auth);
        Map<String, Object> map = new HashMap<>();
        map.put("walletStyle", shop.getWalletStyle() != null ? shop.getWalletStyle() : "number");
        map.put("stampIconType", shop.getStampIconType() != null ? shop.getStampIconType() : "preset");
        map.put("stampPreset", shop.getStampPreset() != null ? shop.getStampPreset() : "coffee");
        map.put("stampColor", shop.getStampColor() != null ? shop.getStampColor() : "#6F4E37");
        map.put("emptyStampStyle", shop.getEmptyStampStyle() != null ? shop.getEmptyStampStyle() : "number");
        map.put("stampIconUrl", shop.getStampIconUrl() != null ? shop.getStampIconUrl() : "");
        map.put("stampIconOriginalUrl", shop.getStampIconOriginalUrl() != null ? shop.getStampIconOriginalUrl() : "");
        return map;
    }

    @PutMapping("/design")
    public Map<String, Object> updateShopDesign(@RequestBody DesignRequest req, Authentication auth) {
        Shop shop = currentShop(auth);
        shop.updateDesign(req.walletStyle(), req.stampIconType(), req.stampPreset(),
                req.stampColor(), req.emptyStampStyle());
        shopRepo.save(shop);
        return getShopDesign(auth);
    }

    @PostMapping("/stamp-icon")
    public Map<String, String> uploadShopStampIcon(@RequestBody ImageUploadRequest req,
                                                   Authentication auth) {
        Shop shop = currentShop(auth);
        String url = cloudinary.upload(req.base64(), "stamp-" + shop.getId(),
                CloudinaryService.ImageType.STAMP);
        shop.setStampIconUrl(url);
        Map<String, String> out = new HashMap<>();
        out.put("stampIconUrl", url);
        String origAlt = shop.getStampIconOriginalUrl();
        String orig = original(req, origAlt, "stamp-orig-" + shop.getId());
        shop.setStampIconOriginalUrl(orig);
        out.put("stampIconOriginalUrl", orig != null ? orig : "");
        shopRepo.save(shop);
        altesOriginalWeg(shop, origAlt);
        return out;
    }

    private Map<String, Object> toMap(Card card) {
        Map<String, Object> map = new HashMap<>();
        map.put("walletStyle", card.getWalletStyle());
        map.put("stampIconType", card.getStampIconType());
        map.put("stampPreset", card.getStampPreset());
        map.put("stampColor", card.getStampColor());
        map.put("emptyStampStyle", card.getEmptyStampStyle());
        map.put("stampIconUrl", card.getStampIconUrl() != null ? card.getStampIconUrl() : "");
        map.put("stampIconUrls", card.getStampIconListe());
        map.put("colorBackground", card.getColorBackground());
        map.put("colorForeground", card.getColorForeground());
        map.put("colorLabel", card.getColorLabel());
        map.put("logoUrl", card.getLogoUrl() != null ? card.getLogoUrl() : "");
        map.put("heroImageUrl", card.getHeroImageUrl() != null ? card.getHeroImageUrl() : "");
        map.put("logoOriginalUrl", card.getLogoOriginalUrl() != null ? card.getLogoOriginalUrl() : "");
        map.put("heroOriginalUrl", card.getHeroOriginalUrl() != null ? card.getHeroOriginalUrl() : "");
        map.put("stampIconOriginalUrl", card.getStampIconOriginalUrl() != null ? card.getStampIconOriginalUrl() : "");
        map.put("stripImageUrl", card.getStripImageUrl() != null ? card.getStripImageUrl() : "");
        map.put("stripOriginalUrl", card.getStripOriginalUrl() != null ? card.getStripOriginalUrl() : "");
        map.put("walletName", card.getWalletName() != null ? card.getWalletName() : "");
        return map;
    }
}