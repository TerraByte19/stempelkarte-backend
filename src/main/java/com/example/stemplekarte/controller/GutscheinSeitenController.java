package com.example.stemplekarte.controller;

import com.example.stemplekarte.controller.GuthabenSeiten.Sprache;
import com.example.stemplekarte.controller.GuthabenSeiten.StandAntwort;
import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.security.ClientIp;
import com.example.stemplekarte.service.Drossel;
import com.example.stemplekarte.service.GuthabenRegeln;
import com.example.stemplekarte.service.GuthabenService;
import com.example.stemplekarte.service.GutscheinService;
import com.example.stemplekarte.service.GutscheinService.GeschenkAnsicht;
import com.example.stemplekarte.service.GutscheinService.Grund;
import com.example.stemplekarte.service.GutscheinService.KassenAnsicht;
import com.example.stemplekarte.service.GutscheinService.LadenAnsicht;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.NoSuchElementException;
import java.util.function.Supplier;

/**
 * Die Seiten zu den Gutschein-Links (GET) und der Live-Stand der Kartenseite.
 *
 * Diese Adressen aendern nie etwas: WhatsApp, Mail-Programme und Vorschau-
 * Dienste rufen jeden Link von selbst auf. Eingeloest, gesperrt und
 * verschenkt wird nur ueber POST (GutscheinKundenController).
 *
 * Verbraucht, gesperrt, abgelaufen: 410. Unbekannt: 404. Beides als
 * freundliche Seite, nie als JSON. Der Schluessel steht im Pfad, deshalb wird
 * der Pfad nie geloggt.
 */
@Tag(name = "Gutschein (Kunde)")
@RestController
public class GutscheinSeitenController {

    private static final Logger log = LoggerFactory.getLogger(GutscheinSeitenController.class);

    /** So viele Buchungen stehen auf der Kartenseite. */
    static final int BUCHUNGEN = 5;

    private final GutscheinService gutscheine;
    private final GuthabenService guthaben;
    private final CustomerCardRepository kundenkarten;
    // Seiten werden neu geladen, im Laden teilen sich viele Kunden eine Adresse.
    private final Drossel drossel = new Drossel(300, Duration.ofMinutes(10));

    public GutscheinSeitenController(GutscheinService gutscheine, GuthabenService guthaben,
                                     CustomerCardRepository kundenkarten) {
        this.gutscheine = gutscheine;
        this.guthaben = guthaben;
        this.kundenkarten = kundenkarten;
    }

    @Operation(summary = "Seite: Guthaben behalten oder verschenken")
    @GetMapping("/g/{kassenToken}")
    public ResponseEntity<String> wahl(@PathVariable String kassenToken,
                                       @RequestParam(value = "lang", required = false) String lang,
                                       HttpServletRequest http) {
        Sprache sp = Sprache.von(lang);
        return seite(http, sp, () -> {
            KassenAnsicht a = gutscheine.ansehenKasse(kassenToken);
            return a.grund() == null ? GuthabenSeiten.wahl(sp, a, gutscheine.basis())
                    : vorbei(sp, a.grund(), a.laden(), a.gueltigBis(), "used_code", "expired_code");
        });
    }

    @Operation(summary = "Seite des Käufers: Geschenk teilen, sperren, neuer Link")
    @GetMapping("/g/verwalten/{token}")
    public ResponseEntity<String> verwalten(@PathVariable String token,
                                            @RequestParam(value = "lang", required = false) String lang,
                                            HttpServletRequest http) {
        Sprache sp = Sprache.von(lang);
        return seite(http, sp, () -> GuthabenSeiten.verwalten(sp, gutscheine.ansehenVerwaltung(token),
                gutscheine.basis()));
    }

    @Operation(summary = "Seite des Beschenkten")
    @GetMapping("/geschenk/{token}")
    public ResponseEntity<String> geschenk(@PathVariable String token,
                                           @RequestParam(value = "lang", required = false) String lang,
                                           HttpServletRequest http) {
        Sprache sp = Sprache.von(lang);
        return seite(http, sp, () -> {
            GeschenkAnsicht a = gutscheine.ansehenGeschenk(token);
            return a.grund() == null ? GuthabenSeiten.geschenk(sp, a)
                    : vorbei(sp, a.grund(), a.laden(), a.gueltigBis(), "used_gift", "expired_gift");
        });
    }

    /**
     * Stand und letzte Buchungen fuer die offene Kartenseite, Texte fertig in
     * der Sprache des Kunden. Das SSE-Ereignis "balance" sagt nur, dass sich
     * etwas geaendert hat.
     */
    @Operation(summary = "Live-Stand einer Guthabenkarte")
    @GetMapping("/api/customer/{customerId}/card/{cardId}/balance")
    public ResponseEntity<StandAntwort> stand(@PathVariable String customerId, @PathVariable String cardId) {
        CustomerCard cc = kundenkarten.findByCustomer_IdAndCard_Id(customerId, cardId)
                .filter(k -> k.getCard().isBalance())
                .orElseThrow(() -> new NoSuchElementException("Karte nicht gefunden"));
        String lang = Texts.sprache(cc.getCustomer(), cc.getCard().getShop());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(GuthabenSeiten.stand(lang, guthaben.ansicht(cc.getId(), BUCHUNGEN)
                        .orElseThrow(() -> new NoSuchElementException("Karte nicht gefunden"))));
    }

    /** Das Guthaben selbst abgelaufen ist etwas anderes als der 24-Stunden-Code: da hilft kein neuer Code. */
    private ResponseEntity<String> vorbei(Sprache sp, Grund grund, LadenAnsicht laden, LocalDate bis,
                                                 String verwendet, String abgelaufen) {
        String name = GuthabenSeiten.bdi(laden.name());
        return switch (grund) {
            case VERWENDET -> GuthabenSeiten.hinweis(410, sp, laden, verwendet, gutscheine.basis(), false, name);
            case GESPERRT -> GuthabenSeiten.hinweis(410, sp, laden, "locked", null, false);
            case ABGELAUFEN -> GuthabenSeiten.hinweis(410, sp, laden,
                    bis != null && bis.isBefore(heute()) ? "expired_gift" : abgelaufen, null, false,
                    name, GuthabenSeiten.zahl(GuthabenSeiten.datum(bis)));
        };
    }

    private static LocalDate heute() { return LocalDate.now(Clock.system(GuthabenRegeln.ZONE)); }

    private ResponseEntity<String> seite(HttpServletRequest http, Sprache sp, Supplier<ResponseEntity<String>> arbeit) {
        try {
            drossel.pruefe(ClientIp.von(http), Instant.now());
        } catch (IllegalArgumentException e) {
            return GuthabenSeiten.hinweis(429, sp, null, "busy", null, true);
        }
        try {
            return arbeit.get();
        } catch (NoSuchElementException e) {
            return GuthabenSeiten.hinweis(404, sp, null, "unknown", null, false);
        } catch (RuntimeException e) {
            log.error("[GUTSCHEIN] Seite nicht geladen", e);
            return GuthabenSeiten.hinweis(500, sp, null, "server", null, true);
        }
    }
}
