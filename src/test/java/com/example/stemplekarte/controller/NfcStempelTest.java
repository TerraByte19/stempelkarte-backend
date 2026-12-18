package com.example.stemplekarte.controller;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.ScanLog;
import com.example.stemplekarte.model.ScanResult;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.ScanLogRepository;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.KundenCookie;
import com.example.stemplekarte.service.QrPayload;
import com.example.stemplekarte.wallet.WalletNotifier;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Nagelt fest, wann das Antippen der NFC-Karte stempeln darf und wann nicht.
 *
 * Beim QR-Weg weist sich das Personal mit dem Staff-Token aus - ein Scan ohne
 * Token faellt sofort durch. Der NFC-Weg hat diesen Schutz nicht: der Tag am
 * Tresen traegt eine Adresse, die jedes Handy aufrufen kann. Alles, was
 * zwischen "echter Kunde im Laden" und "jemand ruft die Adresse auf" steht,
 * sind die hier gepruefte Cookie-Signatur und die Abklingzeit. Faellt eines
 * von beiden weg, kann sich jeder beliebig viele Stempel selbst geben.
 */
class NfcStempelTest {

    private static final String SECRET = "test-geheim-mindestens-32-zeichen-lang-ok";
    private static final String TOKEN = "abc123nfctoken";
    private static final String KUNDE = "CUST-1";
    private static final String KARTE = "CARD-1";

    // ── Aufbau ────────────────────────────────────────────────────────────

    private final CardRepository cardRepo = mock(CardRepository.class);
    private final CustomerService service = mock(CustomerService.class);
    private final WalletNotifier notifier = mock(WalletNotifier.class);
    private final ScanLogRepository scanLogRepo = mock(ScanLogRepository.class);

    private final CustomerCard cc = mock(CustomerCard.class);

    private NfcController controller(int abklingSekunden) {
        return controller(abklingSekunden, SECRET);
    }

    private NfcController controller(int abklingSekunden, String secret) {
        AppProperties props = new AppProperties(
                10, "http://localhost:8080", null, null, null,
                new AppProperties.Nfc(true, secret, abklingSekunden));

        Shop shop = mock(Shop.class);
        when(shop.getId()).thenReturn("SHOP-1");
        when(shop.getName()).thenReturn("Cafe Test");
        when(shop.isActive()).thenReturn(true);
        // Ohne Ladenort sperrt StandortPflicht das Stempeln - hier geht es
        // aber um Cookie und Abklingzeit, also Ort setzen.
        when(shop.getLatitude()).thenReturn(50.1);
        when(shop.getLongitude()).thenReturn(8.6);

        Card card = mock(Card.class);
        when(card.getId()).thenReturn(KARTE);
        when(card.getShop()).thenReturn(shop);
        when(card.isActive()).thenReturn(true);
        when(card.isPoints()).thenReturn(false);
        when(card.getRewardText()).thenReturn("1 Kaffee gratis");

        when(cardRepo.findByNfcToken(TOKEN)).thenReturn(Optional.of(card));
        when(cardRepo.findByNfcToken(anyString())).thenAnswer(a ->
                TOKEN.equals(a.getArgument(0)) ? Optional.of(card) : Optional.empty());

        Customer customer = mock(Customer.class);
        when(customer.getId()).thenReturn(KUNDE);
        when(cc.getId()).thenReturn("CC-1");
        when(cc.getCustomer()).thenReturn(customer);
        when(cc.getCard()).thenReturn(card);
        when(cc.getStamps()).thenReturn(3);

        when(service.getOrCreateCustomerCard(KUNDE, KARTE)).thenReturn(cc);
        when(service.processScan(any(QrPayload.class), any(Shop.class), anyInt()))
                .thenReturn(new ScanResult.Stamped(cc, "Stempel hinzugefuegt (3/10)", 0));

        return new NfcController(cardRepo, service, notifier, scanLogRepo, props,
                new WalletKnopf(mock(com.example.stemplekarte.repository.AppleDeviceRepository.class),
                        mock(com.example.stemplekarte.wallet.GoogleWalletService.class), props));
    }

