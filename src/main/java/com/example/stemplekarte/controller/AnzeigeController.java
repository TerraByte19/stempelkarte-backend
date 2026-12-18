package com.example.stemplekarte.controller;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.config.KundenLink;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Farbe;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.security.StaffTokenFilter;
import com.example.stemplekarte.service.AnzeigeStempelMeldung;
import com.example.stemplekarte.service.BildUrl;
import com.example.stemplekarte.service.OrteService;
import com.example.stemplekarte.service.SelbstScanCode;
import com.example.stemplekarte.wallet.GoogleErsatzLogo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Scan-Display (Selbst-Scan): ein Geraet im Laden zeigt einen wechselnden
 * QR-Code, der Kunde scannt ihn mit der Handy-Kamera und bekommt den Stempel
 * ueber GET /s/{code} (SelbstScanController).
 *
 * <p>Nur Zugaenge mit Rolle ANZEIGE. Der StaffTokenFilter laesst sie nur
 * hierher und an GET /api/scan/einstellungen, SecurityConfig verlangt
 * ROLE_ANZEIGE - und hier wird die Rolle trotzdem noch einmal geprueft.
 */
@RestController
@RequestMapping("/api/anzeige")
@Tag(name = "Scan-Display", description = "Wechselnder QR-Code zum Selbst-Stempeln - braucht X-Staff-Token mit Rolle ANZEIGE")
public class AnzeigeController {

    static final String AUS = "Selbst-Scan ist ausgeschaltet.";
    static final String STANDARD_FARBE = "#3C3489";
    /** Wie Card#getStampColor ohne Wert. */
    static final String STANDARD_STEMPELFARBE = "#6F4E37";
    /** Die Symbole des Karten-Editors (cardDesign.js PRESET_KEYS); Unbekanntes = Tasse, wie auf der Kundenseite. */
    static final List<String> SYMBOLE = List.of("coffee", "star", "heart", "dot", "square");

    private final CardRepository cardRepo;
    private final AppProperties props;
    private final AnzeigeStempelMeldung meldung;

    public AnzeigeController(CardRepository cardRepo, AppProperties props, AnzeigeStempelMeldung meldung) {
        this.cardRepo = cardRepo;
        this.props = props;
        this.meldung = meldung;
    }

    @Operation(summary = "Stempelkarten fuer das Scan-Display",
            description = "Aktive Stempelkarten des Ladens; bei Ketten nur die, die in der Filiale des Zugangs gelten. "
                    + "Je Karte auch ihr Design fuer den Bildschirm: farbe, textFarbe, logoUrl (nur https, sonst leer), "
                    + "kuerzel (Ersatz ohne Logo), ladenName, stempel (bis zur Praemie), praemie, "
                    + "und die Stempel wie auf der Karte: stempelSymbol, stempelBilder (eigene Bilder, nur https), "
                    + "stempelFarbe, leereStempel (number oder faded); nachrichten (eigene Texte nach dem Scan, "
                    + "null = Standard) und feier (Konfetti an).")
    @GetMapping("/karten")
    public ResponseEntity<List<Map<String, Object>>> karten(Authentication auth) {
        StaffToken staff = anzeige(auth);
        Shop shop = staff.getShop();
        List<Map<String, Object>> liste = cardRepo.findByShopAndActiveTrue(shop).stream()
                .filter(c -> passt(c, shop, staff))
                .map(c -> karte(c, shop))
                .toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(liste);
    }

