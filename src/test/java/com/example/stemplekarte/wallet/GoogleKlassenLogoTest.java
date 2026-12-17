package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.service.GuthabenService;
import com.example.stemplekarte.service.GuthabenService.KartenAnsicht;
import com.example.stemplekarte.service.RewardService;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.api.client.googleapis.json.GoogleJsonError;
import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.http.HttpHeaders;
import com.google.api.client.http.HttpResponseException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * programLogo der Google-Klasse.
 *
 * Live-Fund 17.12.: neue Guthabenkarte eines Ladens ohne Logo, Google zeigte
 * "Ein Problem ist aufgetreten", im Log nur "HTTP 400". programLogo ist bei
 * LoyaltyClass Pflicht, wurde aber nur gesetzt, wenn ein Logo erreichbar war -
 * jede Guthabenkarte bekommt eine neue Klasse, deren insert dann ohne Logo
 * abgelehnt wurde. Jetzt: kein erreichbares Logo -> Ersatz-Logo von unserem
 * Server (GoogleErsatzLogo), mit Logo bleibt alles wie vorher.
 *
 * Dazu der Log-Grund: bei Guthabenkarten verbirgt er Googles Fehlertext
 * (kann die private Nachricht zitieren). Jetzt stehen reason und Feldpfad
 * dabei - die Nachricht nach wie vor nicht.
 */
@ExtendWith(OutputCaptureExtension.class)
class GoogleKlassenLogoTest {

    private static final String ZAHL = "Z".repeat(43), SEITE = "S".repeat(43);
    private static final String ECHTES_LOGO = "https://bilder.test/logo.png";

    private final GuthabenService guthaben = mock(GuthabenService.class);
    private final CustomerCardRepository repo = mock(CustomerCardRepository.class);
    private final WalletPruefstand.Leitung leitung = new WalletPruefstand.Leitung();
    private final Set<String> erreichbar = new CopyOnWriteArraySet<>();
    private GoogleWalletService google;
    private Shop shop;

    @BeforeEach
    void aufbau() {
        google = WalletPruefstand.google(leitung, repo, mock(RewardService.class), erreichbar::contains);
        google.guthabenWallet(new GuthabenWallet(guthaben));
        shop = Shop.create("logo@test.invalid", "hash", "Café Mokka", 3);
        // Klasse gibt es bei Google noch nicht: get 404, dann insert.
        leitung.klasseGet = 404;
        leitung.fehlerText = "{\"error\":{\"code\":404,\"message\":\"not found\"}}";
    }

    private CustomerCard guthabenKarte() {
        CustomerCard cc = CustomerCard.create(Customer.createOhneMail(), Card.createBalance(shop, "Guthaben", "x"));
        when(repo.findById(cc.getId())).thenReturn(Optional.of(cc));
        when(guthaben.ansicht(eq(cc.getId()), anyInt())).thenReturn(Optional.of(new KartenAnsicht(cc.getId(),
                1350, LocalDate.of(2029, 12, 31), false, "Geheime Glückwünsche", "Anna", List.of(),
                new GuthabenService.Codes(ZAHL, SEITE))));
        return cc;
    }

    private CustomerCard stempelKarte() {
        CustomerCard cc = CustomerCard.create(Customer.createOhneMail(),
                Card.create(shop, "Kaffeekarte", "x", 10, "Kaffee"));
        when(repo.findById(cc.getId())).thenReturn(Optional.of(cc));
        return cc;
    }

    private String logoDerNeuenKlasse() {
        assertThat(leitung.was()).contains("klasse:insert");
        return leitung.letzte("klasse:insert").at("/programLogo/sourceUri/uri").asText();
    }

    private static String ersatzMuster(Card card) {
        return "https://server\\.test/wallet/logo/" + card.getId() + "\\.png\\?v=[0-9a-f]{8}";
    }

    @Test
    void neueGuthabenKlasse_ohneLogo_bekommtErsatzLogo() {
        CustomerCard cc = guthabenKarte();

        google.generateSaveUrl(cc);

        String logo = logoDerNeuenKlasse();
        assertThat(logo).matches(ersatzMuster(cc.getCard()));
        // Nur die Karten-ID: keine Kundenkarte, kein Zahl- oder Seitencode.
        assertThat(logo).doesNotContain(cc.getId()).doesNotContain(ZAHL).doesNotContain(SEITE)
                .doesNotContain(cc.getCustomer().getId());
        // Danach ging auch das Objekt raus.
        assertThat(leitung.was()).contains("objekt:get");
    }

    @Test
    void neueStempelkartenKlasse_ohneLogo_bekommtErsatzLogo() {
        CustomerCard cc = stempelKarte();

        google.generateSaveUrl(cc);

        assertThat(logoDerNeuenKlasse()).matches(ersatzMuster(cc.getCard()));
    }

    @Test
    void logoNichtErreichbar_ersatzLogo() {
        CustomerCard cc = guthabenKarte();
        cc.getCard().setLogoUrl(ECHTES_LOGO);

        google.generateSaveUrl(cc);

        assertThat(logoDerNeuenKlasse()).matches(ersatzMuster(cc.getCard()));
    }

