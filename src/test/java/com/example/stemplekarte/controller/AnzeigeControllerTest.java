package com.example.stemplekarte.controller;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.config.KundenLink;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.security.StaffTokenFilter;
import com.example.stemplekarte.service.AnzeigeStempelMeldung;
import com.example.stemplekarte.service.SelbstScanCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Endpunkte des Scan-Displays: Liste der Stempelkarten und der gerade
 * gueltige Code. Nur fuer Zugaenge mit Rolle ANZEIGE, nur eigene Karten,
 * nur Stempelkarten, und nur wenn NFC samt Geheimwert an ist.
 */
class AnzeigeControllerTest {

    private static final String SECRET = "test-geheim-mindestens-32-zeichen-lang-ok";

    private final CardRepository cards = mock(CardRepository.class);
    private final AnzeigeStempelMeldung meldung = new AnzeigeStempelMeldung();
    private Shop shop;
    private StaffToken display;
    private Card stempel;

    @BeforeEach
    void aufbau() {
        KundenLink.setze("https://karte.test");
        shop = Shop.create("a@laden.de", "HASH", "Laden A", 5);
        display = StaffToken.create(shop, "Display Tresen", "ANZEIGE");
        stempel = karte("CARD-S", shop, true, true);
        Card punkte = karte("CARD-P", shop, false, true);
        Card aus = karte("CARD-AUS", shop, true, false);
        Shop fremderLaden = Shop.create("b@laden.de", "HASH", "Laden B", 5);
        karte("CARD-F", fremderLaden, true, true);
        when(cards.findByShopAndActiveTrue(shop)).thenReturn(List.of(stempel, punkte));
        when(cards.findByShop(shop)).thenReturn(List.of(stempel, punkte, aus));
    }

    @AfterEach
    void aufraeumen() {
        KundenLink.setze(null);
    }

    private Card karte(String id, Shop laden, boolean istStempel, boolean aktiv) {
        Card c = mock(Card.class);
        when(c.getId()).thenReturn(id);
        when(c.getName()).thenReturn("Karte " + id);
        when(c.getShop()).thenReturn(laden);
        when(c.isStamp()).thenReturn(istStempel);
        when(c.isPoints()).thenReturn(!istStempel);
        when(c.isActive()).thenReturn(aktiv);
        when(c.giltIn(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(cards.findById(id)).thenReturn(Optional.of(c));
        return c;
    }

    private AnzeigeController controller(boolean nfcAn, String secret) {
        AppProperties props = new AppProperties(10, "http://localhost:8080", null, null, null,
                new AppProperties.Nfc(nfcAn, secret, 43200));
        return new AnzeigeController(cards, props, meldung);
    }

    private AnzeigeController controller() {
        return controller(true, SECRET);
    }

    private static Authentication als(StaffToken t) {
        return new UsernamePasswordAuthenticationToken(new StaffTokenFilter.StaffPrincipal(t), null, List.of());
    }

    private static void status(HttpStatus erwartet, Runnable r) {
        assertThatThrownBy(r::run).isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode()).isEqualTo(erwartet));
    }

