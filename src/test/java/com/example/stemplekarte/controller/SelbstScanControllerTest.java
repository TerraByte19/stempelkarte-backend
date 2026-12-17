package com.example.stemplekarte.controller;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.config.KundenLink;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.ScanResult;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopOrt;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.ShopOrtRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.KioskService;
import com.example.stemplekarte.service.KundenCookie;
import com.example.stemplekarte.service.SelbstScanCode;
import com.example.stemplekarte.wallet.WalletNotifier;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * GET /s/{code}: der Kunde scannt den wechselnden QR-Code am Scan-Display.
 * Gestempelt wird nur mit gueltigem Code eines noch bestehenden
 * ANZEIGE-Zugangs dieses Ladens, mit gueltigem Kunden-Cookie und nach allen
 * Regeln von Tablet (KioskService) und NFC (StempelSperren). In jedem
 * Ablehnungsfall faellt kein Stempel.
 */
class SelbstScanControllerTest {

    private static final String SECRET = "test-geheim-mindestens-32-zeichen-lang-ok";
    private static final String KUNDE = "CUST-1";
    private static final String KARTE = "CARD-1";

    private final CardRepository cards = mock(CardRepository.class);
    private final StaffTokenRepository tokens = mock(StaffTokenRepository.class);
    private final CustomerService kunden = mock(CustomerService.class);
    private final KioskService kiosk = mock(KioskService.class);
    private final WalletNotifier notifier = mock(WalletNotifier.class);
    private final ShopOrtRepository orte = mock(ShopOrtRepository.class);

    private Shop shop;
    private Card card;
    private CustomerCard cc;
    private StaffToken display;
    private StaffToken kasse;

    @BeforeEach
    void aufbau() {
        KundenLink.setze(null);
        shop = mock(Shop.class);
        when(shop.getId()).thenReturn("SHOP-1");
        when(shop.getName()).thenReturn("Cafe Test");
        when(shop.isActive()).thenReturn(true);
        when(shop.getLatitude()).thenReturn(50.1);
        when(shop.getLongitude()).thenReturn(8.6);

        card = mock(Card.class);
        when(card.getId()).thenReturn(KARTE);
        when(card.getShop()).thenReturn(shop);
        when(card.isActive()).thenReturn(true);
        when(card.isStamp()).thenReturn(true);
        when(card.getRewardText()).thenReturn("1 Kaffee gratis");
        when(card.getRewardThreshold()).thenReturn(10);
        when(card.giltIn(any())).thenReturn(true);
        when(cards.findById(KARTE)).thenReturn(Optional.of(card));

        display = StaffToken.create(shop, "Display Tresen", "ANZEIGE");
        kasse = StaffToken.create(shop, "Kasse");
        when(tokens.findByShop(shop)).thenReturn(List.of(kasse, display));

        Customer customer = mock(Customer.class);
        when(customer.getId()).thenReturn(KUNDE);
        cc = mock(CustomerCard.class);
        when(cc.getId()).thenReturn("CC-1");
        when(cc.getCustomer()).thenReturn(customer);
        when(cc.getCard()).thenReturn(card);
        when(cc.getStamps()).thenReturn(4);
        when(kunden.getOrCreateCustomerCard(KUNDE, KARTE)).thenReturn(cc);
        when(kunden.findById(KUNDE)).thenReturn(Optional.of(customer));
        when(kiosk.stempeln(any(), anyString(), any(), anyString(), any()))
                .thenReturn(new ScanResult.Stamped(cc, "ok", 0));
    }

    @AfterEach
    void aufraeumen() {
        KundenLink.setze(null);
    }

    private SelbstScanController controller(boolean nfcAn, String secret) {
        AppProperties props = new AppProperties(10, "http://localhost:8080", null, null, null,
                new AppProperties.Nfc(nfcAn, secret, 43200));
        return new SelbstScanController(cards, tokens, kunden, kiosk, notifier, props, orte);
    }

    private SelbstScanController controller() {
        return controller(true, SECRET);
    }

    private String code(StaffToken zugang, String shopId, String cardId, Instant wann, String geheim) {
        return SelbstScanCode.erzeugen(new SelbstScanCode.Inhalt(shopId, zugang.getKennung(), cardId), geheim, wann);
    }

    private String code() {
        return code(display, "SHOP-1", KARTE, Instant.now(), SECRET);
    }