    /**
     * Eine Karte fuer das Display: Name und Design, wie es ohnehin auf der
     * Kundenseite und im Wallet-Pass steht. Bewusst nichts sonst - keine
     * Kunden, keine Zaehler, kein NFC-Token, keine Original-Bilder. Die
     * Stempel selbst: stempelDesign.
     *
     * <p>Farben wie im Pass: Hintergrund der Karte (Rueckfall Laden, dann
     * Standard), Schrift = Vordergrundfarbe der Karte. Ob die auf dem Grund
     * lesbar ist, entscheidet das Display (lib/kontrast, wie im Editor).
     * Logo wie auf der Kundenseite (Karte, sonst Laden), aber nur https - der
     * Browser des Displays laedt es. Ohne Logo zeigt das Display das Kuerzel,
     * dieselben Anfangsbuchstaben wie das Google-Ersatz-Logo.
     *
     * <p>Der Laden kommt vom Zugang, nicht von c.getShop(): ohne offene
     * Session ist das nur ein Proxy (LazyInitializationException, 500).
     */
    static Map<String, Object> karte(Card c, Shop laden) {
        String ladenName = laden.getName() != null ? laden.getName() : "";
        String logo = c.getLogoUrl() != null && !c.getLogoUrl().isBlank() ? c.getLogoUrl() : laden.getLogoUrl();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.getId());
        m.put("name", c.getName());
        m.put("farbe", Farbe.oder(c.getColorBackground(), Farbe.oder(laden.getColorBackground(), STANDARD_FARBE)));
        m.put("textFarbe", Farbe.oder(c.getColorForeground(), "#FFFFFF"));
        m.put("logoUrl", BildUrl.istHttps(logo) ? logo : "");
        m.put("kuerzel", GoogleErsatzLogo.zeichen(ladenName));
        m.put("ladenName", c.getWalletName() != null ? c.getWalletName() : ladenName);
        m.put("stempel", Math.max(c.getRewardThreshold(), 0));
        m.put("praemie", c.getRewardText() != null ? c.getRewardText() : "");
        stempelDesign(c, m);
        // Eigene Texte nach dem Scan (null je Feld = Standard im Display) und Konfetti-Schalter.
        m.put("nachrichten", com.example.stemplekarte.service.ScanNachrichten.alsMap(c));
        m.put("feier", c.isScanFeier());
        return m;
    }

    /**
     * Wie die Stempel aussehen, so wie sie der Laden fuer die Karte
     * eingestellt hat (Kundenseite LandingController#stempelInhalte, Vorschau
     * im Editor): eigene Bilder in Reihenfolge, sonst das Symbol, dazu
     * Stempelfarbe und Stil der leeren Felder. Das Symbol kommt immer mit
     * (jede Karte hat eins); laedt ein eigenes Bild nicht, zeigt das Display
     * die schlichten Kreise.
     *
     * <p>Bilder nur mit https (der Browser des Displays laedt sie) und nur
     * bei Stempel-Typ "upload". Das Original zum Neu-Zuschneiden bleibt im
     * Editor. Ob die Farbe auf dem Grund zu sehen ist, entscheidet das Display.
     */
    static void stempelDesign(Card c, Map<String, Object> m) {
        String symbol = c.getStampPreset() == null ? "" : c.getStampPreset().strip().toLowerCase(java.util.Locale.ROOT);
        List<String> bilder = "upload".equalsIgnoreCase(c.getStampIconType()) && c.getStampIconListe() != null
                ? c.getStampIconListe().stream().filter(BildUrl::istHttps).toList()
                : List.of();
        m.put("stempelSymbol", SYMBOLE.contains(symbol) ? symbol : "coffee");
        m.put("stempelBilder", bilder);
        m.put("stempelFarbe", Farbe.oder(c.getStampColor(), STANDARD_STEMPELFARBE));
        m.put("leereStempel", "faded".equalsIgnoreCase(c.getEmptyStampStyle()) ? "faded" : "number");
    }

    @Operation(summary = "Gerade gueltiger Code als Kunden-URL",
            description = "restSekunden = Sekunden bis zum naechsten Fenster; dann neu abrufen. "
                    + "Der Code gilt bis zum Ende des folgenden Fensters.")
    @GetMapping("/code")
    public ResponseEntity<Map<String, Object>> code(@RequestParam(value = "cardId", required = false) String cardId,
                                                    Authentication auth) {
        StaffToken staff = anzeige(auth);
        String geheim = geheimwert();
        if (geheim == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, AUS);

        Shop shop = staff.getShop();
        Card card = (cardId == null ? java.util.Optional.<Card>empty() : cardRepo.findById(cardId))
                .filter(c -> c.getShop() != null && shop.getId().equals(c.getShop().getId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Karte nicht gefunden"));
        if (!card.isStamp()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Selbst-Scan geht nur mit Stempelkarten.");
        }
        if (!card.isActive()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Die Karte ist pausiert.");
        }
        if (!passt(card, shop, staff)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Die Karte gilt nicht in dieser Filiale.");
        }

        Instant jetzt = Instant.now();
        // Kurzer Code, wo moeglich (kleiner, grober QR); sonst das lange Format.
        String url = SelbstScanCode.kurz(card.getId(), staff.getKennung(), geheim, jetzt)
                .map(k -> KundenLink.selbstScanKurz(props.baseUrl(), k))
                .orElseGet(() -> KundenLink.selbstScan(props.baseUrl(), SelbstScanCode.erzeugen(
                        new SelbstScanCode.Inhalt(shop.getId(), staff.getKennung(), card.getId()), geheim, jetzt)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("url", url);
        out.put("restSekunden", SelbstScanCode.restSekunden(jetzt));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out);
    }

    @Operation(summary = "Letzter Selbst-Scan an diesem Display",
            description = "Fuer die kurze Anzeige nach einem Stempel: nr (steigt mit jedem Stempel), "
                    + "stempel (nach dem Scan), von (bis zur Praemie), voll (Karte voll geworden), "
                    + "eingeloest (Praemie gerade eingeloest, dann auch voll), "
                    + "alterMs. 204 ohne Inhalt, wenn in den letzten 30 Sekunden nichts kam. "
                    + "Keine Kundendaten. Das Display fragt alle paar Sekunden.")
    @GetMapping("/stempel")
    public ResponseEntity<Map<String, Object>> stempel(@RequestParam(value = "karte", required = false) String karte,
                                                       Authentication auth) {
        StaffToken staff = anzeige(auth);
        // Bewusst ohne Datenbank (das Display fragt alle 2 s): Laden und
        // Kennung kommen aus dem Token, gemerkt wird nur nach einem Stempel
        // mit einem Code genau dieses Displays fuer eine Karte dieses Ladens
        // (SelbstScanController, nach allen Pruefungen von /code). Fremde
        // oder unbekannte Karte = keine Meldung, wie "nichts passiert".
        Instant jetzt = Instant.now();
        AnzeigeStempelMeldung.Meldung x = karte == null ? null
                : meldung.lesen(staff.getShop().getId(), staff.getKennung(), karte, jetzt).orElse(null);
        if (x == null) {
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("nr", x.nr());
        out.put("stempel", x.stempel());
        out.put("von", x.von());
        out.put("voll", x.voll());
        out.put("eingeloest", x.eingeloest());
        out.put("alterMs", Math.max(0, Duration.between(x.wann(), jetzt).toMillis()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out);
    }

    /** Stempelkarte, und bei Ketten gueltig in der Filiale des Zugangs. */
    private static boolean passt(Card c, Shop shop, StaffToken staff) {
        return c.isStamp() && (!OrteService.kette(shop) || c.giltIn(staff.getOrtId()));
    }

    /**
     * Wie NfcController.tippen: ohne Schalter oder Cookie-Geheimwert ist
     * Selbst-Scan aus (ohne Kunden-Cookie kann /s/ niemanden erkennen).
     * Signiert wird mit dem eigenen Display-Schluessel, falls gesetzt.
     */
    private String geheimwert() {
        if (props.nfc() == null || !props.nfc().enabled()) return null;
        String g = props.nfc().cookieSecret();
        return g == null || g.isBlank() ? null : props.nfc().selbstScanGeheimwert();
    }

    private static StaffToken anzeige(Authentication auth) {
        if (auth == null || !(auth.getPrincipal() instanceof StaffTokenFilter.StaffPrincipal p)
                || !p.staff().istAnzeige()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Kein gueltiger Anzeige-Zugang");
        }
        return p.staff();
    }
}