    private MockHttpServletRequest mitCookie(String wert) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setCookies(new Cookie(KundenCookie.name(KARTE), wert));
        return req;
    }

    private String echtesCookie() {
        MockHttpServletResponse res = new MockHttpServletResponse();
        KundenCookie.setzen(res, KARTE, KUNDE, SECRET, false);
        String header = res.getHeader("Set-Cookie");
        return header.substring(header.indexOf('=') + 1, header.indexOf(';'));
    }

    // ── Tests ─────────────────────────────────────────────────────────────

    @Test
    void mitGueltigemCookieKommtDerStempelUndDerWalletPush() {
        NfcController c = controller(120);
        when(scanLogRepo.findFirstByCustomerIdAndCardIdOrderByScannedAtDesc(KUNDE, KARTE))
                .thenReturn(Optional.empty());

        ResponseEntity<String> antwort = c.tippen(TOKEN, mitCookie(echtesCookie()),
                new MockHttpServletResponse());

        assertTrue(antwort.getBody().contains("Stempel erhalten"));
        verify(service).processScan(any(QrPayload.class), any(Shop.class), anyInt());
        verify(notifier).nachStempelAenderung(cc);
    }

    @Test
    void ohneCookieGibtEsKeinenStempel() {
        NfcController c = controller(120);

        ResponseEntity<String> antwort = c.tippen(TOKEN, new MockHttpServletRequest(),
                new MockHttpServletResponse());

        assertTrue(antwort.getBody().contains("Noch keine Karte"));
        verify(service, never()).processScan(any(QrPayload.class), any(Shop.class), anyInt());
    }

    /**
     * Cookies sind im Browser frei editierbar. Wer "CUST-FREMD" eintraegt,
     * wuerde sonst auf die Karte eines anderen stempeln - oder, schlimmer,
     * reihum auf alle.
     */
    @Test
    void gefaelschteKundenIdWirdVerworfen() {
        NfcController c = controller(120);

        ResponseEntity<String> antwort = c.tippen(TOKEN,
                mitCookie("CUST-FREMD.AAAAgefaelschteSignatur"),
                new MockHttpServletResponse());

        assertTrue(antwort.getBody().contains("Noch keine Karte"));
        verify(service, never()).processScan(any(QrPayload.class), any(Shop.class), anyInt());
    }

    /**
     * Zweites Antippen direkt hinterher. Fuer Personal und Kunde sieht es
     * aus wie das erste - ohne Abklingzeit waeren es zwei Stempel.
     */
    @Test
    void zweitesAntippenInnerhalbDerAbklingzeitStempeltNicht() {
        NfcController c = controller(120);
        ScanLog vorhin = mock(ScanLog.class);
        when(vorhin.getScannedAt()).thenReturn(Instant.now().minusSeconds(10));
        when(scanLogRepo.findFirstByCustomerIdAndCardIdOrderByScannedAtDesc(KUNDE, KARTE))
                .thenReturn(Optional.of(vorhin));

        ResponseEntity<String> antwort = c.tippen(TOKEN, mitCookie(echtesCookie()),
                new MockHttpServletResponse());

        assertTrue(antwort.getBody().contains("Schon gestempelt"));
        verify(service, never()).processScan(any(QrPayload.class), any(Shop.class), anyInt());
    }

    @Test
    void nachAblaufDerAbklingzeitGehtEsWieder() {
        NfcController c = controller(120);
        ScanLog laengerHer = mock(ScanLog.class);
        when(laengerHer.getScannedAt()).thenReturn(Instant.now().minusSeconds(600));
        when(scanLogRepo.findFirstByCustomerIdAndCardIdOrderByScannedAtDesc(KUNDE, KARTE))
                .thenReturn(Optional.of(laengerHer));

        ResponseEntity<String> antwort = c.tippen(TOKEN, mitCookie(echtesCookie()),
                new MockHttpServletResponse());

        assertTrue(antwort.getBody().contains("Stempel erhalten"));
        verify(service).processScan(any(QrPayload.class), any(Shop.class), anyInt());
    }

    @Test
    void unbekannterTokenStempeltNicht() {
        NfcController c = controller(120);

        ResponseEntity<String> antwort = c.tippen("gibtesnicht", mitCookie(echtesCookie()),
                new MockHttpServletResponse());

        assertTrue(antwort.getBody().contains("Karte unbekannt"));
        verify(service, never()).processScan(any(QrPayload.class), any(Shop.class), anyInt());
    }

    /**
     * Ein stilles Set-Cookie aus einem fremden Bild-Tag wuerde dem Besucher
     * die Kunden-ID des Angreifers unterschieben: ab dann schreibt jedes
     * Antippen am Tresen die Stempel auf dessen Karte. Nur ein echter
     * Seitenaufruf darf die ID setzen.
     */
    @Test
    void nurEchterSeitenaufrufDarfDieKundenIdSetzen() {
        MockHttpServletRequest alsBild = new MockHttpServletRequest();
        alsBild.addHeader("Sec-Fetch-Dest", "image");
        assertFalse(KundenCookie.darfSetzen(alsBild));

        MockHttpServletRequest alsRahmen = new MockHttpServletRequest();
        alsRahmen.addHeader("Sec-Fetch-Dest", "iframe");
        assertFalse(KundenCookie.darfSetzen(alsRahmen));

        MockHttpServletRequest alsSeite = new MockHttpServletRequest();
        alsSeite.addHeader("Sec-Fetch-Dest", "document");
        assertTrue(KundenCookie.darfSetzen(alsSeite));

        // Alte Browser schicken den Kopf nicht - die duerfen weiter.
        assertTrue(KundenCookie.darfSetzen(new MockHttpServletRequest()));
    }

    /**
     * Die Ladenfarbe steht roh in einer CSS-Regel. Ohne Pruefung reicht
     * "red;}body{opacity:0", um die Seite der Kunden umzubauen - dieselbe
     * Luecke, die KartenseiteEscapingTest fuer die Kartenseite festhaelt.
     */
    @Test
    void ladenfarbeKannNichtAusDerCssRegelAusbrechen() {
        NfcController c = controller(120);
        when(scanLogRepo.findFirstByCustomerIdAndCardIdOrderByScannedAtDesc(KUNDE, KARTE))
                .thenReturn(Optional.empty());

        Shop boeser = cc.getCard().getShop();
        when(boeser.getColorBackground()).thenReturn("red;}body{opacity:0");
        when(boeser.getName()).thenReturn("<script>alert(1)</script>");

        String html = c.tippen(TOKEN, mitCookie(echtesCookie()),
                new MockHttpServletResponse()).getBody();

        assertFalse(html.contains("opacity:0"));
        assertFalse(html.contains("<script>alert(1)</script>"));
        assertTrue(html.contains("#3C3489"));
    }

    /** Der Kunden-Name darf nicht im Klartext im Cookie stehen koennen. */
    @Test
    void cookieTraegtKundenIdUndSignatur() {
        MockHttpServletResponse res = new MockHttpServletResponse();
        KundenCookie.setzen(res, KARTE, KUNDE, SECRET, true);
        String header = res.getHeader("Set-Cookie");

        assertTrue(header.contains("HttpOnly"), "ohne HttpOnly liest jedes Skript die Kunden-ID");
        assertTrue(header.contains("SameSite=Lax"), "ohne SameSite schickt Safari das Cookie womoeglich nicht mit");
        assertTrue(header.contains("Secure"));

        MockHttpServletRequest req = mitCookie(echtesCookie());
        assertTrue(KundenCookie.lesen(req, KARTE, SECRET).isPresent());
        assertFalse(KundenCookie.lesen(req, KARTE, "anderes-geheimnis-aber-lang-genug-32").isPresent());
    }
    /**
     * Ohne eigenen Geheimwert bleibt NFC aus. Mit einem bekannten Vorgabewert
     * waere die Signatur des Kunden-Cookies oeffentlich - jeder koennte sich
     * als fremder Kunde ausgeben.
     */
    @Test
    void ohneGeheimwert_istNfcAbgeschaltet() {
        for (String leer : new String[] {"", "   ", null}) {
            NfcController c = controller(120, leer);
            String html = c.tippen(TOKEN, mitCookie(echtesCookie()),
                    new MockHttpServletResponse()).getBody();
            org.assertj.core.api.Assertions.assertThat(html).contains("abgeschaltet");
        }
        verify(service, never()).processScan(any(QrPayload.class), any(Shop.class), anyInt());
    }
    /**
     * Ein Cookie je Karte: die Karte eines anderen Ladens darf die Zuordnung
     * dieses Ladens nicht ueberschreiben oder ersetzen.
     */
    @Test
    void cookieEinerAnderenKarte_zaehltHierNicht() {
        NfcController c = controller(120);
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setCookies(new Cookie(KundenCookie.name("CARD-ANDERER-LADEN"), echtesCookie()));

        String html = c.tippen(TOKEN, req, new MockHttpServletResponse()).getBody();

        org.assertj.core.api.Assertions.assertThat(html).contains("Noch keine Karte");
        verify(service, never()).processScan(any(QrPayload.class), any(Shop.class), anyInt());
    }

    /**
     * Von einer fremden Seite geschickt darf eine bestehende Zuordnung nicht
     * auf einen anderen Kunden umgestellt werden - sonst sammelt der Absender
     * des Links die Stempel fremder Leute.
     */
    @Test
    void fremdeSeite_darfNichtUmstellen_eigeneUndDirekteAufrufeSchon() {
        MockHttpServletRequest fremd = new MockHttpServletRequest();
        fremd.addHeader("Sec-Fetch-Site", "cross-site");
        assertFalse(KundenCookie.darfWechseln(fremd));

        for (String erlaubt : new String[] {"none", "same-origin", "same-site"}) {
            MockHttpServletRequest req = new MockHttpServletRequest();
            req.addHeader("Sec-Fetch-Site", erlaubt);
            assertTrue(KundenCookie.darfWechseln(req), erlaubt);
        }
        // Alter Browser ohne den Kopf: wie bisher.
        assertTrue(KundenCookie.darfWechseln(new MockHttpServletRequest()));
    }

    // ── Zwei Adressen: Serveradresse und Kundenadresse ──────────────────────
    // Das Handy schickt das Kunden-Cookie nur an die Adresse, die es gesetzt
    // hat. Laufen Anmeldung und Tag ueber verschiedene Adressen, kennt der
    // Tag den Kunden nie ("Noch keine Karte" in Dauerschleife).

    @org.junit.jupiter.api.AfterEach
    void kundenadresseZuruecksetzen() {
        com.example.stemplekarte.config.KundenLink.setze(null);
    }

    /** Alte Tags (Serveradresse) schicken Kunden ohne Cookie zur Kundenadresse - dort liegt es. */
    @Test
    void ohneCookie_aufServeradresse_leitetZurKundenadresseWeiter() {
        com.example.stemplekarte.config.KundenLink.setze("https://karte.test");
        NfcController c = controller(120);
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setServerName("stempelkarte-backend.onrender.com");

        ResponseEntity<String> antwort = c.tippen(TOKEN, req, new MockHttpServletResponse());

        org.assertj.core.api.Assertions.assertThat(antwort.getStatusCode().value()).isEqualTo(302);
        org.assertj.core.api.Assertions.assertThat(antwort.getHeaders().getLocation())
                .hasToString("https://karte.test/t/" + TOKEN + "?weiter=1");
        verify(service, never()).processScan(any(QrPayload.class), any(Shop.class), anyInt());
    }

    /**
     * Schleifenschutz: reicht der Hoster den Hostnamen anders durch als
     * erwartet, saehe jede Anfrage wie "Serveradresse" aus. Die Weiterleitung
     * markiert sich deshalb und passiert hoechstens einmal.
     */
    @Test
    void weiterleitungPassiertHoechstensEinmal() {
        com.example.stemplekarte.config.KundenLink.setze("https://karte.test");
        NfcController c = controller(120);
        MockHttpServletRequest erste = new MockHttpServletRequest();
        erste.setServerName("intern.render");
        ResponseEntity<String> weiter = c.tippen(TOKEN, erste, new MockHttpServletResponse());
        String ziel = weiter.getHeaders().getLocation().toString();
        org.assertj.core.api.Assertions.assertThat(ziel).startsWith("https://karte.test/t/" + TOKEN);

        MockHttpServletRequest zweite = new MockHttpServletRequest();
        zweite.setServerName("intern.render");
        zweite.setQueryString(ziel.substring(ziel.indexOf('?') + 1));
        zweite.setParameter("weiter", "1");

        ResponseEntity<String> antwort = c.tippen(TOKEN, zweite, new MockHttpServletResponse());

        org.assertj.core.api.Assertions.assertThat(antwort.getStatusCode().value()).isEqualTo(200);
        org.assertj.core.api.Assertions.assertThat(antwort.getBody()).contains("Noch keine Karte");
    }

    /** Auf der Kundenadresse selbst: keine Weiterleitung (sonst Schleife), Anlegen bleibt dort. */
    @Test
    void ohneCookie_aufKundenadresse_anlegenKnopfBleibtAufKundenadresse() {
        com.example.stemplekarte.config.KundenLink.setze("https://karte.test");
        NfcController c = controller(120);
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setServerName("karte.test");

        String html = c.tippen(TOKEN, req, new MockHttpServletResponse()).getBody();

        org.assertj.core.api.Assertions.assertThat(html).contains("Noch keine Karte");
        org.assertj.core.api.Assertions.assertThat(html).contains("href='https://karte.test/" + KARTE + "'");
        org.assertj.core.api.Assertions.assertThat(html).doesNotContain("localhost");
    }

    /** Wer sein Cookie noch von der Serveradresse hat (alte Kunden, alte Tags), stempelt dort weiter. */
    @Test
    void mitCookie_aufServeradresse_stempeltOhneWeiterleitung() {
        com.example.stemplekarte.config.KundenLink.setze("https://karte.test");
        NfcController c = controller(120);
        when(scanLogRepo.findFirstByCustomerIdAndCardIdOrderByScannedAtDesc(KUNDE, KARTE))
                .thenReturn(Optional.empty());
        MockHttpServletRequest req = mitCookie(echtesCookie());
        req.setServerName("stempelkarte-backend.onrender.com");

        ResponseEntity<String> antwort = c.tippen(TOKEN, req, new MockHttpServletResponse());

        org.assertj.core.api.Assertions.assertThat(antwort.getBody()).contains("Stempel erhalten");
    }

    // ── Laden mit "Karte ohne Anmeldung" ──────────────────────────────────
    // Ohne Cookie (privater Tab, anderer Browser, neues Handy) kennt der
    // Server den Kunden nicht. Ohne Anmeldung gibt es auch keinen Weg, ihn
    // wiederzufinden: jeder Klick auf "Karte anlegen" waere ein neuer Kunde
    // mit leerer Karte. Der NFC-Weg darf deshalb nicht zum Anlegen fuehren.

    private NfcController ohneMailController() {
        NfcController c = controller(120);
        Shop shop = cardRepo.findByNfcToken(TOKEN).orElseThrow().getShop();
        when(shop.isAnmeldungOhneMail()).thenReturn(true);
        return c;
    }

    @Test
    void ohneMailLaden_ohneCookie_keinAnlegenKnopf_sondernQrUndPrivaterTabHinweis() {
        com.example.stemplekarte.config.KundenLink.setze("https://karte.test");
        NfcController c = ohneMailController();
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setServerName("karte.test");

        String html = c.tippen(TOKEN, req, new MockHttpServletResponse()).getBody();

        org.assertj.core.api.Assertions.assertThat(html)
                .contains("Wir erkennen dich nicht")
                .contains("QR-Code")
                .contains("privaten Tab")
                .doesNotContain("Karte anlegen")
                .doesNotContain("href='https://karte.test/" + KARTE + "'");
        verify(service, never()).processScan(any(QrPayload.class), any(Shop.class), anyInt());
    }

    /** Cookie zeigt auf geloeschten Kunden: auch dann kein Anlegen ohne Anmeldung. */
    @Test
    void ohneMailLaden_cookieInsLeere_keinAnlegenKnopf() {
        NfcController c = ohneMailController();
        when(service.getOrCreateCustomerCard(KUNDE, KARTE)).thenThrow(new RuntimeException("weg"));

        String html = c.tippen(TOKEN, mitCookie(echtesCookie()), new MockHttpServletResponse()).getBody();

        org.assertj.core.api.Assertions.assertThat(html)
                .contains("Wir erkennen dich nicht")
                .doesNotContain("Karte anlegen");
    }

    /** Laden mit Anmeldung: dieselbe E-Mail bzw. Apple/Google findet die alte Karte - Knopf bleibt. */
    @Test
    void ladenMitAnmeldung_ohneCookie_anlegenKnopfBleibt() {
        NfcController c = controller(120);

        String html = c.tippen(TOKEN, new MockHttpServletRequest(), new MockHttpServletResponse()).getBody();

        org.assertj.core.api.Assertions.assertThat(html)
                .contains("Noch keine Karte")
                .contains("Karte anlegen");
    }

    @Test
    void cookieNameTraegtDieKarteUndNurHarmloseZeichen() {
        org.assertj.core.api.Assertions.assertThat(KundenCookie.name("CARD-AB12")).isEqualTo("sk_kunde_CARD-AB12");
        org.assertj.core.api.Assertions.assertThat(KundenCookie.name("CARD;=x y")).isEqualTo("sk_kunde_CARDxy");
    }

    // ── NFC-Karten je Filiale (Tarif Kette) ───────────────────────────────

    private static final String TAG_TOKEN = "filialtagtoken";
    private final com.example.stemplekarte.repository.NfcTagRepository nfcTags =
            mock(com.example.stemplekarte.repository.NfcTagRepository.class);
    private final com.example.stemplekarte.repository.ShopOrtRepository orte =
            mock(com.example.stemplekarte.repository.ShopOrtRepository.class);
    private com.example.stemplekarte.model.NfcTag tag;
    private com.example.stemplekarte.model.ShopOrt nord;
    private Card kettenKarte;

    /** Kette mit einer eingeschalteten Filiale und einer NFC-Karte dort. */
    private NfcController kettenController() {
        NfcController c = controller(120);
        kettenKarte = cardRepo.findByNfcToken(TOKEN).orElseThrow();
        Shop shop = kettenKarte.getShop();
        when(shop.getTarif()).thenReturn(com.example.stemplekarte.model.Tarif.KETTE);
        when(shop.isHauptIstFiliale()).thenReturn(true);
        nord = mock(com.example.stemplekarte.model.ShopOrt.class);
        when(nord.isAktiv()).thenReturn(true);
        when(orte.findById("ORT-N")).thenReturn(Optional.of(nord));
        when(kettenKarte.giltIn("ORT-N")).thenReturn(true);
        when(kettenKarte.giltIn(null)).thenReturn(true);
        tag = com.example.stemplekarte.model.NfcTag.create("SHOP-1", KARTE, "ORT-N", "Theke 1");
        when(nfcTags.findByToken(TAG_TOKEN)).thenReturn(Optional.of(tag));
        when(cardRepo.findById(KARTE)).thenReturn(Optional.of(kettenKarte));
        when(scanLogRepo.findFirstByCustomerIdAndCardIdOrderByScannedAtDesc(KUNDE, KARTE))
                .thenReturn(Optional.empty());
        when(service.stempelnPerNfc(any(QrPayload.class), any(Shop.class), anyInt(), anyString(), anyString()))
                .thenReturn(new ScanResult.Stamped(cc, "Stempel hinzugefuegt (3/10)", 0));
        org.springframework.test.util.ReflectionTestUtils.setField(c, "nfcTags", nfcTags);
        org.springframework.test.util.ReflectionTestUtils.setField(c, "orte", orte);
        return c;
    }

    private void keinStempel() {
        verify(service, never()).processScan(any(QrPayload.class), any(Shop.class), anyInt());
        verify(service, never()).stempelnPerNfc(any(QrPayload.class), any(Shop.class), anyInt(), any(), any());
    }

    @Test
    void nfcKarteDerFiliale_stempeltMitFilialeUndNamen() {
        NfcController c = kettenController();

        ResponseEntity<String> antwort = c.tippen(TAG_TOKEN, mitCookie(echtesCookie()),
                new MockHttpServletResponse());

        assertTrue(antwort.getBody().contains("Stempel erhalten"));
        verify(service).stempelnPerNfc(any(QrPayload.class), any(Shop.class),
                org.mockito.ArgumentMatchers.eq(1),
                org.mockito.ArgumentMatchers.eq("NFC: Theke 1"),
                org.mockito.ArgumentMatchers.eq("ORT-N"));
    }

    /**
     * Laden gesperrt (Zahlung offen): dieselbe Pruefung wie am Scanner,
     * Kunde sieht "Stempeln gesperrt". Haelt fest, dass NFC nicht an der
     * Sperre vorbeigeht (bisher ungetestet).
     */
    @Test
    void gesperrterLaden_stempeltNicht() {
        NfcController c = controller(120);
        Shop shop = cardRepo.findByNfcToken(TOKEN).orElseThrow().getShop();
        when(shop.schonfristBis()).thenReturn(java.time.Instant.now().minusSeconds(60));

        ResponseEntity<String> antwort = c.tippen(TOKEN, mitCookie(echtesCookie()),
                new MockHttpServletResponse());

        assertTrue(antwort.getBody().contains("Stempeln gesperrt"));
        keinStempel();
    }

    @Test
    void gesperrteNfcKarte_stempeltNicht() {
        NfcController c = kettenController();
        tag.setGesperrt(true);

        ResponseEntity<String> antwort = c.tippen(TAG_TOKEN, mitCookie(echtesCookie()),
                new MockHttpServletResponse());

        assertTrue(antwort.getBody().contains("NFC-Karte gesperrt"));
        keinStempel();
    }

    @Test
    void karteGiltNichtInDerFiliale_stempeltNicht() {
        NfcController c = kettenController();
        when(kettenKarte.giltIn("ORT-N")).thenReturn(false);

        ResponseEntity<String> antwort = c.tippen(TAG_TOKEN, mitCookie(echtesCookie()),
                new MockHttpServletResponse());

        assertTrue(antwort.getBody().contains("Gilt hier nicht"));
        keinStempel();
    }

    @Test
    void ausgeschalteteFiliale_stempeltNicht() {
        NfcController c = kettenController();
        when(nord.isAktiv()).thenReturn(false);

        ResponseEntity<String> antwort = c.tippen(TAG_TOKEN, mitCookie(echtesCookie()),
                new MockHttpServletResponse());

        assertTrue(antwort.getBody().contains("Stempeln gesperrt"));
        keinStempel();
    }

    /** Der alte Link je Stempelkarte zaehlt in der Kette als Hauptstandort. */
    @Test
    void alterLinkInDerKette_giltNurWennDieKarteAmHauptstandortGilt() {
        NfcController c = kettenController();
        when(kettenKarte.giltIn(null)).thenReturn(false);

        ResponseEntity<String> antwort = c.tippen(TOKEN, mitCookie(echtesCookie()),
                new MockHttpServletResponse());

        assertTrue(antwort.getBody().contains("Gilt hier nicht"));
        keinStempel();
    }

    // ── Sprache der NFC-Seiten ────────────────────────────────────────────
    // Die NFC-Seiten waren fest Deutsch, auch fuer Kunden, die ihre Karten-
    // seite laengst auf Englisch, Tuerkisch oder Arabisch umgestellt hatten.
    // Jetzt gilt dieselbe Regel wie auf Karten- und Anmeldeseite: Sprache des
    // Kunden, sonst ?lang=, sonst Deutsch. Arabisch kommt mit dir="rtl".

    /** Bekannter Kunde (per Cookie) mit gespeicherter Sprache. */
    private void kundeSpricht(String lang) {
        Customer k = mock(Customer.class);
        when(k.getId()).thenReturn(KUNDE);
        when(k.getLanguage()).thenReturn(lang);
        when(service.findById(KUNDE)).thenReturn(Optional.of(k));
    }

    private String getippt(NfcController c, MockHttpServletRequest req) {
        return c.tippen(TOKEN, req, new MockHttpServletResponse()).getBody();
    }

    @Test
    void ohneSprache_bleibtEsDeutsch_mitLtr() {
        NfcController c = controller(120);
        when(scanLogRepo.findFirstByCustomerIdAndCardIdOrderByScannedAtDesc(KUNDE, KARTE))
                .thenReturn(Optional.empty());

        String html = getippt(c, mitCookie(echtesCookie()));

        org.assertj.core.api.Assertions.assertThat(html)
                .contains("<html lang=\"de\" dir=\"ltr\">")
                .contains("Stempel erhalten");
    }

    @Test
    void kundeMitEnglisch_siehtDenStempelAufEnglisch() {
        NfcController c = controller(120);
        when(scanLogRepo.findFirstByCustomerIdAndCardIdOrderByScannedAtDesc(KUNDE, KARTE))
                .thenReturn(Optional.empty());
        when(cc.getCard().getRewardThreshold()).thenReturn(10);
        kundeSpricht("en");

        String html = getippt(c, mitCookie(echtesCookie()));

        org.assertj.core.api.Assertions.assertThat(html)
                .contains("<html lang=\"en\" dir=\"ltr\">")
                .contains("Stamp received")
                .contains("You now have 3 of 10 stamps")
                .doesNotContain("Stempel erhalten");
    }

    @Test
    void kundeMitArabisch_bekommtRtlUndArabischenText() {
        NfcController c = controller(120);
        when(scanLogRepo.findFirstByCustomerIdAndCardIdOrderByScannedAtDesc(KUNDE, KARTE))
                .thenReturn(Optional.empty());
        kundeSpricht("ar");

        String html = getippt(c, mitCookie(echtesCookie()));

        org.assertj.core.api.Assertions.assertThat(html)
                .contains("<html lang=\"ar\" dir=\"rtl\">")
                .contains(com.example.stemplekarte.i18n.Texts.t("ar", "nfc.stamped_title"))
                .doesNotContain("Stempel erhalten");
    }

    @Test
    void kundeMitTuerkisch_schonGestempeltAufTuerkisch() {
        NfcController c = controller(120);
        ScanLog vorhin = mock(ScanLog.class);
        when(vorhin.getScannedAt()).thenReturn(Instant.now().minusSeconds(10));
        when(scanLogRepo.findFirstByCustomerIdAndCardIdOrderByScannedAtDesc(KUNDE, KARTE))
                .thenReturn(Optional.of(vorhin));
        kundeSpricht("tr");

        String html = getippt(c, mitCookie(echtesCookie()));

        org.assertj.core.api.Assertions.assertThat(html)
                .contains("<html lang=\"tr\" dir=\"ltr\">")
                .contains(com.example.stemplekarte.i18n.Texts.t("tr", "nfc.cooldown_title"))
                .doesNotContain("Schon gestempelt");
    }

    /** Praemientext bleibt, wie der Laden ihn eingegeben hat - nur der Satz drumherum wechselt. */
    @Test
    void karteVoll_aufEnglisch_praemieBleibtWieEingegeben() {
        NfcController c = controller(120);
        when(scanLogRepo.findFirstByCustomerIdAndCardIdOrderByScannedAtDesc(KUNDE, KARTE))
                .thenReturn(Optional.empty());
        when(service.processScan(any(QrPayload.class), any(Shop.class), anyInt()))
                .thenReturn(new ScanResult.Stamped(cc, "voll", 1));
        kundeSpricht("en");

        String html = getippt(c, mitCookie(echtesCookie()));

        org.assertj.core.api.Assertions.assertThat(html)
                .contains("Card full!")
                .contains("1 Kaffee gratis is waiting for you.");
    }

    /** Sperrseiten vor dem Stempeln kennen den Kunden schon - auch sie in seiner Sprache. */
    @Test
    void sperrseite_auchInDerSpracheDesKunden() {
        NfcController c = controller(120);
        when(cardRepo.findByNfcToken(TOKEN).orElseThrow().isPoints()).thenReturn(true);
        kundeSpricht("en");

        String html = getippt(c, mitCookie(echtesCookie()));

        org.assertj.core.api.Assertions.assertThat(html)
                .contains("<html lang=\"en\" dir=\"ltr\">")
                .contains("Not possible here")
                .doesNotContain("Geht hier nicht");
    }

    /** Unbekanntes Handy: wie auf der Anmeldeseite waehlt ?lang= die Sprache, und der Knopf nimmt sie mit. */
    @Test
    void ohneCookie_langParameter_waehltSprache_undKnopfNimmtSieMit() {
        com.example.stemplekarte.config.KundenLink.setze("https://karte.test");
        NfcController c = controller(120);
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setServerName("karte.test");
        req.setParameter("lang", "tr");

        String html = getippt(c, req);

        org.assertj.core.api.Assertions.assertThat(html)
                .contains("<html lang=\"tr\" dir=\"ltr\">")
                .contains(com.example.stemplekarte.i18n.Texts.t("tr", "nfc.no_card_title"))
                .contains(com.example.stemplekarte.i18n.Texts.t("tr", "nfc.create_button"))
                .contains("href='https://karte.test/" + KARTE + "?lang=tr'")
                .doesNotContain("Karte anlegen");
    }

    @Test
    void unbekannteSprache_imParameter_istDeutsch() {
        NfcController c = controller(120);
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setParameter("lang", "xx\"><script>");

        String html = getippt(c, req);

        org.assertj.core.api.Assertions.assertThat(html)
                .contains("<html lang=\"de\" dir=\"ltr\">")
                .contains("Noch keine Karte")
                // Der Parameter landet nirgends (die Seite hat eigene Skripte, z. B. browserHinweis)
                .doesNotContain("xx\"").doesNotContain("\"><script>");
    }

    /** Die gespeicherte Wahl des Kunden schlaegt den Parameter. */
    @Test
    void kundenspracheHatVorrangVorLangParameter() {
        NfcController c = controller(120);
        when(scanLogRepo.findFirstByCustomerIdAndCardIdOrderByScannedAtDesc(KUNDE, KARTE))
                .thenReturn(Optional.empty());
        kundeSpricht("ar");
        MockHttpServletRequest req = mitCookie(echtesCookie());
        req.setParameter("lang", "en");

        String html = getippt(c, req);

        org.assertj.core.api.Assertions.assertThat(html).contains("<html lang=\"ar\" dir=\"rtl\">");
    }

    /** Laden "ohne Anmeldung": Verhalten wie gehabt (kein Knopf), nur uebersetzt. */
    @Test
    void ohneMailLaden_wirErkennenDichNicht_aufArabisch_ohneKnopf() {
        com.example.stemplekarte.config.KundenLink.setze("https://karte.test");
        NfcController c = ohneMailController();
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setServerName("karte.test");
        req.setParameter("lang", "ar");

        String html = getippt(c, req);

        org.assertj.core.api.Assertions.assertThat(html)
                .contains("<html lang=\"ar\" dir=\"rtl\">")
                .contains(com.example.stemplekarte.i18n.Texts.t("ar", "nfc.unknown_customer_title"))
                .contains(com.example.stemplekarte.i18n.Texts.t("ar", "nfc.unknown_customer_text"))
                // Der Hinweis auf den privaten Tab ist der Kern der Seite (1a5db2a).
                .contains("علامة التبويب الخاصة")
                .doesNotContain("privaten Tab")
                .doesNotContain("class='knopf'")
                .doesNotContain("href='https://karte.test/" + KARTE);
    }

    /** Die Weiterleitung zur Kundenadresse darf die gewaehlte Sprache nicht verlieren. */
    @Test
    void weiterleitung_nimmtLangMit() {
        com.example.stemplekarte.config.KundenLink.setze("https://karte.test");
        NfcController c = controller(120);
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setServerName("stempelkarte-backend.onrender.com");
        req.setParameter("lang", "en");

        ResponseEntity<String> antwort = c.tippen(TOKEN, req, new MockHttpServletResponse());

        org.assertj.core.api.Assertions.assertThat(antwort.getHeaders().getLocation())
                .hasToString("https://karte.test/t/" + TOKEN + "?weiter=1&lang=en");
    }

    /** Escaping unveraendert, auch in einer anderen Sprache. */
    @Test
    void escaping_bleibtAuchAufArabisch() {
        NfcController c = controller(120);
        when(scanLogRepo.findFirstByCustomerIdAndCardIdOrderByScannedAtDesc(KUNDE, KARTE))
                .thenReturn(Optional.empty());
        when(service.processScan(any(QrPayload.class), any(Shop.class), anyInt()))
                .thenReturn(new ScanResult.Stamped(cc, "voll", 1));
        when(cc.getCard().getRewardText()).thenReturn("<img src=x onerror=alert(1)>");
        Shop shop = cc.getCard().getShop();
        when(shop.getColorBackground()).thenReturn("red;}body{opacity:0");
        when(shop.getName()).thenReturn("<script>alert(1)</script>");
        kundeSpricht("ar");

        String html = getippt(c, mitCookie(echtesCookie()));

        org.assertj.core.api.Assertions.assertThat(html)
                .contains("dir=\"rtl\"")
                .doesNotContain("<img src=x")
                .doesNotContain("<script>alert(1)</script>")
                .doesNotContain("opacity:0");
    }

    /**
     * Fehlt eine Uebersetzung, setzt der Generator still Deutsch ein. Fuer die
     * NFC-Seiten soll das auffallen - und die zwei Saetze, die es auch am
     * Scanner gibt, sollen auf Deutsch dort und hier gleich bleiben.
     */
    @Test
    void nfcTexte_vollstaendigUebersetzt_undDeutschWieAmScanner() {
        var de = com.example.stemplekarte.i18n.Texts.alle("de");
        long nfcSchluessel = de.keySet().stream().filter(k -> k.startsWith("nfc.")).count();
        org.assertj.core.api.Assertions.assertThat(nfcSchluessel).isGreaterThanOrEqualTo(25);
        for (String lang : new String[] {"en", "tr", "ar"}) {
            var texte = com.example.stemplekarte.i18n.Texts.alle(lang);
            de.forEach((k, v) -> {
                if (k.startsWith("nfc.")) {
                    org.assertj.core.api.Assertions.assertThat(texte.get(k)).as(lang + "." + k).isNotEqualTo(v);
                }
            });
        }
        org.assertj.core.api.Assertions.assertThat(de.get("nfc.no_location_text"))
                .isEqualTo(com.example.stemplekarte.service.StandortPflicht.sperrText());
        org.assertj.core.api.Assertions.assertThat(de.get("nfc.wrong_branch_text"))
                .isEqualTo(com.example.stemplekarte.service.KartenGeltung.GILT_NICHT);
    }
}
