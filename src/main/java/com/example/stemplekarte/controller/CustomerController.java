package com.example.stemplekarte.controller;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Reward;
import com.example.stemplekarte.service.CardEventHub;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.PointsMath;
import com.example.stemplekarte.service.RewardService;
import com.example.stemplekarte.wallet.ApplePassService;
import com.example.stemplekarte.wallet.GoogleWalletService;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.qrcode.QRCodeWriter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;

@Tag(name = "Customer", description = "Kunden und ihre Karten")
@RestController
@RequestMapping("/api/customer")
public class CustomerController {

    private static final Logger log = LoggerFactory.getLogger(CustomerController.class);

    @Value("${stempelkarte.base-url:http://localhost:8080}")
    private String baseUrl;

    private final CustomerService customerService;
    private final CardService cardService;
    private final GoogleWalletService googleWalletService;
    private final ApplePassService applePassService;
    private final CardEventHub cardEventHub;
    private final RewardService rewardService;

    public CustomerController(CustomerService customerService,
                              CardService cardService,
                              GoogleWalletService googleWalletService,
                              ApplePassService applePassService,
                              CardEventHub cardEventHub,
                              RewardService rewardService) {
        this.customerService = customerService;
        this.cardService = cardService;
        this.googleWalletService = googleWalletService;
        this.applePassService = applePassService;
        this.cardEventHub = cardEventHub;
        this.rewardService = rewardService;
    }

    public record CreateCustomerRequest(@NotBlank String name, @Email @NotBlank String email) {}

    public record CustomerCardResponse(String customerCardId, String cardId, String cardName,
                                       String shopName, int stamps, int rewardThreshold,
                                       boolean rewardAvailable, int totalRewards,
                                       // Die Kundenseite schaltet darauf um - der
                                       // Stempelstand allein bleibt beim Freischalten 0.
                                       boolean willkommenOffen,
                                       // 10er-Karte: Rest des Pakets; sonst null.
                                       Integer paketRest) {
        static CustomerCardResponse from(CustomerCard cc) {
            return new CustomerCardResponse(
                    cc.getId(),
                    cc.getCard().getId(),
                    cc.getCard().getName(),
                    cc.getCard().getShop().getName(),
                    cc.getStamps(),
                    cc.getCard().getRewardThreshold(),
                    cc.getCard().isStamp() && cc.getStamps() >= cc.getCard().getRewardThreshold(),
                    cc.getTotalRewards(),
                    cc.isWillkommenOffen(),
                    cc.getCard().isPackage() ? cc.getPaketRest() : null
            );
        }
    }

    @Operation(summary = "Kunde anlegen oder bestehenden per E-Mail finden")
    @PostMapping
    public Map<String, String> getOrCreate(@Valid @RequestBody CreateCustomerRequest req) {
        Customer c = customerService.getOrCreate(req.name(), req.email());
        return Map.of("id", c.getId(), "name", c.getName(), "email", c.getEmail());
    }

    @Operation(summary = "Alle Karten eines Kunden abrufen")
    @GetMapping("/{customerId}/cards")
    public List<CustomerCardResponse> getCards(@PathVariable String customerId) {
        return customerService.getAllCardsOfCustomer(customerId)
                .stream().map(CustomerCardResponse::from).toList();
    }

    @Operation(summary = "Status einer bestimmten Karte des Kunden")
    @GetMapping("/{customerId}/card/{cardId}")
    public CustomerCardResponse getCard(@PathVariable String customerId,
                                        @PathVariable String cardId,
                                        HttpServletRequest request,
                                        HttpServletResponse response) {
        // no-store: das Kunden-Handy soll diesen Stand nie aus dem Browser-Cache
        // servieren - der Live-Abgleich der Karte haengt daran.
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");

        CustomerCard cc = customerService.getOrCreateCustomerCard(customerId, cardId);
        CustomerCardResponse dto = CustomerCardResponse.from(cc);

        // Mitschreiben, um seltene "Stempel kommt beim Kunden nicht an"-Faelle
        // nachvollziehen zu koennen: welcher Stand wurde geliefert, an welches Geraet.
        String gezeigt = request.getParameter("shown");   // vom Handy mitgeschickter, gerade angezeigter Stand
        String ua = request.getHeader("User-Agent");
        if (gezeigt != null && !gezeigt.equals(String.valueOf(dto.stamps()))) {
            log.info("Karten-Abgleich ABWEICHUNG: customerCard={} card={} handyZeigte={} serverHat={} ua=\"{}\"",
                    cc.getId(), cardId, gezeigt, dto.stamps(), ua);
        } else {
            log.info("Karten-Abgleich: customerCard={} card={} stamps={} ua=\"{}\"",
                    cc.getId(), cardId, dto.stamps(), ua);
        }
        return dto;
    }