    @Test
    void code_urlAufKundenadresse_undGueltigFuerDiesesDisplay() {
        ResponseEntity<Map<String, Object>> r = controller().code("CARD-S", als(display));
        // Erst NACH dem Aufruf: mit einem Zeitpunkt davor war der Test an
        // der Minutengrenze rot (Code schon im naechsten Fenster = "aus der Zukunft").
        Instant nachher = Instant.now();

        assertThat(r.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        String url = (String) r.getBody().get("url");
        assertThat(url).startsWith("https://karte.test/s/");
        String code = url.substring("https://karte.test/s/".length());
        assertThat(SelbstScanCode.pruefen(code, SECRET, nachher))
                .contains(new SelbstScanCode.Inhalt(shop.getId(), display.getKennung(), "CARD-S"));
        long rest = ((Number) r.getBody().get("restSekunden")).longValue();
        assertThat(rest).isBetween(1L, 60L);
    }

    @Test
    void code_mitEigenemDisplaySchluessel_signiertDamitUndNichtMitDemCookieGeheimwert() {
        String eigener = "eigener-display-schluessel-mindestens-32-zeichen";
        AppProperties props = new AppProperties(10, "http://localhost:8080", null, null, null,
                new AppProperties.Nfc(true, SECRET, 43200, eigener));
        String url = (String) new AnzeigeController(cards, props, meldung).code("CARD-S", als(display)).getBody().get("url");
        Instant nachher = Instant.now();
        String code = url.substring("https://karte.test/s/".length());

        assertThat(SelbstScanCode.pruefen(code, eigener, nachher)).isPresent();
        assertThat(SelbstScanCode.pruefen(code, SECRET, nachher)).isEmpty();
    }

    @Test
    void code_eigenerSchluesselOhneCookieGeheimwert_bleibtAus() {
        // Ohne Cookie-Geheimwert erkennt /s/ keinen Kunden - der eigene
        // Display-Schluessel allein schaltet Selbst-Scan nicht ein.
        AppProperties props = new AppProperties(10, "http://localhost:8080", null, null, null,
                new AppProperties.Nfc(true, "", 43200, "eigener-display-schluessel-mindestens-32-zeichen"));
        status(HttpStatus.BAD_REQUEST, () -> new AnzeigeController(cards, props, meldung).code("CARD-S", als(display)));
    }

    @Test
    void code_ohneEigeneKundenadresse_aufServeradresse() {
        KundenLink.setze(null);
        String url = (String) controller().code("CARD-S", als(display)).getBody().get("url");
        assertThat(url).startsWith("http://localhost:8080/s/");
    }

    @Test
    void code_kurz_ganzeAdresseInGrossbuchstaben_hoechstens61Zeichen() {
        KundenLink.setze("https://karte.stampit-app.de");
        Card kurzKarte = karte("CARD-1A2B3C4D", shop, true, true);
        when(cards.findById("CARD-1A2B3C4D")).thenReturn(Optional.of(kurzKarte));
        Instant vorher = Instant.now();
        String url = (String) controller().code("CARD-1A2B3C4D", als(display)).getBody().get("url");

        // Nur Zeichen des QR-Alphanumerik-Modus, und kurz genug fuer Version 3 (29x29) bei Stufe M.
        assertThat(url).startsWith("HTTPS://KARTE.STAMPIT-APP.DE/S/").matches("[0-9A-Z $%*+./:-]+");
        assertThat(url).hasSizeLessThanOrEqualTo(61);
        String code = url.substring("HTTPS://KARTE.STAMPIT-APP.DE/S/".length());
        assertThat(code).hasSize(SelbstScanCode.KURZ_LAENGE);
        SelbstScanCode.Ziel z = SelbstScanCode.lesen(code, SECRET, vorher).orElseThrow();
        assertThat(z.cardId()).isEqualTo("CARD-1A2B3C4D");
        assertThat(z.passt(display.getKennung())).isTrue();
    }

    @Test
    void code_fremdeOderUnbekannteKarte_404() {
        status(HttpStatus.NOT_FOUND, () -> controller().code("CARD-F", als(display)));
        status(HttpStatus.NOT_FOUND, () -> controller().code("CARD-GIBTSNICHT", als(display)));
        status(HttpStatus.NOT_FOUND, () -> controller().code(null, als(display)));
    }

    @Test
    void code_punktekarte_400() {
        status(HttpStatus.BAD_REQUEST, () -> controller().code("CARD-P", als(display)));
    }

    @Test
    void code_inaktiveKarte_400() {
        status(HttpStatus.BAD_REQUEST, () -> controller().code("CARD-AUS", als(display)));
    }

    @Test
    void code_nfcAusOderOhneGeheimwert_400() {
        status(HttpStatus.BAD_REQUEST, () -> controller(false, SECRET).code("CARD-S", als(display)));
        status(HttpStatus.BAD_REQUEST, () -> controller(true, "").code("CARD-S", als(display)));
        status(HttpStatus.BAD_REQUEST, () -> controller(true, null).code("CARD-S", als(display)));
    }

    @Test
    void code_kette_karteGiltNichtInDerFiliale_400() {
        Shop kette = mock(Shop.class);
        when(kette.getId()).thenReturn("SHOP-K");
        when(kette.getTarif()).thenReturn(com.example.stemplekarte.model.Tarif.KETTE);
        StaffToken filialDisplay = StaffToken.create(kette, "Display Nord", "ANZEIGE");
        filialDisplay.ort("ORT-N");
        Card k = karte("CARD-K", kette, true, true);
        when(k.giltIn("ORT-N")).thenReturn(false);
        status(HttpStatus.BAD_REQUEST, () -> controller().code("CARD-K", als(filialDisplay)));
    }

    @Test
    void nurRolleAnzeige() {
        StaffToken mitarbeiter = StaffToken.create(shop, "Kasse");
        status(HttpStatus.UNAUTHORIZED, () -> controller().code("CARD-S", als(mitarbeiter)));
        status(HttpStatus.UNAUTHORIZED, () -> controller().karten(als(mitarbeiter)));
        status(HttpStatus.UNAUTHORIZED, () -> controller().karten(null));
        status(HttpStatus.UNAUTHORIZED, () -> controller().stempel("CARD-S", als(mitarbeiter)));
        status(HttpStatus.UNAUTHORIZED, () -> controller().stempel("CARD-S", null));
        StaffToken tablet = StaffToken.create(shop, "Tablet", "KIOSK");
        status(HttpStatus.UNAUTHORIZED, () -> controller().stempel("CARD-S", als(tablet)));
    }

    @Test
    void karten_nurAktiveStempelkartenDesLadens() {
        ResponseEntity<List<Map<String, Object>>> r = controller().karten(als(display));
        assertThat(r.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(r.getBody()).extracting(m -> m.get("id")).containsExactly("CARD-S");
        assertThat(r.getBody().get(0)).containsEntry("name", "Karte CARD-S");
    }

    @Test
    void karten_lieferDasDesignDerKarte() {
        when(stempel.getColorBackground()).thenReturn("#5B3A29");
        when(stempel.getColorForeground()).thenReturn("#F5E6D3");
        when(stempel.getLogoUrl()).thenReturn("https://bilder.test/logo.png");
        when(stempel.getRewardThreshold()).thenReturn(10);
        when(stempel.getRewardText()).thenReturn("1 Kaffee gratis");

        Map<String, Object> k = controller().karten(als(display)).getBody().get(0);

        assertThat(k).containsEntry("farbe", "#5B3A29")
                .containsEntry("textFarbe", "#F5E6D3")
                .containsEntry("logoUrl", "https://bilder.test/logo.png")
                .containsEntry("kuerzel", "LA")
                .containsEntry("ladenName", "Laden A")
                .containsEntry("stempel", 10)
                .containsEntry("praemie", "1 Kaffee gratis");
        // Nur Name und Design - nichts, was das Display nicht braucht.
        assertThat(k.keySet()).containsExactly(
                "id", "name", "farbe", "textFarbe", "logoUrl", "kuerzel", "ladenName", "stempel", "praemie",
                "stempelSymbol", "stempelBilder", "stempelFarbe", "leereStempel", "nachrichten", "feier");
    }

    @Test
    void karten_stempelWieAufDerKarte_symbol() {
        when(stempel.getStampIconType()).thenReturn("preset");
        when(stempel.getStampPreset()).thenReturn("heart");
        when(stempel.getStampColor()).thenReturn("#E74C3C");
        when(stempel.getEmptyStampStyle()).thenReturn("faded");
        // Bilder an der Karte, aber Typ Symbol: die Bilder gelten nicht.
        when(stempel.getStampIconListe()).thenReturn(List.of("https://bilder.test/stempel.png"));

        Map<String, Object> k = controller().karten(als(display)).getBody().get(0);

        assertThat(k).containsEntry("stempelSymbol", "heart")
                .containsEntry("stempelBilder", List.of())
                .containsEntry("stempelFarbe", "#E74C3C")
                .containsEntry("leereStempel", "faded");
    }

    @Test
    void karten_stempelWieAufDerKarte_eigeneBilderNurHttps_ohneOriginal() {
        when(stempel.getStampIconType()).thenReturn("upload");
        when(stempel.getStampPreset()).thenReturn("star");
        when(stempel.getStampIconListe()).thenReturn(List.of(
                "https://bilder.test/eins.png", "http://bilder.test/zwei.png",
                "javascript:alert(1)", "https://bilder.test/drei.png"));
        when(stempel.getStampIconOriginalUrl()).thenReturn("https://bilder.test/original.png");

        Map<String, Object> k = controller().karten(als(display)).getBody().get(0);

        assertThat(k).containsEntry("stempelBilder",
                        List.of("https://bilder.test/eins.png", "https://bilder.test/drei.png"))
                // Das Symbol der Karte kommt trotzdem mit.
                .containsEntry("stempelSymbol", "star");
        assertThat(k.values()).doesNotContain("https://bilder.test/original.png");
    }

    @Test
    void karten_stempel_rueckfaelle() {
        // Mock ohne Werte = alte Karte: Tasse, Standardfarbe, Zahlen in den leeren Feldern.
        Map<String, Object> k = controller().karten(als(display)).getBody().get(0);
        assertThat(k).containsEntry("stempelSymbol", "coffee")
                .containsEntry("stempelBilder", List.of())
                .containsEntry("stempelFarbe", "#6F4E37")
                .containsEntry("leereStempel", "number");

        // Unbekanntes Symbol, kaputte Farbe, unbekannter Stil, Typ upload ohne Bilder.
        when(stempel.getStampIconType()).thenReturn("upload");
        when(stempel.getStampIconListe()).thenReturn(List.of());
        when(stempel.getStampPreset()).thenReturn("<script>");
        when(stempel.getStampColor()).thenReturn("rot");
        when(stempel.getEmptyStampStyle()).thenReturn("bunt");
        k = controller().karten(als(display)).getBody().get(0);
        assertThat(k).containsEntry("stempelSymbol", "coffee")
                .containsEntry("stempelBilder", List.of())
                .containsEntry("stempelFarbe", "#6F4E37")
                .containsEntry("leereStempel", "number");

        // Gross geschrieben und mit Leerzeichen aus alten Daten.
        when(stempel.getStampPreset()).thenReturn(" Star ");
        when(stempel.getEmptyStampStyle()).thenReturn("FADED");
        k = controller().karten(als(display)).getBody().get(0);
        assertThat(k).containsEntry("stempelSymbol", "star").containsEntry("leereStempel", "faded");
    }

    @Test
    void karten_design_rueckfaelle() {
        // Kein Karten-Logo: das des Ladens (wie Kundenseite); kaputte Farbe: Standard.
        shop.update(null, "https://bilder.test/laden.png", null, null, null);
        when(stempel.getColorForeground()).thenReturn(" kaputt");
        when(stempel.getWalletName()).thenReturn("Laden A Nord");
        Map<String, Object> k = controller().karten(als(display)).getBody().get(0);
        assertThat(k).containsEntry("logoUrl", "https://bilder.test/laden.png")
                .containsEntry("textFarbe", "#FFFFFF")
                .containsEntry("ladenName", "Laden A Nord")
                .containsEntry("praemie", "");
        assertThat((String) k.get("farbe")).matches("#[0-9A-Fa-f]{6}");
    }

    @Test
    void karten_logoNurMitHttps() {
        when(stempel.getLogoUrl()).thenReturn("http://bilder.test/logo.png");
        assertThat(controller().karten(als(display)).getBody().get(0)).containsEntry("logoUrl", "");
        when(stempel.getLogoUrl()).thenReturn("javascript:alert(1)");
        assertThat(controller().karten(als(display)).getBody().get(0)).containsEntry("logoUrl", "");
    }

    @Test
    void karten_kette_nurWasInDerFilialeGilt() {
        Shop kette = mock(Shop.class);
        when(kette.getId()).thenReturn("SHOP-K");
        when(kette.getTarif()).thenReturn(com.example.stemplekarte.model.Tarif.KETTE);
        StaffToken filialDisplay = StaffToken.create(kette, "Display Nord", "ANZEIGE");
        filialDisplay.ort("ORT-N");
        Card gilt = karte("CARD-K1", kette, true, true);
        Card giltNicht = karte("CARD-K2", kette, true, true);
        when(giltNicht.giltIn("ORT-N")).thenReturn(false);
        when(cards.findByShopAndActiveTrue(kette)).thenReturn(List.of(gilt, giltNicht));

        assertThat(controller().karten(als(filialDisplay)).getBody())
                .extracting(m -> m.get("id")).containsExactly("CARD-K1");
    }

    // ── Letzter Stempel (GET /api/anzeige/stempel) ────────────────────────

    @Test
    void stempel_ohneMeldung_204() {
        ResponseEntity<Map<String, Object>> r = controller().stempel("CARD-S", als(display));
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(r.getBody()).isNull();
        assertThat(r.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        assertThat(controller().stempel(null, als(display)).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    void stempel_nachScan_nurZahlen() {
        meldung.merken(shop.getId(), display.getKennung(), "CARD-S", 5, 8, false, Instant.now().minusSeconds(1));

        ResponseEntity<Map<String, Object>> r = controller().stempel("CARD-S", als(display));

        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(r.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        Map<String, Object> m = r.getBody();
        assertThat(m.keySet()).containsExactly("nr", "stempel", "von", "voll", "eingeloest", "alterMs");
        assertThat(m).containsEntry("stempel", 5).containsEntry("von", 8).containsEntry("voll", false);
        assertThat(((Number) m.get("alterMs")).longValue()).isBetween(1000L, 5000L);
        // Keine Datenbank: das Display fragt alle 2 Sekunden.
        org.mockito.Mockito.verifyNoInteractions(cards);
    }

    @Test
    void stempel_anderesDisplay_andererLaden_andereKarte_sehenNichts() {
        meldung.merken(shop.getId(), display.getKennung(), "CARD-S", 5, 8, false, Instant.now());

        StaffToken zweitesDisplay = StaffToken.create(shop, "Display Fenster", "ANZEIGE");
        StaffToken fremdesDisplay = StaffToken.create(Shop.create("c@laden.de", "HASH", "Laden C", 5),
                "Display", "ANZEIGE");
        assertThat(controller().stempel("CARD-S", als(zweitesDisplay)).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(controller().stempel("CARD-S", als(fremdesDisplay)).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(controller().stempel("CARD-F", als(display)).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(controller().stempel("CARD-S", als(display)).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void stempel_nach30Sekunden_weg() {
        meldung.merken(shop.getId(), display.getKennung(), "CARD-S", 5, 8, false, Instant.now().minusSeconds(31));
        assertThat(controller().stempel("CARD-S", als(display)).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }
}