    private MockHttpServletRequest mitCookie() {
        MockHttpServletResponse res = new MockHttpServletResponse();
        KundenCookie.setzen(res, KARTE, KUNDE, SECRET, false);
        String header = res.getHeader("Set-Cookie");
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/s/x");
        req.setCookies(new Cookie(KundenCookie.name(KARTE), header.substring(header.indexOf('=') + 1, header.indexOf(';'))));
        return req;
    }

    private ResponseEntity<String> scannen(String code) {
        return controller().scannen(code, mitCookie(), new MockHttpServletResponse());
    }

    private void keinStempel() {
        verify(kiosk, never()).stempeln(any(), anyString(), any(), anyString(), any());
        verify(kunden, never()).processScan(anyString(), any(), org.mockito.ArgumentMatchers.anyInt(),
                any(), any());
        verify(notifier, never()).nachStempelAenderung(any());
    }

    private void ablehnung(String text) {
        when(kiosk.stempeln(any(), anyString(), any(), anyString(), any()))
                .thenThrow(new KioskService.Ablehnung(text, null));
    }

    // ── Erfolg ────────────────────────────────────────────────────────────

    @Test
    void gueltigerCode_mitCookie_stempeltMitNameDesDisplays() {
        ResponseEntity<String> r = scannen(code());

        assertThat(r.getBody()).contains("Stempel erhalten").contains("4 von 10");
        assertThat(r.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        verify(kiosk).stempeln(eq(shop), eq("SK:CC-1"), any(), eq("Scan-Display: Display Tresen"), isNull());
        verify(notifier).nachStempelAenderung(cc);
        verify(notifier, never()).googleKarteVoll(anyString(), anyString());
    }

    @Test
    void codeAusDemVorigenFenster_giltNoch() {
        ResponseEntity<String> r = scannen(code(display, "SHOP-1", KARTE, Instant.now().minusSeconds(60), SECRET));
        assertThat(r.getBody()).contains("Stempel erhalten");
    }

    @Test
    void karteWirdVoll_googleBekommtDenAnstoss() {
        when(kiosk.stempeln(any(), anyString(), any(), anyString(), any()))
                .thenReturn(new ScanResult.Stamped(cc, "voll", 1));
        ResponseEntity<String> r = scannen(code());
        assertThat(r.getBody()).contains("Karte voll").contains("1 Kaffee gratis");
        verify(notifier).googleKarteVoll("CC-1", "1 Kaffee gratis");
    }

    @Test
    void kette_filialeKommtAusDemZugang() {
        when(shop.getTarif()).thenReturn(com.example.stemplekarte.model.Tarif.KETTE);
        ShopOrt nord = mock(ShopOrt.class);
        when(nord.isAktiv()).thenReturn(true);
        when(orte.findById("ORT-N")).thenReturn(Optional.of(nord));
        display.ort("ORT-N");

        ResponseEntity<String> r = scannen(code());

        assertThat(r.getBody()).contains("Stempel erhalten");
        verify(kiosk).stempeln(eq(shop), eq("SK:CC-1"), any(), eq("Scan-Display: Display Tresen"), eq("ORT-N"));
    }

    // ── Eigener Display-Schluessel (SELBST_SCAN_SECRET) ───────────────────

    private static final String EIGENER = "eigener-display-schluessel-mindestens-32-zeichen";

    private ResponseEntity<String> scannenMitEigenemSchluessel(String code) {
        AppProperties props = new AppProperties(10, "http://localhost:8080", null, null, null,
                new AppProperties.Nfc(true, SECRET, 43200, EIGENER));
        return new SelbstScanController(cards, tokens, kunden, kiosk, notifier, props, orte)
                .scannen(code, mitCookie(), new MockHttpServletResponse());
    }

    @Test
    void eigenerSchluessel_codeDamitStempelt_cookieBleibtBeimCookieGeheimwert() {
        // mitCookie() signiert mit SECRET: das Cookie muss weiter gelten,
        // sonst muessten alle Kunden ihre Karte neu oeffnen.
        ResponseEntity<String> r = scannenMitEigenemSchluessel(
                code(display, "SHOP-1", KARTE, Instant.now(), EIGENER));
        assertThat(r.getBody()).contains("Stempel erhalten");
        verify(kiosk).stempeln(eq(shop), eq("SK:CC-1"), any(), eq("Scan-Display: Display Tresen"), isNull());
    }

    @Test
    void eigenerSchluessel_codeMitCookieGeheimwert_giltNichtMehr() {
        nochmalScannen(scannenMitEigenemSchluessel(code()));
    }

    @Test
    void ohneEigenenSchluessel_wieBisherCookieGeheimwert() {
        AppProperties.Nfc leer = new AppProperties.Nfc(true, SECRET, 43200, "  ");
        assertThat(leer.selbstScanGeheimwert()).isEqualTo(SECRET);
        assertThat(new AppProperties.Nfc(true, SECRET, 43200).selbstScanGeheimwert()).isEqualTo(SECRET);
        assertThat(new AppProperties.Nfc(true, SECRET, 43200, EIGENER).selbstScanGeheimwert()).isEqualTo(EIGENER);
    }

    // ── Code ungueltig: immer dieselbe Seite ──────────────────────────────

    private void nochmalScannen(ResponseEntity<String> r) {
        assertThat(r.getBody()).contains("Bitte nochmal scannen");
        keinStempel();
        verify(kunden, never()).getOrCreateCustomerCard(anyString(), anyString());
    }

    @Test
    void abgelaufen() {
        nochmalScannen(scannen(code(display, "SHOP-1", KARTE, Instant.now().minusSeconds(121), SECRET)));
    }

    @Test
    void gefaelscht() {
        nochmalScannen(scannen(code(display, "SHOP-1", KARTE, Instant.now(), SECRET + "x")));
        nochmalScannen(scannen("kaputt"));
        nochmalScannen(scannen(""));
    }

    @Test
    void zugangGeloescht() {
        when(tokens.findByShop(shop)).thenReturn(List.of(kasse));
        nochmalScannen(scannen(code()));
    }

    @Test
    void rolleGeaendert() {
        display.rolle("MITARBEITER");
        nochmalScannen(scannen(code()));
    }

    @Test
    void codeMitMitarbeiterZugang_giltNicht() {
        nochmalScannen(scannen(code(kasse, "SHOP-1", KARTE, Instant.now(), SECRET)));
    }

    @Test
    void karteEinesAnderenLadens() {
        nochmalScannen(scannen(code(display, "SHOP-2", KARTE, Instant.now(), SECRET)));
    }

    @Test
    void unbekannteKarte() {
        nochmalScannen(scannen(code(display, "SHOP-1", "CARD-GIBTSNICHT", Instant.now(), SECRET)));
    }

    // ── Kunde nicht erkannt ───────────────────────────────────────────────

    @Test
    void keinCookie_ladenMitAnmeldung_anlegenKnopfUndNormalerTab() {
        ResponseEntity<String> r = controller().scannen(code(), new MockHttpServletRequest("GET", "/s/x"),
                new MockHttpServletResponse());
        assertThat(r.getBody()).contains("Noch keine Karte").contains("normalen Tab")
                .contains("http://localhost:8080/karte-neu/" + KARTE);
        keinStempel();
    }

    @Test
    void keinCookie_ladenOhneAnmeldung_keinKnopf_walletHinweis() {
        when(shop.isAnmeldungOhneMail()).thenReturn(true);
        ResponseEntity<String> r = controller().scannen(code(), new MockHttpServletRequest("GET", "/s/x"),
                new MockHttpServletResponse());
        assertThat(r.getBody()).contains("Wir erkennen dich nicht").contains("privaten Tab")
                .doesNotContain("karte-neu");
        keinStempel();
    }

    @Test
    void geloeschterKunde_cookieWirdGeloescht() {
        when(kunden.getOrCreateCustomerCard(KUNDE, KARTE)).thenThrow(new NoSuchElementException("weg"));
        MockHttpServletResponse res = new MockHttpServletResponse();
        ResponseEntity<String> r = controller().scannen(code(), mitCookie(), res);
        assertThat(r.getBody()).contains("Noch keine Karte");
        assertThat(res.getHeader("Set-Cookie")).contains(KundenCookie.name(KARTE)).contains("Max-Age=0");
        keinStempel();
    }

    @Test
    void kioskMeldetFremd_cookieWirdGeloescht() {
        when(kiosk.stempeln(any(), anyString(), any(), anyString(), any()))
                .thenThrow(new KioskService.Ablehnung("fremd", KioskService.FREMD));
        MockHttpServletResponse res = new MockHttpServletResponse();
        ResponseEntity<String> r = controller().scannen(code(), mitCookie(), res);
        assertThat(r.getBody()).contains("Noch keine Karte");
        assertThat(res.getHeader("Set-Cookie")).contains("Max-Age=0");
        verify(notifier, never()).nachStempelAenderung(any());
    }

    // ── Regeln des Tablets (KioskService) ─────────────────────────────────

    @Test
    void sperrzeit() {
        ablehnung("Nächster Stempel ab 12:00 Uhr.");
        ResponseEntity<String> r = scannen(code());
        assertThat(r.getBody()).contains("Kein Stempel").contains("12:00");
        verify(notifier, never()).nachStempelAenderung(any());
    }

    @Test
    void karteVoll() {
        ablehnung("Karte voll - 1 Kaffee gratis holst du beim Personal.");
        assertThat(scannen(code()).getBody()).contains("Kein Stempel").contains("beim Personal");
        verify(notifier, never()).nachStempelAenderung(any());
    }

    @Test
    void willkommenOffen() {
        ablehnung("Dein Willkommensgeschenk wartet - bitte beim Personal.");
        assertThat(scannen(code()).getBody()).contains("Kein Stempel").contains("Willkommensgeschenk");
        verify(notifier, never()).nachStempelAenderung(any());
    }

    // ── Sperren vor dem Stempel ───────────────────────────────────────────

    @Test
    void punktekarte() {
        when(card.isStamp()).thenReturn(false);
        when(card.isPoints()).thenReturn(true);
        ResponseEntity<String> r = scannen(code());
        assertThat(r.getBody()).doesNotContain("Stempel erhalten");
        keinStempel();
        verify(kunden, never()).getOrCreateCustomerCard(anyString(), anyString());
    }

    @Test
    void ladenPausiert() {
        when(shop.isActive()).thenReturn(false);
        assertThat(scannen(code()).getBody()).doesNotContain("Stempel erhalten");
        keinStempel();
    }

    @Test
    void testphaseVorbei() {
        when(shop.schonfristBis()).thenReturn(Instant.now().minusSeconds(60));
        assertThat(scannen(code()).getBody()).contains("Stempeln gesperrt");
        keinStempel();
    }

    @Test
    void ohneStandort() {
        when(shop.getLatitude()).thenReturn(null);
        when(shop.getLongitude()).thenReturn(null);
        when(shop.getCreatedAt()).thenReturn(Instant.parse("2026-01-01T00:00:00Z"));
        assertThat(scannen(code()).getBody()).doesNotContain("Stempel erhalten");
        keinStempel();
    }

    @Test
    void filialeAus() {
        when(shop.getTarif()).thenReturn(com.example.stemplekarte.model.Tarif.KETTE);
        ShopOrt nord = mock(ShopOrt.class);
        when(nord.isAktiv()).thenReturn(false);
        when(orte.findById("ORT-N")).thenReturn(Optional.of(nord));
        display.ort("ORT-N");
        assertThat(scannen(code()).getBody()).contains("Stempeln gesperrt");
        keinStempel();
    }

    @Test
    void karteGiltNichtInDerFiliale() {
        when(shop.getTarif()).thenReturn(com.example.stemplekarte.model.Tarif.KETTE);
        display.ort("ORT-N");
        when(card.giltIn("ORT-N")).thenReturn(false);
        assertThat(scannen(code()).getBody()).contains("Gilt hier nicht");
        keinStempel();
    }

    @Test
    void nfcAus() {
        assertThat(controller(false, SECRET).scannen(code(), mitCookie(), new MockHttpServletResponse()).getBody())
                .contains("Selbst-Scan ist abgeschaltet");
        assertThat(controller(true, "").scannen(code(), mitCookie(), new MockHttpServletResponse()).getBody())
                .contains("Selbst-Scan ist abgeschaltet");
        keinStempel();
    }

    @Test
    void headStempeltNicht() {
        MockHttpServletRequest req = mitCookie();
        req.setMethod("HEAD");
        ResponseEntity<String> r = controller().scannen(code(), req, new MockHttpServletResponse());
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        assertThat(r.getBody()).isNull();
        keinStempel();
        verify(kunden, never()).getOrCreateCustomerCard(anyString(), anyString());
    }

    @Test
    void spracheDesKunden() {
        Customer en = mock(Customer.class);
        when(en.getLanguage()).thenReturn("en");
        when(kunden.findById(KUNDE)).thenReturn(Optional.of(en));
        assertThat(scannen(code()).getBody()).contains("Stamp received");
    }

    @Test
    void abgelaufen_spracheAusParameter() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/s/x");
        req.setParameter("lang", "tr");
        assertThat(controller().scannen("kaputt", req, new MockHttpServletResponse()).getBody())
                .contains("Lütfen tekrar tara");
    }
}