    /**
     * Was die Kundenseite einer Punktekarte im Polling braucht: Stand, Ziel
     * und der Katalog mit Preisen.
     *
     * Bewusst eine eigene Route und nicht das Stempel-DTO erweitert: die
     * Stempelseite fragt ihre Route mehrmals pro Minute ab, und dort haengt
     * der Abgleich "Stempel kommt beim Kunden nicht an" dran. Die will
     * niemand mit Punktefeldern aufblaehen.
     */
    public record RewardView(String id, String name, long costPointsX100,
                             String costText, boolean bezahlbar, long fehlendX100) {}

    public record PointsCardResponse(long pointsX100, String pointsText,
                                     String zielName, long fehlendX100, String fehlendText,
                                     List<RewardView> katalog) {}

    @Operation(summary = "Punktestand und Praemien-Katalog einer Kundenkarte")
    @GetMapping("/{customerId}/card/{cardId}/points")
    public PointsCardResponse getPoints(@PathVariable String customerId,
                                        @PathVariable String cardId,
                                        HttpServletResponse response) {
        // no-store aus demselben Grund wie bei der Stempel-Route: der
        // Live-Abgleich der Karte haengt daran.
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");

        CustomerCard cc = customerService.getOrCreateCustomerCard(customerId, cardId);
        Card card = cc.getCard();
        long stand = cc.getPointsX100();

        List<Reward> katalog = rewardService.list(card);
        Reward ziel = RewardService.naechstesZiel(katalog, stand);
        long fehlend = ziel == null ? 0 : Math.max(0, ziel.getCostPointsX100() - stand);

        return new PointsCardResponse(
                stand, PointsMath.formatiere(stand),
                ziel != null ? ziel.getName() : null,
                fehlend, PointsMath.formatiere(fehlend),
                katalog.stream().map(r -> {
                    long f = Math.max(0, r.getCostPointsX100() - stand);
                    return new RewardView(r.getId(), r.getName(), r.getCostPointsX100(),
                            PointsMath.formatiere(r.getCostPointsX100()), f == 0, f);
                }).toList());
    }

