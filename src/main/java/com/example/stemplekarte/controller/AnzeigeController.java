package com.example.stemplekarte.controller;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.config.KundenLink;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.security.StaffTokenFilter;
import com.example.stemplekarte.service.OrteService;
import com.example.stemplekarte.service.SelbstScanCode;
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

    private final CardRepository cardRepo;
    private final AppProperties props;

    public AnzeigeController(CardRepository cardRepo, AppProperties props) {
        this.cardRepo = cardRepo;
        this.props = props;
    }

    @Operation(summary = "Stempelkarten fuer das Scan-Display",
            description = "Aktive Stempelkarten des Ladens; bei Ketten nur die, die in der Filiale des Zugangs gelten.")
    @GetMapping("/karten")
    public ResponseEntity<List<Map<String, String>>> karten(Authentication auth) {
        StaffToken staff = anzeige(auth);
        Shop shop = staff.getShop();
        List<Map<String, String>> liste = cardRepo.findByShopAndActiveTrue(shop).stream()
                .filter(c -> passt(c, shop, staff))
                .map(c -> {
                    Map<String, String> m = new LinkedHashMap<>();
                    m.put("id", c.getId());
                    m.put("name", c.getName());
                    return m;
                })
                .toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(liste);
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
        String code = SelbstScanCode.erzeugen(
                new SelbstScanCode.Inhalt(shop.getId(), staff.getKennung(), card.getId()), geheim, jetzt);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("url", KundenLink.selbstScan(props.baseUrl(), code));
        out.put("restSekunden", SelbstScanCode.restSekunden(jetzt));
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
