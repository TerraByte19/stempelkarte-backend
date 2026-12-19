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
import com.example.stemplekarte.service.AnzeigeStempelMeldung;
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
    private final AnzeigeStempelMeldung meldung = new AnzeigeStempelMeldung();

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
        when(card.getScanNachrichten()).thenReturn(new String[8]);
        when(card.isScanFeier()).thenReturn(true);
        when(card.giltIn(any())).thenReturn(true);
        when(cards.findById(KARTE)).thenReturn(Optional.of(card));

        display = StaffToken.create(shop, "Display Tresen", "ANZEIGE");
        kasse = StaffToken.create(shop, "Kasse");
        when(tokens.findByShop(shop)).thenReturn(List.of(kasse, display));

        Customer customer = mock(Customer.class);
        when(customer.getId()).thenReturn(KUNDE);
        cc = mock(CustomerCard.class);
        when(cc.getId()).thenReturn("CC-1");
        // Wie eine echte Karte ohne Rueckmeldung von Google (Mockito gaebe false).
        when(cc.getGoogleGespeichert()).thenReturn(null);
        when(cc.getCustomer()).thenReturn(customer);
        when(cc.getCard()).thenReturn(card);
        when(cc.getStamps()).thenReturn(4);
        when(kunden.getOrCreateCustomerCard(KUNDE, KARTE)).thenReturn(cc);
        when(kunden.findById(KUNDE)).thenReturn(Optional.of(customer));
        when(kiosk.stempelnProCode(any(), anyString(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new ScanResult.Stamped(cc, "ok", 0));
    }

    @AfterEach
    void aufraeumen() {
        KundenLink.setze(null);
    }

    private SelbstScanController controller(boolean nfcAn, String secret) {
        AppProperties props = new AppProperties(10, "http://localhost:8080", null, null, null,
                new AppProperties.Nfc(nfcAn, secret, 43200));
        return new SelbstScanController(cards, tokens, kunden, kiosk, notifier, props, orte, meldung, knopf());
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
        verify(kiosk, never()).stempelnProCode(any(), anyString(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
        verify(kunden, never()).processScan(anyString(), any(), org.mockito.ArgumentMatchers.anyInt(),
                any(), any());
        verify(notifier, never()).nachStempelAenderung(any());
    }

    private void ablehnung(String text) {
        when(kiosk.stempelnProCode(any(), anyString(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenThrow(new KioskService.Ablehnung(text, null));
    }

    // ── Erfolg ────────────────────────────────────────────────────────────

    @Test
    void gueltigerCode_mitCookie_stempeltMitNameDesDisplays() {
        ResponseEntity<String> r = scannen(code());

        assertThat(r.getBody()).contains("Stempel erhalten").contains("4 von 10");
        assertThat(r.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        verify(kiosk).stempelnProCode(eq(shop), eq("SK:CC-1"), any(), eq("Scan-Display: Display Tresen"), isNull(), any(), eq(false));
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
        when(kiosk.stempelnProCode(any(), anyString(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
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
        verify(kiosk).stempelnProCode(eq(shop), eq("SK:CC-1"), any(), eq("Scan-Display: Display Tresen"), eq("ORT-N"), any(), eq(false));
    }

    // ── Eigener Display-Schluessel (SELBST_SCAN_SECRET) ───────────────────

    private static final String EIGENER = "eigener-display-schluessel-mindestens-32-zeichen";

    private ResponseEntity<String> scannenMitEigenemSchluessel(String code) {
        AppProperties props = new AppProperties(10, "http://localhost:8080", null, null, null,
                new AppProperties.Nfc(true, SECRET, 43200, EIGENER));
        return new SelbstScanController(cards, tokens, kunden, kiosk, notifier, props, orte, meldung, knopf())
                .scannen(code, mitCookie(), new MockHttpServletResponse());
    }

    @Test
    void eigenerSchluessel_codeDamitStempelt_cookieBleibtBeimCookieGeheimwert() {
        // mitCookie() signiert mit SECRET: das Cookie muss weiter gelten,
        // sonst muessten alle Kunden ihre Karte neu oeffnen.
        ResponseEntity<String> r = scannenMitEigenemSchluessel(
                code(display, "SHOP-1", KARTE, Instant.now(), EIGENER));
        assertThat(r.getBody()).contains("Stempel erhalten");
        verify(kiosk).stempelnProCode(eq(shop), eq("SK:CC-1"), any(), eq("Scan-Display: Display Tresen"), isNull(), any(), eq(false));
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

    // ── Kurzer Code (QR in Grossbuchstaben, Base32, ohne Fenster) ─────────

    private static final String KURZ_KARTE = "CARD-00C0FFEE";

    /** Dieselbe Karte unter einer ueblichen ID - nur dafuer gibt es den kurzen Code. */
    private void kurzeKarte() {
        when(card.getId()).thenReturn(KURZ_KARTE);
        when(cards.findById(KURZ_KARTE)).thenReturn(Optional.of(card));
        when(kunden.getOrCreateCustomerCard(KUNDE, KURZ_KARTE)).thenReturn(cc);
    }

    private String kurz(StaffToken zugang, Instant wann) {
        return SelbstScanCode.kurz(KURZ_KARTE, zugang.getKennung(), SECRET, wann).orElseThrow();
    }

    private ResponseEntity<String> scannenKurz(String code) {
        MockHttpServletResponse res = new MockHttpServletResponse();
        KundenCookie.setzen(res, KURZ_KARTE, KUNDE, SECRET, false);
        String header = res.getHeader("Set-Cookie");
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/S/" + code);
        req.setCookies(new Cookie(KundenCookie.name(KURZ_KARTE),
                header.substring(header.indexOf('=') + 1, header.indexOf(';'))));
        return controller().scannen(code, req, new MockHttpServletResponse());
    }

    @Test
    void kurz_gueltig_stempelt() {
        kurzeKarte();
        ResponseEntity<String> r = scannenKurz(kurz(display, Instant.now()));
        assertThat(r.getBody()).contains("Stempel erhalten");
        verify(kiosk).stempelnProCode(eq(shop), eq("SK:CC-1"), any(), eq("Scan-Display: Display Tresen"), isNull(), any(), eq(false));
    }

    private ResponseEntity<String> scannenKurzMitEigenemSchluessel(String code) {
        MockHttpServletResponse res = new MockHttpServletResponse();
        KundenCookie.setzen(res, KURZ_KARTE, KUNDE, SECRET, false);
        String header = res.getHeader("Set-Cookie");
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/S/" + code);
        req.setCookies(new Cookie(KundenCookie.name(KURZ_KARTE),
                header.substring(header.indexOf('=') + 1, header.indexOf(';'))));
        AppProperties props = new AppProperties(10, "http://localhost:8080", null, null, null,
                new AppProperties.Nfc(true, SECRET, 43200, EIGENER));
        return new SelbstScanController(cards, tokens, kunden, kiosk, notifier, props, orte, meldung, knopf())
                .scannen(code, req, new MockHttpServletResponse());
    }

    @Test
    void kurz_eigenerSchluessel_stempelt_cookieBleibtBeimCookieGeheimwert() {
        kurzeKarte();
        String c = SelbstScanCode.kurz(KURZ_KARTE, display.getKennung(), EIGENER, Instant.now()).orElseThrow();
        assertThat(scannenKurzMitEigenemSchluessel(c).getBody()).contains("Stempel erhalten");
        verify(kiosk).stempelnProCode(eq(shop), eq("SK:CC-1"), any(), eq("Scan-Display: Display Tresen"), isNull(), any(), eq(false));
    }

    @Test
    void kurz_eigenerSchluessel_codeMitCookieGeheimwert_giltNichtMehr() {
        kurzeKarte();
        nochmalScannen(scannenKurzMitEigenemSchluessel(kurz(display, Instant.now())));
    }

    @Test
    void kurz_vorigesFenster_giltNoch_grossKleinEgal() {
        kurzeKarte();
        String c = kurz(display, Instant.now().minusSeconds(60));
        assertThat(scannenKurz(c.toLowerCase()).getBody()).contains("Stempel erhalten");
    }

    @Test
    void kurz_kette_filialeKommtAusDemZugang() {
        kurzeKarte();
        when(shop.getTarif()).thenReturn(com.example.stemplekarte.model.Tarif.KETTE);
        ShopOrt nord = mock(ShopOrt.class);
        when(nord.isAktiv()).thenReturn(true);
        when(orte.findById("ORT-N")).thenReturn(Optional.of(nord));
        display.ort("ORT-N");
        assertThat(scannenKurz(kurz(display, Instant.now())).getBody()).contains("Stempel erhalten");
        verify(kiosk).stempelnProCode(eq(shop), eq("SK:CC-1"), any(), anyString(), eq("ORT-N"), any(), eq(false));
    }

    @Test
    void kurz_abgelaufenNachZweiFenstern() {
        kurzeKarte();
        nochmalScannen(scannenKurz(kurz(display, Instant.now().minusSeconds(121))));
    }

    @Test
    void kurz_gefaelscht() {
        kurzeKarte();
        String c = kurz(display, Instant.now());
        String anders = c.substring(0, 20) + (c.charAt(20) == 'A' ? 'B' : 'A') + c.substring(21);
        nochmalScannen(scannenKurz(anders));
        nochmalScannen(scannenKurz(SelbstScanCode.kurz(KURZ_KARTE, display.getKennung(), SECRET + "x",
                Instant.now()).orElseThrow()));
    }

    @Test
    void kurz_zugangGeloescht_oderKeinDisplay() {
        kurzeKarte();
        String c = kurz(display, Instant.now());
        when(tokens.findByShop(shop)).thenReturn(List.of(kasse));
        nochmalScannen(scannenKurz(c));
        nochmalScannen(scannenKurz(kurz(kasse, Instant.now())));
    }

    @Test
    void kurz_zweiDisplaysMitGleichemAnfang_keinStempel() {
        kurzeKarte();
        StaffToken zwilling = mock(StaffToken.class);
        when(zwilling.istAnzeige()).thenReturn(true);
        when(zwilling.getKennung()).thenReturn(display.getKennung().substring(0, 8) + "ffffffff");
        when(tokens.findByShop(shop)).thenReturn(List.of(kasse, display, zwilling));
        nochmalScannen(scannenKurz(kurz(display, Instant.now())));
    }

    @Test
    void kurz_karteEinesAnderenLadens_zugangPasstNicht() {
        kurzeKarte();
        Shop anderer = mock(Shop.class);
        when(anderer.getId()).thenReturn("SHOP-2");
        when(card.getShop()).thenReturn(anderer);
        when(tokens.findByShop(anderer)).thenReturn(List.of());
        nochmalScannen(scannenKurz(kurz(display, Instant.now())));
    }

    // ── Kunde nicht erkannt ───────────────────────────────────────────────

    /** Unbekanntes Handy: 302 direkt zum Anmeldeformular, nicht zwischengespeichert. */
    private static void zurAnmeldung(ResponseEntity<String> r, String ziel) {
        assertThat(r.getStatusCode().value()).isEqualTo(302);
        assertThat(r.getHeaders().getLocation()).hasToString(ziel);
        assertThat(r.getHeaders().getCacheControl()).contains("no-store");
        assertThat(r.getBody()).isNull();
    }

    @Test
    void keinCookie_direktZumAnmeldeformular() {
        ResponseEntity<String> r = controller().scannen(code(), new MockHttpServletRequest("GET", "/s/x"),
                new MockHttpServletResponse());
        zurAnmeldung(r, "http://localhost:8080/karte-neu/" + KARTE);
        keinStempel();
    }

    @Test
    void keinCookie_gewaehlteSpracheGehtMit() {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/s/x");
        req.setParameter("lang", "tr");
        ResponseEntity<String> r = controller().scannen(code(), req, new MockHttpServletResponse());
        zurAnmeldung(r, "http://localhost:8080/karte-neu/" + KARTE + "?lang=tr");
        keinStempel();
    }

    @Test
    void erkannterKunde_cookieLaeuftEinJahrNeu_auchInDerSperrzeit() {
        MockHttpServletResponse res = new MockHttpServletResponse();
        controller().scannen(code(), mitCookie(), res);
        assertThat(res.getHeaders("Set-Cookie")).hasSize(1);
        assertThat(res.getHeader("Set-Cookie")).startsWith(KundenCookie.name(KARTE) + "=" + KUNDE + ".")
                .contains("Max-Age=31536000").contains("HttpOnly").contains("SameSite=Lax");

        ablehnung("gesperrt");
        MockHttpServletResponse gesperrt = new MockHttpServletResponse();
        controller().scannen(code(), mitCookie(), gesperrt);
        assertThat(gesperrt.getHeader("Set-Cookie")).contains("Max-Age=31536000");
    }

    @Test
    void geloeschterKunde_cookieWirdGeloescht() {
        when(kunden.getOrCreateCustomerCard(KUNDE, KARTE)).thenThrow(new NoSuchElementException("weg"));
        MockHttpServletResponse res = new MockHttpServletResponse();
        ResponseEntity<String> r = controller().scannen(code(), mitCookie(), res);
        zurAnmeldung(r, "http://localhost:8080/karte-neu/" + KARTE);
        assertThat(res.getHeader("Set-Cookie")).contains(KundenCookie.name(KARTE)).contains("Max-Age=0");
        keinStempel();
    }

    @Test
    void datenbankFehler_cookieBleibt_keineAnmeldung() {
        // Ein bekannter Kunde darf bei einem kurzen Fehler nicht im Anmeldeformular landen.
        when(kunden.getOrCreateCustomerCard(KUNDE, KARTE)).thenThrow(new RuntimeException("DB weg"));
        MockHttpServletResponse res = new MockHttpServletResponse();
        ResponseEntity<String> r = controller().scannen(code(), mitCookie(), res);
        assertThat(r.getStatusCode().value()).isEqualTo(200);
        assertThat(r.getHeaders().getLocation()).isNull();
        assertThat(res.getHeaders("Set-Cookie")).noneMatch(h -> h.contains("Max-Age=0"));
        keinStempel();
    }

    @Test
    void kioskMeldetFremd_cookieWirdGeloescht() {
        when(kiosk.stempelnProCode(any(), anyString(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenThrow(new KioskService.Ablehnung("fremd", KioskService.FREMD));
        MockHttpServletResponse res = new MockHttpServletResponse();
        ResponseEntity<String> r = controller().scannen(code(), mitCookie(), res);
        zurAnmeldung(r, "http://localhost:8080/karte-neu/" + KARTE);
        assertThat(res.getHeaders("Set-Cookie")).hasSize(1);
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

    // ── Meldung ans Display (GET /api/anzeige/stempel) ────────────────────

    private Optional<AnzeigeStempelMeldung.Meldung> meldungAm(StaffToken zugang) {
        return meldung.lesen("SHOP-1", zugang.getKennung(), KARTE, Instant.now());
    }

    @Test
    void meldung_nachStempel_fuerGenauDiesesDisplay() {
        scannen(code());

        AnzeigeStempelMeldung.Meldung m = meldungAm(display).orElseThrow();
        assertThat(m.stempel()).isEqualTo(4);
        assertThat(m.von()).isEqualTo(10);
        assertThat(m.voll()).isFalse();
        assertThat(meldungAm(kasse)).isEmpty();
        assertThat(meldung.lesen("SHOP-2", display.getKennung(), KARTE, Instant.now())).isEmpty();
        assertThat(meldung.lesen("SHOP-1", display.getKennung(), "CARD-2", Instant.now())).isEmpty();
    }

    @Test
    void meldung_karteVoll_alleKreise() {
        // Karte fing nach der Praemie neu an: trotzdem "voll" zeigen.
        when(cc.getStamps()).thenReturn(0);
        when(kiosk.stempelnProCode(any(), anyString(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new ScanResult.Stamped(cc, "voll", 1));
        scannen(code());

        AnzeigeStempelMeldung.Meldung m = meldungAm(display).orElseThrow();
        assertThat(m.voll()).isTrue();
        assertThat(m.stempel()).isEqualTo(10);
        assertThat(m.von()).isEqualTo(10);
    }

    @Test
    void meldung_nichtNachAblehnung() {
        ablehnung("Nächster Stempel ab 12:00 Uhr.");
        scannen(code());
        assertThat(meldungAm(display)).isEmpty();
    }

    @Test
    void meldung_nichtOhneCookieOderMitUngueltigemCode() {
        controller().scannen(code(), new MockHttpServletRequest("GET", "/s/x"), new MockHttpServletResponse());
        scannen(code(display, "SHOP-1", KARTE, Instant.now().minusSeconds(121), SECRET));
        assertThat(meldungAm(display)).isEmpty();
    }

    @Test
    void meldung_zweiterStempel_neueNummer() {
        scannen(code());
        long erste = meldungAm(display).orElseThrow().nr();
        when(cc.getStamps()).thenReturn(5);
        scannen(code());
        AnzeigeStempelMeldung.Meldung m = meldungAm(display).orElseThrow();
        assertThat(m.nr()).isGreaterThan(erste);
        assertThat(m.stempel()).isEqualTo(5);
    }

    // ── Schalter "Darf Prämien einlösen" ──────────────────────────────────

    @Test
    void schalterAn_volleKarte_seiteSagtEingeloest() {
        display.einloesenErlauben(true);
        when(cc.getStamps()).thenReturn(0);
        when(kiosk.stempelnProCode(any(), anyString(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new ScanResult.Redeemed(cc, "eingelöst", 0));

        ResponseEntity<String> r = scannen(code());

        assertThat(r.getBody()).contains("Prämie eingelöst").contains("1 Kaffee gratis");
        verify(kiosk).stempelnProCode(eq(shop), eq("SK:CC-1"), any(), eq("Scan-Display: Display Tresen"), isNull(), any(), eq(true));
        verify(notifier).nachStempelAenderung(cc);
        verify(notifier, never()).googleKarteVoll(anyString(), anyString());
    }

    // ── Vier Momente nach dem Scan ────────────────────────────────────────

    @Test
    void nochZweiStempel_zeileMitPraemie() {
        when(cc.getStamps()).thenReturn(8);
        String body = scannen(code()).getBody();
        assertThat(body).contains("8 von 10").contains("class='bald'")
                .contains("Noch 2 Stempel! Dann gibt es 1 Kaffee gratis.");
        assertThat(body).doesNotContain("class='konfetti'");
    }

    @Test
    void nochEinStempel_zeile() {
        when(cc.getStamps()).thenReturn(9);
        assertThat(scannen(code()).getBody()).contains("Nur noch 1 Stempel! Beim nächsten Mal gibt es 1 Kaffee gratis.");
    }

    @Test
    void weitWeg_keineZeile_keinKonfetti() {
        String body = scannen(code()).getBody();
        assertThat(body).doesNotContain("class='bald'").doesNotContain("class='konfetti'").contains("✓");
    }

    @Test
    void karteVoll_pokalKonfettiUndEinloesenBeimNaechstenBesuch() {
        when(cc.getStamps()).thenReturn(0);
        when(kiosk.stempelnProCode(any(), anyString(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new ScanResult.Stamped(cc, "voll", 1));
        String body = scannen(code()).getBody();
        assertThat(body).contains("Karte voll!").contains("Löse deine Prämie beim nächsten Besuch ein.")
                .contains("zeichen gold").contains("Prämie: 1 Kaffee gratis").contains("@keyframes fallen")
                .doesNotContain("#14704a");
        AnzeigeStempelMeldung.Meldung m = meldung.lesen("SHOP-1", display.getKennung(), KARTE, Instant.now()).orElseThrow();
        assertThat(m.voll()).isTrue();
        assertThat(m.eingeloest()).isFalse();
    }

    @Test
    void eingeloest_grueneSeiteSterneUndDisplayWeissEs() {
        display.einloesenErlauben(true);
        when(cc.getStamps()).thenReturn(0);
        when(kiosk.stempelnProCode(any(), anyString(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new ScanResult.Redeemed(cc, "eingelöst", 0));
        String body = scannen(code()).getBody();
        assertThat(body).contains("Prämie eingelöst").contains("Viel Spaß mit 1 Kaffee gratis!").contains("<h1 dir=\"auto\">")
                .contains("#14704a").contains("zeichen weiss").contains("@keyframes platzen")
                .contains("0 von 10").doesNotContain("@keyframes fallen");
        AnzeigeStempelMeldung.Meldung m = meldung.lesen("SHOP-1", display.getKennung(), KARTE, Instant.now()).orElseThrow();
        assertThat(m.voll()).isTrue();
        assertThat(m.eingeloest()).isTrue();
        assertThat(m.stempel()).isEqualTo(10);
    }

    @Test
    void eigeneTexteDesLadens_undFeierAus() {
        when(cc.getStamps()).thenReturn(0);
        when(card.getScanNachrichten()).thenReturn(new String[] {null, null, null, null,
                "Geschafft <b>!", "Hol dir {praemie} morgen.", null, null});
        when(card.isScanFeier()).thenReturn(false);
        when(kiosk.stempelnProCode(any(), anyString(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new ScanResult.Stamped(cc, "voll", 1));
        String body = scannen(code()).getBody();
        assertThat(body).contains("Geschafft &lt;b&gt;!").contains("Hol dir 1 Kaffee gratis morgen.")
                .doesNotContain("class='konfetti'").contains("zeichen gold");
    }

    @Test
    void ablehnung_keinKonfetti() {
        ablehnung("Gerade schon gestempelt");
        assertThat(scannen(code()).getBody()).doesNotContain("class='konfetti'").doesNotContain("class='bald'");
    }

    // ── Karte noch nicht in der Wallet: Stempel + Knopf ───────────────────

    private final com.example.stemplekarte.repository.AppleDeviceRepository appleGeraete =
            mock(com.example.stemplekarte.repository.AppleDeviceRepository.class);
    private final com.example.stemplekarte.wallet.GoogleWalletService googleDienst =
            mock(com.example.stemplekarte.wallet.GoogleWalletService.class);

    private WalletKnopf knopf() {
        return new WalletKnopf(appleGeraete, googleDienst, new AppProperties(10, "https://x.test", null, null, null,
                new AppProperties.Nfc(true, SECRET, 120)));
    }

    private void nichtInDerWallet() {
        when(cc.getGoogleGeholt()).thenReturn(false);
        com.example.stemplekarte.model.Customer kundeObj = mock(com.example.stemplekarte.model.Customer.class);
        when(kundeObj.getId()).thenReturn("KUNDE-1");
        when(cc.getCustomer()).thenReturn(kundeObj);
        when(cc.getCard()).thenReturn(card);
        when(cc.getId()).thenReturn("CC-1");
    }

    private String scannenMit(String ua) {
        MockHttpServletRequest req = mitCookie();
        req.addHeader("User-Agent", ua);
        return controller().scannen(code(), req, new MockHttpServletResponse()).getBody();
    }

    @Test
    void ohneWallet_iphone_stempelUndAppleKnopf() {
        nichtInDerWallet();
        String body = scannenMit("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X)");
        assertThat(body).contains("Stempel erhalten").contains("class='knopf'")
                .contains("/api/customer/KUNDE-1/card/" + KARTE + "/apple-pass").contains("Apple Wallet");
        verify(kiosk).stempelnProCode(any(), anyString(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void ohneWallet_android_googleKnopf() {
        nichtInDerWallet();
        when(googleDienst.istBereit()).thenReturn(true);
        assertThat(scannenMit("Mozilla/5.0 (Linux; Android 14)")).contains("Google Wallet").doesNotContain("apple-pass");
    }

    @Test
    void ohneWallet_anderesGeraet_zurKartenseite() {
        nichtInDerWallet();
        assertThat(scannenMit("Mozilla/5.0 (Windows NT 10.0)")).contains("Karte in die Wallet holen");
    }

    @Test
    void appleWalletAngemeldet_keinKnopf() {
        nichtInDerWallet();
        when(appleGeraete.findSerialsMitGeraet(any())).thenReturn(java.util.List.of("CC-1"));
        assertThat(scannenMit("Mozilla/5.0 (iPhone)")).doesNotContain("class='knopf'");
    }

    @Test
    void googleGeholt_keinKnopf() {
        when(cc.getGoogleGeholt()).thenReturn(true);
        assertThat(scannenMit("Mozilla/5.0 (Linux; Android 14)")).doesNotContain("class='knopf'");
    }

    @Test
    void altkarte_iphoneOhneAnmeldung_knopf() {
        // Karte von vor dem Google-Merker (null), auf dem iPhone rausgenommen
        nichtInDerWallet();
        when(cc.getGoogleGeholt()).thenReturn(null);
        assertThat(scannenMit("Mozilla/5.0 (iPhone)")).contains("apple-pass");
    }

    @Test
    void googleGeholt_aberIphoneOhneAnmeldung_knopf() {
        nichtInDerWallet();
        when(cc.getGoogleGeholt()).thenReturn(true);
        assertThat(scannenMit("Mozilla/5.0 (iPhone)")).contains("apple-pass");
    }

    @Test
    void googleMeldetGespeichert_android_keinKnopf() {
        nichtInDerWallet();
        when(cc.getGoogleGespeichert()).thenReturn(true);
        assertThat(scannenMit("Mozilla/5.0 (Linux; Android 14)")).doesNotContain("class='knopf'");
    }

    @Test
    void googleMeldetGeloescht_android_knopf_obwohlGeholt() {
        nichtInDerWallet();
        when(cc.getGoogleGeholt()).thenReturn(true);
        when(cc.getGoogleGespeichert()).thenReturn(false);
        when(googleDienst.istBereit()).thenReturn(true);
        assertThat(scannenMit("Mozilla/5.0 (Linux; Android 14)")).contains("Google Wallet");
    }

    @Test
    void googleSagtLiveNichtInDerWallet_android_knopf_obwohlGeholt() {
        // Live-Fund 18.12.: Karte geholt, dann in Google Wallet geloescht -
        // Google meldet hasUsers=false, Rueckmeldung kam (noch) keine.
        nichtInDerWallet();
        when(cc.getGoogleGeholt()).thenReturn(true);
        when(googleDienst.istBereit()).thenReturn(true);
        when(googleDienst.hatNutzer(cc)).thenReturn(java.util.Optional.of(false));
        assertThat(scannenMit("Mozilla/5.0 (Linux; Android 14)")).contains("Google Wallet");
    }

    @Test
    void googleSagtLiveDrin_android_keinKnopf_obwohlRueckmeldungGeloescht() {
        nichtInDerWallet();
        when(cc.getGoogleGespeichert()).thenReturn(false);
        when(googleDienst.hatNutzer(cc)).thenReturn(java.util.Optional.of(true));
        assertThat(scannenMit("Mozilla/5.0 (Linux; Android 14)")).doesNotContain("class='knopf'");
    }

    @Test
    void googleAntwortetNicht_android_wieBisher() {
        nichtInDerWallet();
        when(cc.getGoogleGeholt()).thenReturn(true);
        when(googleDienst.hatNutzer(cc)).thenAnswer(i -> { Thread.sleep(WalletKnopf.FRAGEN_MS + 1500); return java.util.Optional.of(false); });
        long start = System.currentTimeMillis();
        assertThat(scannenMit("Mozilla/5.0 (Linux; Android 14)")).doesNotContain("class='knopf'");
        assertThat(System.currentTimeMillis() - start).isLessThan(WalletKnopf.FRAGEN_MS + 1200);
    }

    @Test
    void iphone_fragtGoogleNicht() {
        nichtInDerWallet();
        scannenMit("Mozilla/5.0 (iPhone)");
        verify(googleDienst, never()).hatNutzer(any());
    }

    @Test
    void googleMeldetGeloescht_altkarte_android_knopf() {
        nichtInDerWallet();
        when(cc.getGoogleGeholt()).thenReturn(null);
        when(cc.getGoogleGespeichert()).thenReturn(false);
        when(googleDienst.istBereit()).thenReturn(true);
        assertThat(scannenMit("Mozilla/5.0 (Linux; Android 14)")).contains("Google Wallet");
    }

    @Test
    void googleMeldetGespeichert_iphoneOhneAnmeldung_trotzdemAppleKnopf() {
        // iPhone-Zweig unveraendert: nur die Apple-Anmeldung zaehlt
        nichtInDerWallet();
        when(cc.getGoogleGespeichert()).thenReturn(true);
        assertThat(scannenMit("Mozilla/5.0 (iPhone)")).contains("apple-pass");
    }

    @Test
    void altkarte_android_keinKnopf() {
        nichtInDerWallet();
        when(cc.getGoogleGeholt()).thenReturn(null);
        assertThat(scannenMit("Mozilla/5.0 (Linux; Android 14)")).doesNotContain("class='knopf'");
    }

    @Test
    void ohneWallet_operaAufDemIphone_ueberSafari() {
        nichtInDerWallet();
        String body = scannenMit("Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) Version/18.0 OPT/5.2.0 Mobile/15E148");
        assertThat(body).contains("href='https://x.test/api/customer/KUNDE-1/card/" + KARTE + "/apple-pass'")
                .contains("Opera kann keine Wallet-Karten").contains("id='opera-ios' role='note' style='display:block")
                .contains("clipboard.writeText").doesNotContain("x-safari");
    }
}