    @Operation(summary = "Live-Stream des Stempelstands (SSE) fuer die offene Kartenseite",
            description = "Sendet bei jedem Scan sofort den neuen Stand. Faellt der Stream aus, "
                    + "greift auf der Seite weiterhin das Polling.")
    @GetMapping(value = "/{customerId}/card/{cardId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> stream(@PathVariable String customerId, @PathVariable String cardId) {
        // Unbekannte oder geloeschte Karte (alte Seite offen): schlichtes 404
        // OHNE Rumpf. Der allgemeine Handler antwortet mit JSON - das passt
        // nicht zu text/event-stream, Spring warf HttpMediaTypeNotAcceptable
        // samt Stacktrace ins Log (Live-Fund 12.12.). EventSource gibt bei
        // 404 von selbst auf, das Polling der Seite laeuft weiter.
        CustomerCard cc;
        try {
            cc = customerService.getOrCreateCustomerCard(customerId, cardId);
        } catch (java.util.NoSuchElementException e) {
            log.debug("SSE fuer unbekannte Karte: {}", e.getMessage());
            return ResponseEntity.notFound().build();
        } catch (IllegalArgumentException e) {
            // Guthabenkarte, die dieser Kunde nicht hat: die entsteht nie durch einen Aufruf.
            log.debug("SSE ohne Guthabenkarte: {}", e.getMessage());
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(cardEventHub.subscribe(cc.getId()));
    }

    @Operation(summary = "QR-Code als PNG fuer Stempel-Scan")
    @GetMapping(value = "/{customerId}/card/{cardId}/qr", produces = MediaType.IMAGE_PNG_VALUE)
    public byte[] qr(@PathVariable String customerId,
                     @PathVariable String cardId) throws Exception {
        customerService.getOrCreateCustomerCard(customerId, cardId);
        String landingUrl = com.example.stemplekarte.config.KundenLink.basis(baseUrl) + "/karte/" + customerId + "/" + cardId;
        var matrix = new QRCodeWriter().encode(landingUrl, BarcodeFormat.QR_CODE, 280, 280);
        var baos = new ByteArrayOutputStream();
        MatrixToImageWriter.writeToStream(matrix, "PNG", baos);
        return baos.toByteArray();
    }

    @Operation(summary = "QR-Code fuer Laden-Aushang (ohne Kunden-ID)")
    @GetMapping(value = "/card/{cardId}/qr-shop", produces = MediaType.IMAGE_PNG_VALUE)
    public byte[] shopQr(@PathVariable String cardId) throws Exception {
        cardService.getById(cardId);
        String landingUrl = com.example.stemplekarte.config.KundenLink.anmeldung(baseUrl, cardId);
        var matrix = new QRCodeWriter().encode(landingUrl, BarcodeFormat.QR_CODE, 600, 600);
        var baos = new ByteArrayOutputStream();
        MatrixToImageWriter.writeToStream(matrix, "PNG", baos);
        return baos.toByteArray();
    }

    @Operation(summary = "Google Wallet Save-Link")
    @GetMapping("/{customerId}/card/{cardId}/google-pass")
    public Map<String, String> googlePass(@PathVariable String customerId,
                                          @PathVariable String cardId) {
        customerService.getOrCreateCustomerCard(customerId, cardId);
        if (!googleWalletService.istBereit()) {
            throw new IllegalStateException("Google Service Account nicht konfiguriert.");
        }
        // Nur der Link: an Google geht erst etwas, wenn der Kunde ihn oeffnet.
        return Map.of("saveUrl", GoogleWalletService.holLink(baseUrl, customerId, cardId));
    }

    /**
     * Knopf "Zu Google Wallet" auf der Kartenseite. Erst hier, wenn der Kunde
     * die Karte wirklich dort haben will, wird sie bei Google angelegt - mit
     * dem Stand von jetzt. Danach weiter zur Speichern-Seite von Google.
     */
    @Operation(summary = "Karte bei Google anlegen und zum Speichern weiterleiten")
    @GetMapping("/{customerId}/card/{cardId}/google-wallet")
    public ResponseEntity<String> googleWallet(@PathVariable String customerId,
                                               @PathVariable String cardId,
                                               HttpServletRequest request) {
        // Spring schickt auch HEAD hierher (Link-Pruefer, Vorschau): da hat
        // niemand gedrueckt, also kein Merker und nichts an Google.
        if ("HEAD".equals(request.getMethod())) {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).build();
        }
        CustomerCard cc = null;
        try {
            cc = customerService.getOrCreateCustomerCard(customerId, cardId);
            return ResponseEntity.status(HttpStatus.FOUND)
                    .location(java.net.URI.create(googleWalletService.generateSaveUrl(cc)))
                    // Nie aus dem Zwischenspeicher: jeder Druck legt den frischen Stand ab.
                    .cacheControl(CacheControl.noStore())
                    .build();
        } catch (Exception e) {
            return googleWalletFehler(customerId, cardId, cc, e);
        }
    }

    /** Der Kunde hat einen Knopf gedrueckt, also bekommt er eine Seite und kein JSON. */
    private ResponseEntity<String> googleWalletFehler(String customerId, String cardId, CustomerCard cc, Exception e) {
        if (cc == null || e instanceof java.util.NoSuchElementException) {
            String eigene = cc != null ? Texts.sprache(cc.getCustomer(), null)
                    : customerService.findById(customerId).map(Customer::getLanguage).orElse(null);
            return LandingController.karteNichtGefunden(eigene, e);
        }
        log.error("Google Wallet: Speichern-Link nicht erstellt, kundenkarte={}", cc.getId(), e);
        String lang = Texts.sprache(cc.getCustomer(), null);
        String zurueck = "<a class='knopf' href='" + LandingController.escapeHtml(
                com.example.stemplekarte.config.KundenLink.kartenseite(baseUrl, customerId, cardId)) + "'>" + Texts.t(lang, "gw.card_link") + "</a>";
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .cacheControl(CacheControl.noStore())
                .contentType(new MediaType(MediaType.TEXT_HTML, java.nio.charset.StandardCharsets.UTF_8))
                .body(HinweisSeite.html(lang, Texts.t(lang, "signup.err_generic"),
                        Texts.t(lang, "gw.save_error_text"), null, false, zurueck));
    }

    @Operation(summary = "Apple Wallet Pass herunterladen (.pkpass)")
    @GetMapping(value = "/{customerId}/card/{cardId}/apple-pass",
            produces = "application/vnd.apple.pkpass")
    public ResponseEntity<byte[]> applePass(@PathVariable String customerId,
                                            @PathVariable String cardId) throws Exception {
        CustomerCard cc = customerService.getOrCreateCustomerCard(customerId, cardId);
        byte[] passBytes = applePassService.generatePass(cc);

        String filename = "stampit-" + cc.getCard().getShop().getName()
                .replaceAll("[^a-zA-Z0-9]", "_") + ".pkpass";

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.apple.pkpass"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + filename + "\"")
                .body(passBytes);
    }
}