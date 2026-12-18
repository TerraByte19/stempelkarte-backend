package com.example.stemplekarte.controller;

import jakarta.servlet.http.HttpServletRequest;
import com.example.stemplekarte.security.ClientIp;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.ShopRepository;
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
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
    private final JwtService jwtService;
    private final ShopService shopService;
    private final StatsService statsService;
    private final PasswordEncoder passwordEncoder;
    private final com.example.stemplekarte.repository.KontaktanfrageRepository kontaktanfragen;
    // Loeschen eines Ladens (auch nach Vertragsende, LadenLoeschService).
    @org.springframework.beans.factory.annotation.Autowired
    private com.example.stemplekarte.service.LadenLoeschung ladenLoeschung;
    // Zahlung ueber Stripe. Optional, damit Tests den Controller ohne Stripe bauen koennen.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.ZahlungService zahlung;
    // Konto loeschen zuruecknehmen (Admin-Knopf). Optional, damit Tests, die
    // den Controller von Hand bauen, weiter laufen.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.KontoLoeschung kontoLoeschung;
    // AGB-Zustimmung je Laden. Optional wie im ShopController.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.AgbService agb;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.transaction.support.TransactionTemplate tx;

    @Value("${stempelkarte.admin-secret:admin-geheim-nur-lokal}")
    private String adminSecret;

    // Vorbelegt, damit Tests den Controller von Hand bauen koennen.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.security.LoginAttemptService versuche =
            new com.example.stemplekarte.security.LoginAttemptService();
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.BetreiberHinweisService hinweise;

    public AdminController(GoogleWalletSetup googleWalletSetup,
                           ShopRepository shopRepo,
                           CardRepository cardRepo,
                           CustomerCardRepository customerCardRepo,
                           JwtService jwtService,
                           ShopService shopService,
                           StatsService statsService,
                           PasswordEncoder passwordEncoder,
                           com.example.stemplekarte.repository.KontaktanfrageRepository kontaktanfragen) {
        this.googleWalletSetup = googleWalletSetup;
        this.shopRepo = shopRepo;
        this.cardRepo = cardRepo;
        this.customerCardRepo = customerCardRepo;
        this.jwtService = jwtService;
        this.shopService = shopService;
        this.statsService = statsService;
        this.passwordEncoder = passwordEncoder;
        this.kontaktanfragen = kontaktanfragen;
    }

    /** Grenzen und Wartezeiten: LoginAttemptService. Zu viele Versuche: sofort 429, niemand wartet im Server. */
    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(
            @RequestBody Map<String, String> body,
            HttpServletRequest http) {

        String ip = ClientIp.schluessel(http);
        long warten = versuche.adminVersuchBeginnen(ip);
        if (warten > 0) {
            return ResponseEntity.status(429).header("Retry-After", String.valueOf(warten)).body(Map.of(
                    "error", "Zu viele Versuche. Warte "
                            + com.example.stemplekarte.security.LoginAttemptService.dauerText(warten) + ".",
                    "wartenSekunden", warten));
        }

        if (!passwortStimmt(body.get("password"))) {
            vieleFehlversucheMelden();
            return ResponseEntity.status(401).body(
                    Map.of("error", "Falsches Passwort. Noch " + versuche.adminVersucheUebrig(ip) + " Versuche.")
            );
        }

        versuche.adminErfolgreich(ip);
        return ResponseEntity.ok(Map.of("token", jwtService.generateAdminToken()));
    }

    /** In gleichbleibender Zeit und ueber die Hashes: weder Anfang noch Laenge verraten sich an der Antwortzeit. */
    private boolean passwortStimmt(String gegeben) {
        if (gegeben == null) return false;
        return java.security.MessageDigest.isEqual(sha256(adminSecret), sha256(gegeben));
    }

    private static byte[] sha256(String s) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Laeuft im Hintergrund (@Async), hoechstens einmal am Tag. Darf den Login nie stoeren. */
    private void vieleFehlversucheMelden() {
        if (hinweise == null || !versuche.adminAuffaellig()) return;
        try {
            hinweise.meldenHoechstensTaeglich("LOGIN", "Viele falsche Passwörter am Admin-Login",
                    "Am Admin-Login gab es zuletzt " + versuche.adminFehlversuche()
                            + " falsche Passwörter, gezählt über alle Adressen. Neue Adressen müssen deshalb "
                            + "zwischen zwei Versuchen warten, höchstens 3 Minuten. Adressen, von denen du dich seit "
                            + "dem letzten Server-Neustart schon angemeldet hast, warten nicht mit.\n\n"
                            + "Warst du das nicht selbst: Setz auf Render ein langes, zufälliges Admin-Passwort, "
                            + "das du sonst nirgends benutzt. Dieser Hinweis kommt höchstens einmal am Tag.");
        } catch (RuntimeException e) {
            log.warn("[LOGIN] Hinweis zu Fehlversuchen nicht gemeldet: {}", e.getClass().getSimpleName());
        }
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

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.wallet.GoogleWalletService googleWallet;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.wallet.GoogleTakt googleTakt;

    /**
     * Rueckmeldungs-Adresse (callbackOptions) an alle bestehenden Google-Klassen
     * schreiben (wallet.GoogleRueckmeldung). Nur mit GOOGLE_RUECKMELDUNG_AKTIV=true.
     * Neue Klassen und jede Klasse, die sich aendert (Design, Knopf "Zu Google
     * Wallet"), bekommen sie ohnehin von selbst; das hier ist fuer den Rest.
     * Laeuft im Hintergrund, Ergebnis im Log "[GOOGLE-RUECKMELDUNG] Nachziehen fertig".
     */
    @PostMapping("/google-wallet/rueckmeldung-nachziehen")
    public ResponseEntity<Map<String, Object>> googleRueckmeldungNachziehen() {
        if (googleWallet == null || googleTakt == null) {
            return ResponseEntity.status(503).body(Map.of("error", "Google Wallet nicht verfuegbar"));
        }
        try {
            googleWallet.rueckmeldungNachziehenPruefen();
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
        List<String> klassen = googleWallet.klassenVon(cardRepo.findAll());
        if (!googleWallet.rueckmeldungNachziehenImHintergrund(klassen, googleTakt)) {
            return ResponseEntity.status(409).body(Map.of("error", "Laeuft schon"));
        }
        log.info("[ADMIN] Google-Rueckmeldung nachziehen gestartet klassen={}", klassen.size());
        return ResponseEntity.accepted().body(Map.of("klassen", klassen.size(), "gestartet", true));
    }

    /** Alle Laeden des Admin-Panels - ohne die archivierten (die stehen unter /shops/archiviert). */
    @GetMapping("/shops")
    public ResponseEntity<List<Map<String, Object>>> getAllShops() {
        return ResponseEntity.ok(ladenZeilen(shopRepo.findByArchiviertAmIsNullOrderBySortOrderAscNameAsc()));
    }

    /**
     * Archiv im Admin-Panel: dieselben Zeilen wie /shops (der Loeschen-Dialog
     * braucht Kunden und Zahlung), dazu archiviertAm. Zuletzt archiviert zuerst.
     */
    @GetMapping("/shops/archiviert")
    public ResponseEntity<List<Map<String, Object>>> getArchivierteShops() {
        List<Shop> laeden = shopRepo.findByArchiviertAmIsNotNullOrderByArchiviertAmDesc();
        Map<String, String> am = new HashMap<>();
        for (Shop s : laeden) am.put(s.getId(), s.getArchiviertAm().toString());
        List<Map<String, Object>> zeilen = ladenZeilen(laeden);
        zeilen.forEach(z -> z.put("archiviertAm", am.get((String) z.get("id"))));
        return ResponseEntity.ok(zeilen);
    }

    public record ArchivRequest(boolean archiviert) {}

    /**
     * Laden archivieren oder zurueckholen. Wirkt NUR im Admin-Panel: der Laden
     * verschwindet aus allen Listen und Zahlen dort. Login, Stempeln, Wallet,
     * Zahlung und die Loeschung nach Vertragsende laufen unveraendert weiter.
     * Erneutes Archivieren behaelt das erste Datum.
     */
    @PostMapping("/shops/{shopId}/archiv")
    public ResponseEntity<Map<String, Object>> setArchiv(@PathVariable String shopId, @RequestBody ArchivRequest req) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        java.time.Instant am = !req.archiviert() ? null
                : shop.getArchiviertAm() != null ? shop.getArchiviertAm() : java.time.Instant.now();
        shopRepo.archivSetzen(shopId, am);
        log.info("[ADMIN] Archiv laden={} archiviert={}", shopId, req.archiviert());
        Map<String, Object> out = new HashMap<>();
        out.put("id", shopId);
        out.put("archiviert", am != null);
        out.put("archiviertAm", am != null ? am.toString() : null);
        return ResponseEntity.ok(out);
    }

    private List<Map<String, Object>> ladenZeilen(List<Shop> laeden) {
        java.time.LocalDate heute = com.example.stemplekarte.service.AboService.heute();
        Map<String, Long> guthabenOffen = guthaben != null ? guthaben.offenJeLaden() : Map.of();
        List<Map<String, Object>> result = laeden.stream().map(shop -> {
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
            // Schalter des Ladens, und wie viel Geld seine Kunden noch bei ihm
            // haben (der Loeschen-Dialog muss den Betrag bestaetigen).
            map.put("guthabenAktiv", shop.isGuthabenAktiv());
            map.put("guthabenOffenCents", guthabenOffen.getOrDefault(shop.getId(), 0L));
            map.put("tarif", shop.getTarif().name());
            map.put("kundenGrenze", shop.getTarif().kundenGrenze());
            // Ein Tarif: ein Preis fuer alle, Filialen extra (service.Preis).
            com.example.stemplekarte.service.Preis.Ergebnis preis = com.example.stemplekarte.service.Preis.fuer(shop);
            map.put("karten", customerCardRepo.countByCard_Shop(shop));
            map.put("preisCent", preis.cent());
            map.put("preisArt", preis.art().name());
            map.put("festerPreisCent", shop.getFesterPreisCent());
            map.put("testBis", shop.getTestBis() != null ? shop.getTestBis().toString() : null);
            // Sonderpreis 0 Euro: nie gesperrt, keine Testphase zeigen (wie /api/shop/me).
            map.put("testTage", shop.isKostenlos() ? null : shop.testTageUebrig(java.time.Instant.now()));
            map.put("inSchonfrist", com.example.stemplekarte.service.TarifPruefung.inSchonfrist(shop, java.time.Instant.now()));
            map.put("schonfristTage", shop.schonfristTageUebrig(java.time.Instant.now()));
            map.put("demo", shop.isDemo());
            map.put("ordner", shop.getAdminOrdner());
            // Selbst auf der Website angemeldet (SelbstAnmeldungService): Schild
            // mit Datum. Der einzige Weg, auf dem der Betreiber davon erfaehrt.
            map.put("selbstAngemeldetAm", shop.getSelbstAngemeldetAm() != null ? shop.getSelbstAngemeldetAm().toString() : null);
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
            // Konto loeschen beantragt: Tag der endgueltigen Loeschung, sonst null.
            map.put("loeschungAm", shop.loeschungAm() != null ? shop.loeschungAm().toString() : null);
            // AGB: ob, wann und welcher Fassung der Inhaber zugestimmt hat. Haengt am
            // Laden (Hauptkonto), gilt bei einer Kette also fuer alle Filialen.
            if (agb != null) map.put("agb", agb.stand(shop));
            return map;
        }).toList();

        return result;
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

        // Nur die Kennungen laden und nur sort_order schreiben. Vorher wurden
        // alle Laeden geladen und ganz zurueckgeschrieben (saveAll): ein
        // gleichzeitiges Archivieren (archiviert_am) oder ein Stripe-Webhook
        // wurde dabei mit dem alten Stand ueberschrieben.
        java.util.Set<String> vorhanden = new java.util.LinkedHashSet<>(shopRepo.idsNachSortierung());

        List<String> neu = new ArrayList<>();
        for (String id : req.shopIds()) {
            if (vorhanden.remove(id)) neu.add(id);
        }
        // Was nicht mitgeschickt wurde (z.B. archivierte Laeden), haengt in
        // seiner bisherigen Reihenfolge hinten dran statt zu verschwinden.
        neu.addAll(vorhanden);

        for (int i = 0; i < neu.size(); i++) shopRepo.sortierungSetzen(neu.get(i), i);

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
     * Frueher die Liste der abgelehnten Scans. Seit 10.12.2026 speichern wir
     * sie nicht mehr (GeoPruefung). Die Adresse bleibt und ist immer leer,
     * damit ein noch offenes altes Admin-Panel nicht auf einen Fehler laeuft.
     */
    @GetMapping("/geo-vorfaelle")
    public List<Object> getGeoVorfaelle() {
        return List.of();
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
        // Archivierte Laeden zaehlen in keiner Zahl des Admin-Panels mit.
        List<Shop> allShops = shopRepo.findByArchiviertAmIsNullOrderBySortOrderAscNameAsc();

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
        String preisVorher = com.example.stemplekarte.service.ZahlungService.preisStand(shop);
        shop.setMaxOrte(req.max());
        shopRepo.save(shop);
        log.info("[ADMIN] Weitere Orte laden={} max={}", shop.getId(), req.max());
        Map<String, Object> out = new HashMap<>();
        out.put("id", shop.getId());
        out.put("maxOrte", shop.getMaxOrte());
        // Zahlt der Laden per Stripe, zieht die Anzahl im Abo mit.
        String hinweis = zahlung != null ? zahlung.filialenNachziehen(shop) : null;
        hinweis = verbinden(hinweis, bezahlseitenBeenden(shop, preisVorher));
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

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.GuthabenService guthaben;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.GuthabenSchalter guthabenSchalter;

    public record GuthabenRequest(boolean aktiv) {}

    /**
     * Guthabenkarte je Laden einschalten. Wirkt nur zusammen mit GUTHABEN_AKTIV
     * auf dem Server ("wirksam"). Aus heisst: kein neues Geld auf Karten -
     * abbuchen und einloesen geht immer weiter.
     */
    @PostMapping("/shops/{shopId}/guthaben")
    public ResponseEntity<Map<String, Object>> setGuthaben(@PathVariable String shopId, @RequestBody GuthabenRequest req) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        shop.setGuthabenAktiv(req.aktiv());
        shopRepo.save(shop);
        log.info("[ADMIN] Guthaben laden={} aktiv={}", shop.getId(), req.aktiv());
        return ResponseEntity.ok(Map.of("id", shop.getId(), "guthabenAktiv", shop.isGuthabenAktiv(),
                "wirksam", guthabenSchalter != null && guthabenSchalter.aktiv(shop)));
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
        return scannerMessungen.zusammenfassung(java.time.Instant.now(), shopRepo.archivierteIds());
    }

    /** Hochformat gegen Querformat je Laden und Geraet, letzte 60 Tage. */
    @GetMapping("/scanner-lage")
    public List<Map<String, Object>> scannerLage() {
        if (scannerMessungen == null) return List.of();
        Map<String, String> namen = new HashMap<>();
        List<Map<String, Object>> out = new ArrayList<>();
        java.util.Set<String> archiviert = shopRepo.archivierteIds();
        for (var z : scannerMessungen.lagen(java.time.Instant.now())) {
            if (archiviert.contains(z.shopId())) continue;   // Archiv im Admin-Panel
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
        String preisVorher = com.example.stemplekarte.service.ZahlungService.preisStand(shop);
        shop.setTarif(tarif);
        shopRepo.save(shop);
        log.info("[ADMIN] Tarif laden={} tarif={}", shop.getId(), tarif);
        Map<String, Object> out = new HashMap<>();
        out.put("id", shop.getId());
        out.put("tarif", tarif.name());
        out.put("kundenGrenze", tarif.kundenGrenze());
        String hinweis = bezahlseitenBeenden(shop, preisVorher);
        if (hinweis != null) out.put("stripeHinweis", hinweis);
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
        // Geschenkte Tage sind ein Gratis-Zeitraum: danach passt "Dein Gratis-Monat ist vorbei".
        if (bis != null) shop.setGratisMonat(true);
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

    /**
     * Hat sich der Preis des Ladens geaendert (preisVorher = ZahlungService.preisStand
     * vor der Aenderung), enden offene Bezahlseiten bei Stripe sofort: der Laden
     * soll nicht mehr zum alten Preis abschliessen (AGB § 5 Abs. 4). Hinweis oder null.
     */
    private String bezahlseitenBeenden(Shop shop, String preisVorher) {
        if (zahlung == null || preisVorher.equals(com.example.stemplekarte.service.ZahlungService.preisStand(shop))) return null;
        return zahlung.offeneBezahlseitenBeenden(shop);
    }

    private static String verbinden(String a, String b) {
        if (a == null) return b;
        return b == null ? a : a + " " + b;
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
        String preisVorher = com.example.stemplekarte.service.ZahlungService.preisStand(shop);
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
        // Offene Bezahlseiten zum alten Preis beenden (AGB § 5 Abs. 4).
        hinweis = verbinden(hinweis, bezahlseitenBeenden(shop, preisVorher));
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
        // Eigener Grund PREIS (nicht ENDE): eine Preisaenderung durch den Admin
        // ist keine Kuendigung und ergibt kein Vertragsende (keine Loeschung).
        String grund = s.sperreWegenAusfall() ? Shop.SPERRE_AUSFALL : Shop.SPERRE_PREIS;
        if (testLaeuft) {
            // Die Testphase regelt die Sperre; eine alte Frist darf sie nur nicht unterbieten.
            if (s.getZahlungsFrist() != null && s.getZahlungsFrist().isBefore(frist)) {
                s.setZahlungGesperrtAb(frist, grund);
            }
            return;
        }
        if (s.getZahlungsFrist() != null && s.getZahlungsFrist().isAfter(frist)) frist = s.getZahlungsFrist();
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
     * Löscht einen Shop komplett (service.LadenLoeschung - derselbe Weg wie
     * die Loeschung nach Vertragsende). Bilder bei Cloudinary erst nach dem
     * Commit.
     *
     * Haben Kunden dort noch Guthaben, muss guthabenCents genau dieser Betrag
     * sein, sonst 409 GUTHABEN_OFFEN mit offenCents und nichts passiert.
     */
    @DeleteMapping("/shops/{shopId}")
    public ResponseEntity<Map<String, String>> deleteShop(@PathVariable String shopId,
                                                          @RequestParam(required = false) Long guthabenCents) {
        com.example.stemplekarte.service.LadenLoeschung.Ergebnis e;
        try {
            e = ladenLoeschung.loesche(shopId, guthabenCents);
        } catch (java.util.NoSuchElementException ex) {
            throw new RuntimeException("Shop nicht gefunden");
        }
        ladenLoeschung.bilderLoeschen(e);
        log.info("Admin: Shop {} ({}) vollstaendig geloescht", e.name(), shopId);
        return ResponseEntity.ok(Map.of("message", "Shop " + e.name() + " geloescht"));
    }

    /**
     * Konto loeschen zuruecknehmen (vor dem Loeschtag): Sperre und Datum weg.
     * Das Abo bleibt gekuendigt - der Laden richtet die Zahlung auf der
     * Website neu ein, oder der Admin setzt eine Testphase.
     */
    @PostMapping("/shops/{shopId}/loeschung-zuruecknehmen")
    public Map<String, Object> loeschungZuruecknehmen(@PathVariable String shopId) {
        kontoLoeschung.zuruecknehmen(shopId);
        return Map.of("ok", true);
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
            if (shopRepo.passwortSetzen(String.valueOf(req.shopId()), passwordEncoder.encode(req.newPassword()),
                    java.time.Instant.now()) == 0) {
                throw new RuntimeException("Shop nicht gefunden");
            }
            shopRepo.findById(req.shopId()).ifPresent(s -> versuche.passwortGeaendert(s.getEmail()));
            return ResponseEntity.ok(Map.of("message", "Passwort geaendert"));
        } catch (Exception e) {
            return ResponseEntity.status(400).body(Map.of("error", e.getMessage()));
        }
    }
}