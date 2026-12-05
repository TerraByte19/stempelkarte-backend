package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.ShopService;
import com.example.stemplekarte.service.StatsService;
import com.example.stemplekarte.wallet.GoogleWalletSetup;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// KEIN @CrossOrigin hier — CORS läuft global über SecurityConfig
@Tag(name = "Admin", description = "Admin-Endpoints")
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private static final Logger log = LoggerFactory.getLogger(AdminController.class);

    private final GoogleWalletSetup googleWalletSetup;
    private final ShopRepository shopRepo;
    private final CardRepository cardRepo;
    private final CustomerCardRepository customerCardRepo;
    private final StaffTokenRepository staffTokenRepo;
    private final AppleDeviceRepository appleDeviceRepo;
    private final JwtService jwtService;
    private final ShopService shopService;
    private final StatsService statsService;
    private final PasswordEncoder passwordEncoder;
    private final com.example.stemplekarte.repository.GeoVorfallRepository geoVorfaelle;
    private final com.example.stemplekarte.repository.KontaktanfrageRepository kontaktanfragen;
    private final com.example.stemplekarte.repository.KampagneRepository kampagnen;
    private final com.example.stemplekarte.repository.KampagneEmpfaengerRepository kampagneEmpfaenger;
    private final com.example.stemplekarte.repository.SentNewsletterRepository sentNewsletters;
    private final com.example.stemplekarte.repository.RewardRepository rewards;
    private final com.example.stemplekarte.repository.ShopOrtRepository shopOrte;
    private final com.example.stemplekarte.repository.RueckmeldungRepository rueckmeldungen;
    private final com.example.stemplekarte.repository.AutoNachrichtRepository autoNachrichten;
    private final com.example.stemplekarte.repository.ApiKeyRepository apiKeys;
    private final com.example.stemplekarte.repository.WebhookEreignisRepository webhookEreignisse;
    private final com.example.stemplekarte.repository.AutomationRepository automationen;
    private final com.example.stemplekarte.repository.FilialZugangRepository filialZugaenge;
    private final com.example.stemplekarte.repository.KorrekturLogRepository korrekturLogs;
    // NFC-Karten der Filialen. Optional, damit bestehende Tests den Controller weiter bauen koennen.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.repository.NfcTagRepository nfcTags;
    // Zahlung ueber Stripe. Optional aus demselben Grund.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.ZahlungService zahlung;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.transaction.support.TransactionTemplate tx;

    @Value("${stempelkarte.admin-secret:admin-geheim-nur-lokal}")
    private String adminSecret;

    private final ConcurrentHashMap<String, long[]> rateLimitMap = new ConcurrentHashMap<>();
    private static final int MAX_ATTEMPTS = 5;
    private static final long BLOCK_DURATION_MS = 15 * 60 * 1000L;

    public AdminController(GoogleWalletSetup googleWalletSetup,
                           ShopRepository shopRepo,
                           CardRepository cardRepo,
                           CustomerCardRepository customerCardRepo,
                           StaffTokenRepository staffTokenRepo,
                           AppleDeviceRepository appleDeviceRepo,
                           JwtService jwtService,
                           ShopService shopService,
                           StatsService statsService,
                           PasswordEncoder passwordEncoder,
                           com.example.stemplekarte.repository.GeoVorfallRepository geoVorfaelle,
                           com.example.stemplekarte.repository.KontaktanfrageRepository kontaktanfragen,
                           com.example.stemplekarte.repository.KampagneRepository kampagnen,
                           com.example.stemplekarte.repository.KampagneEmpfaengerRepository kampagneEmpfaenger,
                           com.example.stemplekarte.repository.SentNewsletterRepository sentNewsletters,
                           com.example.stemplekarte.repository.RewardRepository rewards,
                           com.example.stemplekarte.repository.ShopOrtRepository shopOrte,
                           com.example.stemplekarte.repository.RueckmeldungRepository rueckmeldungen,
                           com.example.stemplekarte.repository.AutoNachrichtRepository autoNachrichten,
                           com.example.stemplekarte.repository.ApiKeyRepository apiKeys,
                           com.example.stemplekarte.repository.WebhookEreignisRepository webhookEreignisse,
                           com.example.stemplekarte.repository.AutomationRepository automationen,
                           com.example.stemplekarte.repository.FilialZugangRepository filialZugaenge,
                           com.example.stemplekarte.repository.KorrekturLogRepository korrekturLogs) {
        this.korrekturLogs = korrekturLogs;
        this.automationen = automationen;
        this.filialZugaenge = filialZugaenge;
        this.shopOrte = shopOrte;
        this.rueckmeldungen = rueckmeldungen;
        this.autoNachrichten = autoNachrichten;
        this.apiKeys = apiKeys;
        this.webhookEreignisse = webhookEreignisse;
        this.kampagnen = kampagnen;
        this.kampagneEmpfaenger = kampagneEmpfaenger;
        this.sentNewsletters = sentNewsletters;
        this.rewards = rewards;
        this.googleWalletSetup = googleWalletSetup;
        this.shopRepo = shopRepo;
        this.cardRepo = cardRepo;
        this.customerCardRepo = customerCardRepo;
        this.staffTokenRepo = staffTokenRepo;
        this.appleDeviceRepo = appleDeviceRepo;
        this.jwtService = jwtService;
        this.shopService = shopService;
        this.statsService = statsService;
        this.passwordEncoder = passwordEncoder;
        this.geoVorfaelle = geoVorfaelle;
        this.kontaktanfragen = kontaktanfragen;
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, String>> login(
            @RequestBody Map<String, String> body,
            @RequestHeader(value = "X-Forwarded-For", required = false) String forwardedFor,
            @RequestHeader(value = "X-Real-IP", required = false) String realIp) {

        String ip = resolveIp(forwardedFor, realIp);
        String password = body.get("password");
        long now = System.currentTimeMillis();

        long[] data = rateLimitMap.get(ip);

        if (data != null && (now - data[1]) >= BLOCK_DURATION_MS) {
            rateLimitMap.remove(ip);
            data = null;
        }

        if (data != null && data[0] >= MAX_ATTEMPTS) {
            long remainingMin = (BLOCK_DURATION_MS - (now - data[1])) / 60000 + 1;
            return ResponseEntity.status(429).body(
                    Map.of("error", "Zu viele Versuche. Warte " + remainingMin + " Minuten.")
            );
        }

        if (password == null || !adminSecret.equals(password)) {
            if (data == null) {
                rateLimitMap.put(ip, new long[]{1L, now});
            } else {
                data[0]++;
            }
            long attempts = (data == null) ? 1 : data[0];
            long remaining = Math.max(0, MAX_ATTEMPTS - attempts);
            return ResponseEntity.status(401).body(
                    Map.of("error", "Falsches Passwort. Noch " + remaining + " Versuche.")
            );
        }

        rateLimitMap.remove(ip);
        String token = jwtService.generateAdminToken();
        return ResponseEntity.ok(Map.of("token", token));
    }

    private String resolveIp(String forwardedFor, String realIp) {
        if (forwardedFor != null && !forwardedFor.isBlank()) {
            return forwardedFor.split(",")[0].trim();
        }
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return "unknown";
    }

    @PostMapping("/setup-google-wallet")
    public ResponseEntity<String> setupGoogleWallet() {
        try {
            String result = googleWalletSetup.createLoyaltyClass();
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            return ResponseEntity.status(500).body("Fehler: " + e.getMessage());
        }
    }

    @GetMapping("/shops")
    public ResponseEntity<List<Map<String, Object>>> getAllShops() {
        java.time.LocalDate heute = com.example.stemplekarte.service.AboService.heute();
        List<Map<String, Object>> result = shopRepo.findAllByOrderBySortOrderAscNameAsc().stream().map(shop -> {
            int cardCount = cardRepo.findByShopAndActiveTrue(shop).size();
            // Personen, nicht customer_card-Zeilen (bei Mehrfachkarten sonst doppelt).
            long customerCount = customerCardRepo.countDistinctCustomersByShop(shop);
            Map<String, Object> map = new HashMap<>();
            map.put("id", shop.getId());
            map.put("name", shop.getName());
            map.put("email", shop.getEmail());
            map.put("active", shop.isActive());
            map.put("cardCount", cardCount);
            map.put("customerCount", customerCount);
            map.put("maxTokens", shop.getMaxTokens());
            map.put("language", shop.getLanguageOrDefault());
            map.put("geoBefreit", shop.isGeoBefreit());
            map.put("standortGesetzt",
                    com.example.stemplekarte.service.StandortPflicht.hatStandort(shop));
            map.put("maxOrte", shop.getMaxOrte());
            map.put("mailsAus", shop.isMailsAus());
            map.put("maxTokensJeFiliale", shop.getMaxTokensJeFiliale());
            map.put("hauptIstFiliale", shop.isHauptIstFiliale());
            map.put("apiFreigeschaltet", shop.isApiFreigeschaltet());
            map.put("tarif", shop.getTarif().name());
            map.put("kundenGrenze", shop.getTarif().kundenGrenze());
            // Ein Tarif: ein Preis fuer alle, Filialen extra (service.Preis).
            com.example.stemplekarte.service.Preis.Ergebnis preis = com.example.stemplekarte.service.Preis.fuer(shop);
            map.put("karten", customerCardRepo.countByCard_Shop(shop));
            map.put("preisCent", preis.cent());
            map.put("preisArt", preis.art().name());
            map.put("festerPreisCent", shop.getFesterPreisCent());
            map.put("testBis", shop.getTestBis() != null ? shop.getTestBis().toString() : null);
            map.put("testTage", shop.testTageUebrig(java.time.Instant.now()));
            map.put("inSchonfrist", com.example.stemplekarte.service.TarifPruefung.inSchonfrist(shop, java.time.Instant.now()));
            map.put("schonfristTage", shop.schonfristTageUebrig(java.time.Instant.now()));
            map.put("demo", shop.isDemo());
            map.put("ordner", shop.getAdminOrdner());
            // Abo: bezahlt bis (nur Markierung, sperrt nichts).
            map.put("paidUntil", shop.getPaidUntil() != null ? shop.getPaidUntil().toString() : null);
            map.put("ueberfaelligTage", com.example.stemplekarte.service.AboService.ueberfaelligTage(shop, heute));
            // Zahlung per Lastschrift ueber Stripe.
            map.put("zahlungStatus", shop.zahlungStatus());
            map.put("zahlweise", shop.getZahlweise());
            map.put("stripeCustomerId", shop.getStripeCustomerId());
            map.put("naechsteAbbuchung", shop.getStripePeriodeBis() != null ? shop.getStripePeriodeBis().toString() : null);
            map.put("zahlungGekuendigt", shop.isStripeKuendigung());
            // Promo-Code aus dem Stripe-Dashboard, den der Laden eingegeben hat.
            map.put("promoCode", shop.getStripePromoCode());
            map.put("zahlungGesperrtAb", shop.getZahlungGesperrtAb() != null ? shop.getZahlungGesperrtAb().toString() : null);
            map.put("sperrGrund", com.example.stemplekarte.service.TarifPruefung.sperrGrund(shop));
            return map;
        }).toList();

        return ResponseEntity.ok(result);
    }

    public record ShopOrderRequest(List<String> shopIds) {}

    /**
     * Neue Reihenfolge der Laeden im Admin-Panel (Drag and Drop).
     *
     * Erwartet ALLE Laden-IDs in der gewuenschten Reihenfolge. Unbekannte IDs
     * werden ignoriert; Laeden, die in der Liste fehlen, rutschen ans Ende -
     * so bleibt die Liste auch dann heil, wenn im anderen Tab gerade ein
     * Laden angelegt oder geloescht wurde.
     */
    @PutMapping("/shops/order")
    public ResponseEntity<Map<String, Object>> updateShopOrder(@RequestBody ShopOrderRequest req) {
        if (req == null || req.shopIds() == null || req.shopIds().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Keine Reihenfolge uebergeben"));
        }

        Map<String, Shop> vorhanden = new HashMap<>();
        for (Shop s : shopRepo.findAll()) vorhanden.put(s.getId(), s);

        List<Shop> neu = new ArrayList<>();
        for (String id : req.shopIds()) {
            Shop s = vorhanden.remove(id);
            if (s != null) neu.add(s);
        }
        // Was nicht mitgeschickt wurde, haengt hinten dran statt zu verschwinden.
        neu.addAll(vorhanden.values());

        for (int i = 0; i < neu.size(); i++) neu.get(i).setSortOrder(i);
        shopRepo.saveAll(neu);

        return ResponseEntity.ok(Map.of("sorted", neu.size()));
    }

    /** Statistik EINES Ladens fuer die aufklappbare Zeile im Admin-Panel -
     *  dieselben Zahlen, die der Laden selbst unter /api/shop/stats/summary sieht. */
    @GetMapping("/shops/{shopId}/stats/summary")
    public ResponseEntity<Map<String, Object>> getShopStats(@PathVariable String shopId) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        return ResponseEntity.ok(statsService.summary(shop));
    }

    /** Tages-Detail (Stunden-Verteilung) fuer die aufgeklappte Statistik im
     *  Admin-Panel - Pendant zu /api/shop/stats/day, nur fuer beliebige Laeden. */
    @GetMapping("/shops/{shopId}/stats/day")
    public ResponseEntity<Map<String, Object>> getShopStatsDay(@PathVariable String shopId, @RequestParam String date) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        try {
            return ResponseEntity.ok(statsService.day(shop, java.time.LocalDate.parse(date)));
        } catch (java.time.format.DateTimeParseException e) {
            return ResponseEntity.status(400).body(Map.of("error", "Ungueltiges Datum (erwartet JJJJ-MM-TT)"));
        }
    }

    /**
     * Scans, die nicht am Laden passiert sind.
     *
     * <p>Absichtlich nur eine Liste und keine Sperre: der Ort kommt aus dem
     * Browser des Personals und ist nur so genau wie dessen Geraet. Wer hier
     * etwas sieht, schaut nach - der Stempel selbst ist durchgelaufen.
     */
    @GetMapping("/geo-vorfaelle")
    public ResponseEntity<List<Map<String, Object>>> getGeoVorfaelle(
            @RequestParam(required = false) String shopId) {
        var liste = (shopId == null || shopId.isBlank())
                ? geoVorfaelle.findTop100ByOrderByPassiertAmDesc()
                : geoVorfaelle.findTop100ByShopIdOrderByPassiertAmDesc(shopId);

        Map<String, String> namen = new java.util.HashMap<>();
        shopRepo.findAll().forEach(sh -> namen.put(sh.getId(), sh.getName()));

        List<Map<String, Object>> out = liste.stream().map(v -> {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("id", v.getId());
            m.put("shopId", v.getShopId());
            m.put("shopName", namen.getOrDefault(v.getShopId(), v.getShopId()));
            m.put("art", v.getArt().name());
            m.put("distanzMeter", v.getDistanzMeter());
            m.put("latitude", v.getLatitude());
            m.put("longitude", v.getLongitude());
            m.put("staffLabel", v.getStaffLabel());
            m.put("cardId", v.getCardId());
            m.put("customerId", v.getCustomerId());
            m.put("passiertAm", v.getPassiertAm().toString());
            return m;
        }).toList();

        return ResponseEntity.ok(out);
    }

    /** Anfragen aus dem Kontaktformular der Landing-Page, neueste zuerst. */
    @GetMapping("/kontaktanfragen")
    public ResponseEntity<List<Map<String, Object>>> getKontaktanfragen() {
        List<Map<String, Object>> out = kontaktanfragen.findTop200ByOrderByEingegangenAmDesc().stream().map(k -> {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("id", k.getId());
            m.put("name", k.getName());
            m.put("laden", k.getLaden());
            m.put("email", k.getEmail());
            m.put("nachricht", k.getNachricht());
            m.put("eingegangenAm", k.getEingegangenAm().toString());
            m.put("erledigt", k.isErledigt());
            return m;
        }).toList();
        return ResponseEntity.ok(out);
    }

    @PostMapping("/kontaktanfragen/{id}/erledigt")
    public ResponseEntity<?> toggleKontaktanfrageErledigt(@PathVariable String id) {
        return kontaktanfragen.findById(id).map(k -> {
            k.setErledigt(!k.isErledigt());
            kontaktanfragen.save(k);
            return ResponseEntity.ok(Map.of("erledigt", k.isErledigt()));
        }).orElse(ResponseEntity.notFound().build());
    }

    @DeleteMapping("/kontaktanfragen/{id}")
    public ResponseEntity<Void> deleteKontaktanfrage(@PathVariable String id) {
        if (!kontaktanfragen.existsById(id)) return ResponseEntity.notFound().build();
        kontaktanfragen.deleteById(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/stats")
    public ResponseEntity<Map<String, Object>> getGlobalStats() {
        List<Shop> allShops = shopRepo.findAll();

        int totalShops = allShops.size();
        int activeShops = 0;
        long totalCustomers = 0;
        long totalStamps = 0;     // je vergeben (Lebenszeit), nicht offener Stand
        long totalRewards = 0;    // Einloesungen
        int totalCards = 0;       // nur aktive Karten

        List<Map<String, Object>> perShop = new java.util.ArrayList<>();

        for (Shop shop : allShops) {
            if (shop.isActive()) activeShops++;
            int activeCards = cardRepo.findByShopAndActiveTrue(shop).size();
            totalCards += activeCards;

            long shopCustomers = customerCardRepo.countDistinctCustomersByShop(shop);
            long shopGranted = 0;   // stamps + rewards*threshold, ueber ALLE Karten
            long shopRewards = 0;
            for (Card card : cardRepo.findByShop(shop)) {
                int threshold = Math.max(1, card.getRewardThreshold());
                List<CustomerCard> ccs = customerCardRepo.findByCard(card);
                int stamps = ccs.stream().mapToInt(CustomerCard::getStamps).sum();
                int rewards = ccs.stream().mapToInt(CustomerCard::getTotalRewards).sum();
                shopGranted += (long) stamps + (long) rewards * threshold;
                shopRewards += rewards;
            }

            totalCustomers += shopCustomers;
            totalStamps += shopGranted;
            totalRewards += shopRewards;

            Map<String, Object> shopMap = new HashMap<>();
            shopMap.put("shopId", shop.getId());
            shopMap.put("shopName", shop.getName());
            shopMap.put("active", shop.isActive());
            shopMap.put("customerCount", shopCustomers);
            shopMap.put("totalStamps", shopGranted);
            shopMap.put("totalRewards", shopRewards);
            shopMap.put("cardCount", activeCards);
            perShop.add(shopMap);
        }

        // Nach Kundenzahl absteigend sortieren (aktivste Shops zuerst)
        perShop.sort((a, b) -> Long.compare(
                ((Number) b.get("customerCount")).longValue(),
                ((Number) a.get("customerCount")).longValue()));

        Map<String, Object> stats = new HashMap<>();
        stats.put("totalShops", totalShops);
        stats.put("activeShops", activeShops);
        stats.put("totalCustomers", totalCustomers);
        stats.put("totalStamps", totalStamps);
        stats.put("totalRewards", totalRewards);
        stats.put("totalCards", totalCards);
        stats.put("perShop", perShop);
        return ResponseEntity.ok(stats);
    }

    /** Laden sperren/entsperren. Das Frontend (Admin.jsx) schickt POST.
     *  Abgehaertet: kein Shop -> 404, sonst wird die tatsaechliche Fehlermeldung
     *  zurueckgegeben statt eines nackten 500. */
    @PostMapping("/shops/{shopId}/toggle")
    public ResponseEntity<Map<String, Object>> toggleShop(@PathVariable String shopId) {
        try {
            Shop shop = shopRepo.findById(shopId).orElse(null);
            if (shop == null) {
                return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
            }
            shop.setActive(!shop.isActive());
            shopRepo.save(shop);

            Map<String, Object> result = new HashMap<>();
            result.put("id", shop.getId());
            result.put("name", shop.getName());
            result.put("active", shop.isActive());
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            log.error("toggleShop({}) fehlgeschlagen: {}", shopId, e.toString(), e);
            return ResponseEntity.status(500).body(Map.of(
                    "error", "Sperren fehlgeschlagen",
                    "detail", String.valueOf(e.getMessage())));
        }
    }

    /**
     * Standort-Pflicht fuer einen Laden an/aus. Befreit heisst: kein Ladenort
     * noetig, keine Geo-Pruefung beim Scannen, der Scanner fragt nicht nach
     * dem Standort.
     */
    @PostMapping("/shops/{shopId}/geo-pflicht")
    public ResponseEntity<Map<String, Object>> toggleGeoPflicht(@PathVariable String shopId) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        shop.setGeoBefreit(!shop.isGeoBefreit());
        shopRepo.save(shop);
        log.info("[ADMIN] Standort-Pflicht laden={} befreit={}", shop.getId(), shop.isGeoBefreit());
        return ResponseEntity.ok(Map.of("id", shop.getId(), "geoBefreit", shop.isGeoBefreit()));
    }

    public record MaxOrteRequest(int max) {}

    /**
     * Wie viele weitere Orte (Naehe-Erinnerung, Geo-Pruefung) ein Laden
     * anlegen darf - je nach Tarif. 0 = Funktion aus, hoechstens 9 (Apple
     * nimmt zehn Orte pro Pass, einer ist der Hauptort).
     */
    @PostMapping("/shops/{shopId}/max-orte")
    public ResponseEntity<Map<String, Object>> setMaxOrte(@PathVariable String shopId,
                                                          @RequestBody MaxOrteRequest req) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        if (req.max() < 0 || req.max() > com.example.stemplekarte.service.OrteService.MAX_WEITERE) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "Erlaubt sind 0 bis " + com.example.stemplekarte.service.OrteService.MAX_WEITERE));
        }
        shop.setMaxOrte(req.max());
        shopRepo.save(shop);
        log.info("[ADMIN] Weitere Orte laden={} max={}", shop.getId(), req.max());
        Map<String, Object> out = new HashMap<>();
        out.put("id", shop.getId());
        out.put("maxOrte", shop.getMaxOrte());
        // Zahlt der Laden per Stripe, zieht die Anzahl im Abo mit.
        String hinweis = zahlung != null ? zahlung.filialenNachziehen(shop) : null;
        if (hinweis != null) out.put("stripeHinweis", hinweis);
        return ResponseEntity.ok(out);
    }

    public record ApiRequest(boolean freigeschaltet) {}

    /** Schnittstelle (API-Schluessel, Webhooks) je Laden freischalten - Tarif. */
    @PostMapping("/shops/{shopId}/api")
    public ResponseEntity<Map<String, Object>> setApi(@PathVariable String shopId, @RequestBody ApiRequest req) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        shop.setApiFreigeschaltet(req.freigeschaltet());
        shopRepo.save(shop);
        log.info("[ADMIN] Schnittstelle laden={} frei={}", shop.getId(), req.freigeschaltet());
        return ResponseEntity.ok(Map.of("id", shop.getId(), "apiFreigeschaltet", shop.isApiFreigeschaltet()));
    }

    public record MailsRequest(boolean aus) {}

    /**
     * Newsletter je Laden aus- und einschalten. Aus = der Laden kann keinen
     * Newsletter senden, im Dashboard ist der Block weg. Alle anderen Mails
     * (Bestaetigung der Anmeldung, Loeschung, Testphase) laufen normal, und
     * an der Anmeldung der Kunden aendert sich nichts. Das Feld heisst aus
     * der ersten Fassung noch mailsAus.
     */
    @PostMapping("/shops/{shopId}/mails")
    public ResponseEntity<Map<String, Object>> setMails(@PathVariable String shopId,
                                                        @RequestBody MailsRequest req) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        shop.setMailsAus(req.aus());
        shopRepo.save(shop);
        log.info("[ADMIN] Mails laden={} aus={}", shop.getId(), shop.isMailsAus());
        return ResponseEntity.ok(Map.of("id", shop.getId(), "mailsAus", shop.isMailsAus()));
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.ScannerMessungService scannerMessungen;

    /** Stille Scanner-Messung: je Geraetetyp und Herausforderer, letzte 60 Tage. */
    @GetMapping("/scanner-messung")
    public List<com.example.stemplekarte.service.ScannerMessungService.Zeile> scannerMessung() {
        if (scannerMessungen == null) return List.of();
        return scannerMessungen.zusammenfassung(java.time.Instant.now());
    }

    /** Hochformat gegen Querformat je Laden und Geraet, letzte 60 Tage. */
    @GetMapping("/scanner-lage")
    public List<Map<String, Object>> scannerLage() {
        if (scannerMessungen == null) return List.of();
        Map<String, String> namen = new HashMap<>();
        List<Map<String, Object>> out = new ArrayList<>();
        for (var z : scannerMessungen.lagen(java.time.Instant.now())) {
            String laden = namen.computeIfAbsent(z.shopId(),
                    id -> shopRepo.findById(id).map(Shop::getName).orElse(id));
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("laden", laden);
            m.put("geraet", z.geraet());
            m.put("lage", z.lage());
            m.put("app", z.app());
            m.put("runden", z.runden());
            m.put("trefferMs", z.trefferMs());
            m.put("bildGedreht", z.bildGedreht());
            m.put("zuletzt", z.zuletzt());
            out.add(m);
        }
        return out;
    }

    public record SpracheRequest(String language) {}

    /**
     * Sprache der Kundenseiten und Mails eines Ladens nachtraeglich setzen
     * (de, en, ar, tr). Gilt fuer neue Kunden; wer sich schon angemeldet hat,
     * behaelt seine Sprache (Customer.language).
     */
    @PostMapping("/shops/{shopId}/sprache")
    public ResponseEntity<Map<String, Object>> setSprache(@PathVariable String shopId, @RequestBody SpracheRequest req) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden"));
        }
        String roh = req.language() == null ? "" : req.language().trim().toLowerCase(java.util.Locale.ROOT);
        if (!com.example.stemplekarte.i18n.Texts.SPRACHEN.contains(roh)) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "Sprache muss de, en, ar oder tr sein"));
        }
        String language = roh;
        shop.setLanguage(language);
        shopRepo.save(shop);
        log.info("[ADMIN] Sprache laden={} language={}", shop.getId(), language);
        return ResponseEntity.ok(Map.of("id", shop.getId(), "language", language));
    }

    public record TarifRequest(String tarif) {}

    /**
     * Schalter Kette: KETTE schaltet die Filial-Unterkonten frei, PRO schaltet
     * sie ab. BASIC wird noch angenommen, verhaelt sich aber wie PRO (ein Tarif).
     */
    @PostMapping("/shops/{shopId}/tarif")
    public ResponseEntity<Map<String, Object>> setTarif(@PathVariable String shopId, @RequestBody TarifRequest req) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        com.example.stemplekarte.model.Tarif tarif = com.example.stemplekarte.model.Tarif.von(req.tarif());
        shop.setTarif(tarif);
        shopRepo.save(shop);
        log.info("[ADMIN] Tarif laden={} tarif={}", shop.getId(), tarif);
        Map<String, Object> out = new HashMap<>();
        out.put("id", shop.getId());
        out.put("tarif", tarif.name());
        out.put("kundenGrenze", tarif.kundenGrenze());
        return ResponseEntity.ok(out);
    }

    public record TestRequest(int tage, String bis) {}

    /**
     * Testphase: tage = 0 heisst bezahlt (Testphase weg), sonst laeuft sie ab
     * heute noch so viele Tage (verlaengern). Hoechstens 90.
     *
     * Oder bis = ein freies Datum (JJJJ-MM-TT): die Testphase laeuft bis zum
     * Ende dieses Tages (Berliner Zeit). Heute oder spaeter, hoechstens zwei
     * Jahre voraus. Ist bis gesetzt, zaehlt tage nicht.
     */
    @PostMapping("/shops/{shopId}/test")
    public ResponseEntity<Map<String, Object>> setTest(@PathVariable String shopId, @RequestBody TestRequest req) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        java.time.Instant jetzt = java.time.Instant.now();
        java.time.Instant bis;
        if (req.bis() != null && !req.bis().isBlank()) {
            java.time.ZoneId berlin = java.time.ZoneId.of("Europe/Berlin");
            java.time.LocalDate tag;
            try {
                tag = java.time.LocalDate.parse(req.bis().trim());
            } catch (java.time.format.DateTimeParseException e) {
                return ResponseEntity.badRequest().body(Map.of("error", "Datum bitte als JJJJ-MM-TT"));
            }
            java.time.LocalDate heute = java.time.LocalDate.now(berlin);
            if (tag.isBefore(heute) || tag.isAfter(heute.plusYears(2))) {
                return ResponseEntity.badRequest().body(Map.of("error",
                        "Das Datum muss heute oder später sein, höchstens zwei Jahre voraus"));
            }
            bis = tag.plusDays(1).atStartOfDay(berlin).toInstant().minusSeconds(1);
        } else {
            if (req.tage() < 0 || req.tage() > 90) {
                return ResponseEntity.badRequest().body(Map.of("error", "Erlaubt sind 0 bis 90 Tage"));
            }
            bis = req.tage() == 0 ? null : jetzt.plus(java.time.Duration.ofDays(req.tage()));
        }
        shop.setTestBis(bis);
        // Der Admin gibt Zeit oder markiert als bezahlt: eine Frist nach
        // fehlgeschlagener Abbuchung ist damit aufgehoben.
        shop.setZahlungGesperrtAb(null);
        shopRepo.save(shop);
        log.info("[ADMIN] Testphase laden={} tage={} bis={}", shop.getId(), req.tage(), bis);
        Map<String, Object> out = new HashMap<>();
        out.put("id", shop.getId());
        out.put("testBis", shop.getTestBis() != null ? shop.getTestBis().toString() : null);
        out.put("testTage", shop.testTageUebrig(jetzt));
        return ResponseEntity.ok(out);
    }

    public record PreisRequest(Integer cent) {}

    /**
     * Fester Monatspreis in Cent (netto) fuer diesen Laden; cent = null heisst:
     * die Rechnung gilt wieder (49 Euro, Filialen extra). Der Preis gilt
     * dauerhaft.
     *
     * Zahlt der Laden per Stripe, wird das laufende Abo zuerst umgestellt
     * (ohne anteilige Verrechnung, ab der naechsten Abbuchung). Lehnt Stripe
     * ab, bleibt der alte Preis auch hier stehen - sonst wuerde der Laden
     * etwas anderes zahlen, als das Admin-Panel zeigt. Erlaubt sind 0 oder
     * ab 1 Euro. Nochmals speichern gleicht das Abo auch bei gleichem Preis ab.
     */
    @PostMapping("/shops/{shopId}/preis")
    public ResponseEntity<Map<String, Object>> setPreis(@PathVariable String shopId, @RequestBody PreisRequest req) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        Integer cent = req.cent();
        Integer vorher = shop.getFesterPreisCent();
        // Nur 0 oder ab 1 Euro: Centbetraege darunter waeren bei Stripe 0 oder Unsinn.
        if (cent != null && cent > 0 && cent < 100) {
            return ResponseEntity.badRequest().body(Map.of("error", "Erlaubt sind 0 oder 1 bis 1000 Euro"));
        }
        try {
            // shop ist ohne offene Sitzung geladen (open-in-view aus): nur ein Arbeitsstand.
            shop.setFesterPreisCent(cent);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
        String hinweis = null;
        if (zahlung != null) {
            // Auch bei gleichem Preis: so laesst sich ein Fehlstand bei Stripe durch
            // nochmaliges Speichern heilen. Ohne laufendes Abo fragt das Stripe nicht.
            try {
                hinweis = zahlung.festpreisNachziehen(shop, vorher);
            } catch (com.example.stemplekarte.service.StripeFehler e) {
                log.warn("[ADMIN] Preis nicht geaendert, Stripe-Fehler: laden={} festCent={} status={} code={} fehler={}",
                        shop.getId(), cent, e.getStatus(), e.getCode(), e.getMessage());
                // Keine Antwort (Zeitueberschreitung) oder Stripe-Stoerung: ob die
                // Aenderung dort angekommen ist, weiss niemand.
                boolean unklar = "nicht_erreichbar".equals(e.getCode()) || e.getStatus() >= 500;
                return ResponseEntity.status(502).body(Map.of("error", unklar
                        ? "Stripe nicht erreichbar, Stand unklar, bitte erneut speichern."
                        : "Stripe hat die Änderung nicht angenommen, der Preis bleibt wie bisher. "
                                + "Bitte später nochmal versuchen. (" + e.getMessage() + ")"));
            }
        }
        // Frisch und gesperrt laden, nur den Preis setzen: was sich waehrend des
        // Aufrufs bei Stripe am Laden geaendert hat (etwa ein Webhook), bleibt.
        Shop gespeichert = festerPreisSpeichern(shopId, cent);
        if (gespeichert == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        shop = gespeichert;
        if (zahlung == null && shop.isKostenlos()) {
            hinweis = com.example.stemplekarte.service.ZahlungService.KOSTENLOS_HINWEIS;
        }
        // Vorher 0 Euro, jetzt wieder etwas zu zahlen, und kein Abo laeuft:
        // der Laden richtet die Zahlung neu ein (Frist aus festerPreisSpeichern).
        // Das Datum ist das, ab dem wirklich gesperrt wird (schonfristBis: Testphase und Frist zusammen).
        if (vorher != null && vorher == 0 && !shop.isKostenlos() && !shop.hatLaufendesAbo()
                && shop.schonfristBis() != null) {
            String neu = "Der Laden hat kein laufendes Abo. Er richtet die Zahlung unter „Dein Preis“ neu ein, "
                    + "sonst ist er ab dem " + java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")
                    .withZone(java.time.ZoneId.of("Europe/Berlin")).format(shop.schonfristBis())
                    + " gesperrt.";
            hinweis = hinweis == null ? neu : hinweis + " " + neu;
        }
        log.info("[ADMIN] Preis laden={} festCent={}", shop.getId(), req.cent());
        com.example.stemplekarte.service.Preis.Ergebnis preis = com.example.stemplekarte.service.Preis.fuer(shop);
        Map<String, Object> out = new HashMap<>();
        out.put("id", shop.getId());
        out.put("festerPreisCent", shop.getFesterPreisCent());
        out.put("preisCent", preis.cent());
        out.put("preisArt", preis.art().name());
        if (hinweis != null) out.put("stripeHinweis", hinweis);
        return ResponseEntity.ok(out);
    }

    /**
     * Setzt nur festerPreisCent am frisch gesperrt geladenen Laden. Null = Laden weg.
     * Ging der Preis von 0 Euro wieder hoch, siehe nachNullEuro.
     */
    private Shop festerPreisSpeichern(String shopId, Integer cent) {
        if (tx == null) {
            Shop s = shopRepo.findById(shopId).orElse(null);
            if (s == null) return null;
            nachNullEuro(s, cent);
            s.setFesterPreisCent(cent);
            return shopRepo.save(s);
        }
        return tx.execute(status -> {
            Shop s = shopRepo.ladeMitSperre(shopId).orElse(null);
            if (s == null) return null;
            nachNullEuro(s, cent);
            s.setFesterPreisCent(cent);
            return shopRepo.save(s);
        });
    }

    /**
     * Der Preis war 0 Euro (dauerhaft frei) und ist jetzt wieder hoeher. Laeuft
     * kein Abo, wird keines angelegt: der Laden richtet die Zahlung unter
     * "Dein Preis" neu ein. Damit das nicht ewig offen bleibt, laeuft ab jetzt
     * dieselbe Frist wie nach einem beendeten Abo: 7 Tage, oder bis zum Ende
     * eines schon bezahlten Zeitraums, wenn der spaeter liegt. Laeuft die
     * Testphase noch, regelt sie das.
     *
     * <p>Nie sofort gesperrt (Review-Fund): waehrend der 0-Euro-Zeit sperrt
     * nichts, Altes bleibt aber stehen - eine abgelaufene Testphase (etwa
     * ein Abo im Testmonat, auf 0 Euro gesetzt; testBis faellt erst bei
     * active) oder eine Frist, die ein Webhook in der Zeit gesetzt hat und
     * die inzwischen abgelaufen ist. schonfristBis nimmt das Frueheste - der
     * Laden waere im selben Moment gesperrt. Deshalb: abgelaufene Testphase
     * weg, Frist nie vor der neuen. Eine Frist wegen Ausfall behaelt ihren
     * Grund (faellt weiter nur mit Geld), bekommt aber auch die 7 Tage.
     */
    static void nachNullEuro(Shop s, Integer neuCent) {
        if (!s.isKostenlos() || (neuCent != null && neuCent == 0)) return;
        java.time.Instant jetzt = java.time.Instant.now();
        boolean testLaeuft = s.getTestBis() != null && s.getTestBis().isAfter(jetzt);
        // Auch bei laufendem Abo (Review-Fund): ist es noch incomplete und
        // laeuft danach ab (incomplete_expired), setzt ZahlungBuchung wegen
        // des stehengebliebenen testBis keine Frist - die abgelaufene
        // Testphase sperrte dann sofort.
        if (s.getTestBis() != null && !testLaeuft) s.setTestBis(null);
        if (s.hatLaufendesAbo()) return;
        java.time.Instant frist = jetzt.plus(java.time.Duration.ofDays(com.example.stemplekarte.service.ZahlungBuchung.FRIST_TAGE));
        if (s.getPaidUntil() != null) {
            java.time.Instant bezahlt = s.getPaidUntil().plusDays(1)
                    .atStartOfDay(java.time.ZoneId.of("Europe/Berlin")).toInstant();
            if (bezahlt.isAfter(frist)) frist = bezahlt;
        }
        String grund = s.sperreWegenAusfall() ? Shop.SPERRE_AUSFALL : Shop.SPERRE_ENDE;
        if (testLaeuft) {
            // Die Testphase regelt die Sperre; eine alte Frist darf sie nur nicht unterbieten.
            if (s.getZahlungGesperrtAb() != null && s.getZahlungGesperrtAb().isBefore(frist)) {
                s.setZahlungGesperrtAb(frist, grund);
            }
            return;
        }
        if (s.getZahlungGesperrtAb() != null && s.getZahlungGesperrtAb().isAfter(frist)) frist = s.getZahlungGesperrtAb();
        s.setZahlungGesperrtAb(frist, grund);
        log.info("[ADMIN] Preis nicht mehr 0 Euro, ohne Abo: Frist bis {} laden={}", frist, s.getId());
    }

    public record DemoRequest(boolean demo) {}

    /**
     * Demo-Laden fuer die Website: seine Karten stehen unter /api/public/demo,
     * Besucher stempeln sich dort selbst. Testkarten, die aelter als eine
     * Woche sind, raeumt der DemoService weg.
     */
    @PostMapping("/shops/{shopId}/demo")
    public ResponseEntity<Map<String, Object>> setDemo(@PathVariable String shopId, @RequestBody DemoRequest req) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        shop.setDemo(req.demo());
        shopRepo.save(shop);
        log.info("[ADMIN] Demo laden={} demo={}", shop.getId(), req.demo());
        return ResponseEntity.ok(Map.of("id", shop.getId(), "demo", shop.isDemo()));
    }

    public record OrdnerRequest(String ordner) {}

    /** Ordner im Admin-Panel setzen oder leeren. Nur zum Einordnen, aendert am Laden nichts. */
    @PostMapping("/shops/{shopId}/ordner")
    public ResponseEntity<Map<String, Object>> setOrdner(@PathVariable String shopId, @RequestBody OrdnerRequest req) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        shop.setAdminOrdner(req.ordner());
        shopRepo.save(shop);
        log.info("[ADMIN] Ordner laden={} ordner={}", shop.getId(), shop.getAdminOrdner());
        Map<String, Object> out = new HashMap<>();
        out.put("id", shop.getId());
        out.put("ordner", shop.getAdminOrdner());
        return ResponseEntity.ok(out);
    }

    /**
     * Löscht einen Shop komplett:
     * Apple-Registrierungen → CustomerCards → StaffTokens → Cards → Shop
     */
    @DeleteMapping("/shops/{shopId}")
    @Transactional
    public ResponseEntity<Map<String, String>> deleteShop(@PathVariable String shopId) {
        Shop shop = shopRepo.findById(shopId)
                .orElseThrow(() -> new RuntimeException("Shop nicht gefunden"));

        // 1. Alle Karten des Shops holen (aktive + inaktive)
        List<Card> allCards = cardRepo.findByShop(shop);

        // 2. CustomerCards + Apple-Registrierungen löschen
        for (Card card : allCards) {
            List<CustomerCard> customerCards = customerCardRepo.findByCard(card);
            for (CustomerCard cc : customerCards) {
                appleDeviceRepo.deleteBySerialNumber(cc.getId());
            }
            customerCardRepo.deleteAll(customerCards);
            // Praemien-Katalog haengt per Fremdschluessel an der Karte.
            rewards.deleteByCard(card);
        }

        // 3. Karten löschen
        cardRepo.deleteAll(allCards);

        // 4. Staff-Tokens löschen
        List<StaffToken> tokens = staffTokenRepo.findByShop(shop);
        staffTokenRepo.deleteAll(tokens);

        // 4b. Newsletter-Verlauf und Kampagnen haengen per Fremdschluessel am
        // Shop. Ohne das brach das Loeschen bei jedem Laden ab, der je einen
        // Newsletter verschickt hatte.
        sentNewsletters.deleteByShop(shop);
        for (com.example.stemplekarte.model.Kampagne k : kampagnen.findByShop(shop)) {
            kampagneEmpfaenger.deleteByKampagneId(k.getId());
        }
        kampagnen.deleteByShop(shop);
        shopOrte.deleteByShop(shop);
        // Logins der Filialen (Tarif Kette) haengen am Laden.
        filialZugaenge.deleteByShop(shop);
        korrekturLogs.deleteByShopId(shop.getId());
        if (nfcTags != null) nfcTags.deleteByShopId(shop.getId());
        rueckmeldungen.deleteByShop(shop);
        autoNachrichten.deleteByShop(shop);
        automationen.deleteByShop(shop);
        apiKeys.deleteByShop(shop);
        webhookEreignisse.deleteByShopId(shop.getId());

        // Die E-Mail merken: ein neu angelegter Laden mit ihr bekommt keinen
        // zweiten Gratis-Monat (auch bei Laeden von vor diesem Merker).
        shopService.gratisMonatMerken(shop);

        // 5. Shop löschen
        shopRepo.delete(shop);

        log.info("Admin: Shop {} ({}) vollstaendig geloescht", shop.getName(), shopId);
        return ResponseEntity.ok(Map.of("message", "Shop " + shop.getName() + " geloescht"));
    }

    /** Hinweis ans Admin-Panel: der neue Laden hat keinen Gratis-Monat bekommen. */
    public static final String OHNE_GRATIS_MONAT = "Diese E-Mail hatte schon einen Gratis-Monat. Der Laden startet "
            + "ohne Testmonat: 7 Tage Schonfrist, dann gesperrt, bis er die Zahlung unter „Dein Preis“ einrichtet. "
            + "Ausnahme: unter „Testphase“ Tage eintragen.";

    public record CreateShopRequest(String email, String password, String name, int maxTokens,
                                    String language) {}

    @PostMapping("/shops/create")
    public ResponseEntity<Map<String, Object>> createShop(@RequestBody CreateShopRequest req) {
        try {
            int maxTokens = req.maxTokens() > 0 ? req.maxTokens() : 3;
            // Sprache wird HIER einmal festgelegt und ist danach nicht mehr
            // aenderbar (bewusst - der Laden bleibt in einer Sprache). Gilt fuer
            // die Kundenseiten und Mails dieses Ladens (i18n.Texts).
            String language = com.example.stemplekarte.i18n.Texts.norm(req.language());

            ShopService.Anlage anlage = shopService.anlegen(req.email(), req.password(), req.name(), maxTokens);
            Shop shop = anlage.shop();
            shop.setLanguage(language);
            shopRepo.save(shop);

            Map<String, Object> result = new HashMap<>();
            result.put("id", shop.getId());
            result.put("name", shop.getName());
            result.put("email", shop.getEmail());
            result.put("maxTokens", shop.getMaxTokens());
            result.put("language", shop.getLanguageOrDefault());
            result.put("gratisMonat", anlage.gratisMonat());
            if (!anlage.gratisMonat()) result.put("hinweis", OHNE_GRATIS_MONAT);
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            return ResponseEntity.status(400).body(Map.of("error", String.valueOf(e.getMessage())));
        }
    }

    public record ChangePasswordRequest(String shopId, String newPassword) {}

    @PostMapping("/shops/password")
    public ResponseEntity<Map<String, String>> changePassword(@RequestBody ChangePasswordRequest req) {
        try {
            Shop shop = shopRepo.findById(req.shopId())
                    .orElseThrow(() -> new RuntimeException("Shop nicht gefunden"));
            shop.setPasswordHash(passwordEncoder.encode(req.newPassword()));
            shopRepo.save(shop);
            return ResponseEntity.ok(Map.of("message", "Passwort geaendert"));
        } catch (Exception e) {
            return ResponseEntity.status(400).body(Map.of("error", e.getMessage()));
        }
    }
}