    @Test
    void mitErreichbaremLogo_dasEchte() {
        erreichbar.add(ECHTES_LOGO);
        CustomerCard guthaben = guthabenKarte();
        guthaben.getCard().setLogoUrl(ECHTES_LOGO);
        google.generateSaveUrl(guthaben);
        assertThat(logoDerNeuenKlasse()).isEqualTo(ECHTES_LOGO);

        leitung.anfragen.clear();
        CustomerCard stempel = stempelKarte();
        stempel.getCard().setLogoUrl(ECHTES_LOGO);
        google.generateSaveUrl(stempel);
        assertThat(logoDerNeuenKlasse()).isEqualTo(ECHTES_LOGO);
    }

    @Test
    void bestehendeKlasse_mitLogo_patchUnveraendert() {
        leitung.klasseGet = 200;
        erreichbar.add(ECHTES_LOGO);
        CustomerCard cc = stempelKarte();
        cc.getCard().setLogoUrl(ECHTES_LOGO);

        google.generateSaveUrl(cc);

        JsonNode patch = leitung.letzte("klasse:patch");
        assertThat(patch.at("/programLogo/sourceUri/uri").asText()).isEqualTo(ECHTES_LOGO);
        assertThat(leitung.was()).doesNotContain("klasse:insert");
    }

    @Test
    void bestehendeKlasse_logoKurzNichtErreichbar_echtesLogoBleibtStehen() {
        // Kurzer Aussetzer beim Pruefen (4 s Zeitlimit): das Ersatz-Logo
        // wuerde das echte bei allen Kunden ersetzen. Ohne programLogo im
        // patch laesst Google das vorhandene stehen.
        leitung.klasseGet = 200;
        CustomerCard cc = stempelKarte();
        cc.getCard().setLogoUrl(ECHTES_LOGO);

        google.generateSaveUrl(cc);

        assertThat(leitung.letzte("klasse:patch").has("programLogo")).isFalse();
    }

    @Test
    void bestehendeKlasse_ohneLogo_bekommtErsatzLogo() {
        leitung.klasseGet = 200;
        CustomerCard cc = stempelKarte();

        google.generateSaveUrl(cc);

        assertThat(leitung.letzte("klasse:patch").at("/programLogo/sourceUri/uri").asText())
                .matches(ersatzMuster(cc.getCard()));
    }

    @Test
    void ersatzAdresse_wechseltMitFarbe_damitGoogleNeuLaedt() {
        Card card = Card.create(shop, "Kaffeekarte", "x", 10, "Kaffee");
        card.updateColors("#102030", null, null);
        String vorher = GoogleErsatzLogo.url("https://server.test", card);
        card.updateColors("#FAC875", null, null);
        assertThat(GoogleErsatzLogo.url("https://server.test/", card))
                .isNotEqualTo(vorher)
                .startsWith("https://server.test/wallet/logo/" + card.getId() + ".png?v=");
    }

    // ── Log ─────────────────────────────────────────────────────────────

    private static final String GOOGLE_400 = """
            {"error":{"code":400,"status":"INVALID_ARGUMENT",
              "message":"Invalid value: Geheime Glückwünsche von Anna",
              "errors":[{"domain":"global","reason":"invalidArgument","location":"programLogo",
                         "message":"Geheime Glückwünsche von Anna"},
                        {"reason":"Hallo Anna wie geht es","location":"Geheime Glückwünsche"}]}}
            """;

    @Test
    void guthaben_logGrund_reasonUndFeld_aberKeineNachricht(CapturedOutput log) {
        CustomerCard cc = guthabenKarte();
        leitung.klasseInsert = 400;
        leitung.fehlerText = GOOGLE_400;

        google.generateSaveUrl(cc);

        assertThat(log.getOut()).contains("Google Wallet Fehler im Lifecycle: HTTP 400")
                .contains("status=INVALID_ARGUMENT").contains("reason=invalidArgument")
                .contains("feld=programLogo").contains("schritt=klasse")
                .doesNotContain("Geheime").doesNotContain("Anna").doesNotContain("Invalid value");
    }

    @Test
    void grund_nurBezeichner_keinFreitext() {
        GoogleJsonError fehler = new GoogleJsonError();
        fehler.setCode(400);
        fehler.setMessage("Ungültig: Anna Muster");
        GoogleJsonError.ErrorInfo info = new GoogleJsonError.ErrorInfo();
        info.setReason("required");
        info.setLocation("textModulesData[0].body");
        info.setMessage("Feld textModulesData[0].body: Anna Muster");
        GoogleJsonError.ErrorInfo frei = new GoogleJsonError.ErrorInfo();
        frei.setReason("Liebe Anna");
        frei.setLocation("Anna Muster");
        fehler.setErrors(List.of(info, frei));
        var e = new GoogleJsonResponseException(
                new HttpResponseException.Builder(400, "Bad Request", new HttpHeaders()), fehler);

        Card guthabenKarte = Card.createBalance(shop, "Guthaben", "x");
        assertThat(GoogleWalletService.grund(guthabenKarte, e))
                .isEqualTo("HTTP 400 reason=required feld=textModulesData[0].body");
        assertThat(GoogleWalletService.grund((Card) null, e)).doesNotContain("Anna");
        // Ohne Google-Antwort wie bisher nur die Fehlerart.
        assertThat(GoogleWalletService.grund(guthabenKarte, new IllegalStateException("Anna")))
                .isEqualTo("IllegalStateException");
    }
}
