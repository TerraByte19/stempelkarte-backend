package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.controller.AppleWalletWebService;
import com.example.stemplekarte.model.AppleDeviceRegistration;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.WalletGrabstein;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.WalletGrabsteinRepository;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.RewardService;
import de.brendamour.jpasskit.PKField;
import de.brendamour.jpasskit.PKPass;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Der ungueltige Pass und der Weg dahin, ohne Datenbank.
 *
 * Festgenagelt wird: der Pass ist voided, ohne QR-Code, grau, mit Hinweis
 * in der Sprache des Kunden, und traegt Seriennummer, webServiceURL und den
 * Token des iPhones unveraendert (sonst verwirft iOS das Update). Der
 * Webdienst erkennt eine geloeschte Karte am Grabstein: Anmeldung per Hash,
 * Poll-Liste genau einmal, Abruf liefert den ungueltigen Pass. Nach dem
 * Loeschen geht je Karte EIN Push an deren Geraete, Google bekommt EXPIRED.
 *
 * Vorher antwortete der Webdienst fuer eine geloeschte Karte mit 401 - das
 * iPhone behielt den alten, scheinbar gueltigen Pass.
 */
class EntwertetPassTest {

    private static final String BASE = "https://api.test";
    private static final String TOKEN = "0123456789abcdef0123456789abcdef";

    private ApplePassService pass;

    @BeforeEach
    void aufbau() {
        AppProperties props = mock(AppProperties.class);
        when(props.baseUrl()).thenReturn(BASE);
        when(props.apple()).thenReturn(
                new AppProperties.Apple("pass.test.karte", "TEAM", "Org", null, null, null, null, null));
        pass = new ApplePassService(props, mock(PassTemplateGenerator.class), mock(RewardService.class));
    }

    private static String wert(List<PKField> felder, String key) {
        return felder.stream().filter(f -> key.equals(f.getKey()))
                .map(f -> String.valueOf(f.getValue())).findFirst().orElse(null);
    }

    @Test
    void pass_istVoided_ohneQr_grau_gleicheKennungen() throws Exception {
        PKPass p = pass.entwertetPass("CC-1", TOKEN, "de", "Café Mokka", "Kaffeekarte");

        assertThat(p.isVoided()).isTrue();
        assertThat(p.getBarcodes()).isNullOrEmpty();
        assertThat(p.getLocations()).isNullOrEmpty();
        assertThat(p.getSerialNumber()).isEqualTo("CC-1");
        assertThat(p.getPassTypeIdentifier()).isEqualTo("pass.test.karte");
        assertThat(p.getAuthenticationToken()).isEqualTo(TOKEN);
        assertThat(p.getWebServiceURL().toString()).isEqualTo(BASE + "/wallet/");
        assertThat(p.getBackgroundColor()).isEqualTo("rgb(99,99,102)");
        assertThat(p.getLogoText()).isEqualTo("Café Mokka");
        assertThat(p.getDescription()).isEqualTo("Kaffeekarte");
        assertThat(wert(p.getStoreCard().getPrimaryFields(), "ungueltig")).isEqualTo("Nicht mehr gültig");
        assertThat(wert(p.getStoreCard().getBackFields(), "ungueltig-hinweis"))
                .isEqualTo("Diese Karte ist nicht mehr gültig. Du kannst sie aus deiner Wallet entfernen.");
        // Still: kein Feld klingelt.
        assertThat(p.getStoreCard().getPrimaryFields()).allMatch(f -> f.getChangeMessage() == null);
    }

    @Test
    void weisseSchriftAufGrau_lesbar_mindestens4komma5zu1() throws Exception {
        PKPass p = pass.entwertetPass("CC-1", TOKEN, "de", "Café Mokka", "Kaffeekarte");
        double grund = leuchtdichte(p.getBackgroundColor());
        // Vorher #8E8E93: nur 3,3:1 - zu blass zum Lesen.
        assertThat(kontrast(leuchtdichte(p.getForegroundColor()), grund)).isGreaterThanOrEqualTo(4.5);
        assertThat(kontrast(leuchtdichte(p.getLabelColor()), grund)).isGreaterThanOrEqualTo(4.5);
    }

    /** Relative Leuchtdichte nach WCAG 2 aus "rgb(r,g,b)". */
    private static double leuchtdichte(String rgb) {
        String[] t = rgb.replaceAll("[^0-9,]", "").split(",");
        double[] k = new double[3];
        for (int i = 0; i < 3; i++) {
            double c = Integer.parseInt(t[i]) / 255.0;
            k[i] = c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * k[0] + 0.7152 * k[1] + 0.0722 * k[2];
    }

    private static double kontrast(double a, double b) {
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    @Test
    void pass_inSpracheDesKunden() throws Exception {
        assertThat(wert(pass.entwertetPass("CC-1", TOKEN, "en", "L", "K").getStoreCard().getPrimaryFields(), "ungueltig"))
                .isEqualTo("No longer valid");
        assertThat(wert(pass.entwertetPass("CC-1", TOKEN, "tr", "L", "K").getStoreCard().getPrimaryFields(), "ungueltig"))
                .isEqualTo("Artık geçerli değil");
        assertThat(wert(pass.entwertetPass("CC-1", TOKEN, "ar", "L", "K").getStoreCard().getPrimaryFields(), "ungueltig"))
                .isEqualTo("لم تعد صالحة");
    }

    // ── Webdienst ───────────────────────────────────────────────────────

    private AppleWalletWebService webService(AppleDeviceRepository devices, CustomerService kunden,
                                             ApplePassService applePass, WalletEntwertung entwertung) {
        AppleWalletWebService w = new AppleWalletWebService(devices, kunden, applePass,
                mock(ApnsPushService.class), new WalletDiagnose(), new WalletHostZaehler(List.of("api.test")));
        w.entwertung(entwertung);
        return w;
    }

    private static MockHttpServletRequest anfrage(String token) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.addHeader("Authorization", "ApplePass " + token);
        r.addHeader("Host", "api.test");
        return r;
    }

    @Test
    void webdienst_geloeschteKarte_pollEinmal_abrufLiefertUngueltigenPass() throws Exception {
        Instant geloescht = Instant.parse("2026-12-01T10:00:00Z");
        WalletGrabstein g = WalletGrabstein.create("CC-WEG", TOKEN, "de", "Laden", "Karte", geloescht);
        WalletEntwertung entwertung = mock(WalletEntwertung.class);
        when(entwertung.grabstein("CC-WEG")).thenReturn(Optional.of(g));
        CustomerService kunden = mock(CustomerService.class);
        when(kunden.getCustomerCardById("CC-WEG")).thenThrow(new NoSuchElementException("weg"));
        AppleDeviceRepository devices = mock(AppleDeviceRepository.class);
        when(devices.findByDeviceLibraryIdentifier("geraet"))
                .thenReturn(List.of(AppleDeviceRegistration.of("geraet", "CC-WEG", "push")));
        ApplePassService applePass = mock(ApplePassService.class);
        when(applePass.generateEntwertetPass(g, TOKEN)).thenReturn(new byte[]{1, 2, 3});
        AppleWalletWebService w = webService(devices, kunden, applePass, entwertung);

        // Stand des iPhones vor dem Loeschen -> Karte wird gemeldet.
        var vorher = w.serialsForDevice("geraet", "pass.test",
                String.valueOf(geloescht.toEpochMilli() - 1000), null);
        assertThat(vorher.getBody()).containsEntry("serialNumbers", List.of("CC-WEG"))
                .containsEntry("lastUpdated", String.valueOf(geloescht.toEpochMilli()));
        // Mit dem zurueckgegebenen Stand -> nichts mehr, kein Dauer-Abruf.
        var danach = w.serialsForDevice("geraet", "pass.test", String.valueOf(geloescht.toEpochMilli()), null);
        assertThat(danach.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        var abruf = w.latestPass("pass.test", "CC-WEG", anfrage(TOKEN));
        assertThat(abruf.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(abruf.getBody()).containsExactly(1, 2, 3);
        assertThat(abruf.getHeaders().getFirst("Last-Modified")).isEqualTo("Tue, 1 Dec 2026 10:00:00 GMT");

        // Falscher Token: abgelehnt, kein Pass.
        assertThat(w.latestPass("pass.test", "CC-WEG", anfrage("falsch")).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        // Abmelden mit dem richtigen Token geht weiter (Kunde entfernt die Karte).
        assertThat(w.unregister("geraet", "pass.test", "CC-WEG", anfrage(TOKEN)).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        verify(devices).deleteByDeviceLibraryIdentifierAndSerialNumber("geraet", "CC-WEG");
    }

    @Test
    void webdienst_ohneGrabstein_wieBisher401() throws Exception {
        WalletEntwertung entwertung = mock(WalletEntwertung.class);
        when(entwertung.grabstein(anyString())).thenReturn(Optional.empty());
        CustomerService kunden = mock(CustomerService.class);
        when(kunden.getCustomerCardById("CC-X")).thenThrow(new NoSuchElementException("weg"));
        ApplePassService applePass = mock(ApplePassService.class);
        AppleWalletWebService w = webService(mock(AppleDeviceRepository.class), kunden, applePass, entwertung);

        assertThat(w.latestPass("pass.test", "CC-X", anfrage(TOKEN)).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        verify(applePass, never()).generateEntwertetPass(any(), any());
    }

    // ── Versand nach dem Loeschen ───────────────────────────────────────

    @Test
    void vorLoeschen_einPushJeKarteMitIphone_googleLeertAlle() {
        Shop shop = Shop.create("l@test.de", "hash", "Laden", 3);
        Card card = Card.create(shop, "Karte", "x", 10, "Kaffee");
        CustomerCard mitIphone = CustomerCard.create(Customer.create("A", "a@test.de"), card);
        CustomerCard ohne = CustomerCard.create(Customer.create("B", "b@test.de"), card);

        WalletGrabsteinRepository grabsteine = mock(WalletGrabsteinRepository.class);
        AppleDeviceRepository devices = mock(AppleDeviceRepository.class);
        when(devices.findSerialsMitGeraet(anyCollection())).thenReturn(List.of(mitIphone.getId()));
        ApnsPushService apns = mock(ApnsPushService.class);
        when(apns.aktiv()).thenReturn(true);
        when(apns.pushAnGeraete(anyString(), anyBoolean())).thenReturn(new ApnsPushService.PushErgebnis(1, 1, 0, 0));
        GoogleWalletService google = mock(GoogleWalletService.class);

        WalletEntwertung e = new WalletEntwertung(grabsteine, devices, mock(CustomerCardRepository.class), 90);
        e.executor(Runnable::run);
        e.pauseMs(0);
        e.apns(apns);
        e.google(google);
        GoogleLoeschungen loeschungen = mock(GoogleLoeschungen.class);
        e.googleLoeschungen(loeschungen);

        var behalten = e.vorLoeschen(List.of(mitIphone, ohne));

        assertThat(behalten).containsExactly(mitIphone.getId());
        verify(grabsteine).save(any(WalletGrabstein.class));
        verify(apns).pushAnGeraete(mitIphone.getId(), true);
        verify(apns, never()).pushAnGeraete(eq(ohne.getId()), anyBoolean());
        // Bei Google jede Karte leeren, erst vorgemerkt, dann sofort.
        var alle = List.of(mitIphone.getId(), ohne.getId());
        var reihenfolge = org.mockito.Mockito.inOrder(loeschungen);
        reihenfolge.verify(loeschungen).vormerken(alle);
        reihenfolge.verify(loeschungen).sofort(alle);
    }

    @Test
    void versand_schluesselFehler_brichtPushsAb_googleLaeuftWeiter() {
        ApnsPushService apns = mock(ApnsPushService.class);
        when(apns.aktiv()).thenReturn(true);
        when(apns.pushAnGeraete(anyString(), anyBoolean()))
                .thenThrow(new ApnsPushService.SchluesselFehler(new RuntimeException("kaputt")));
        GoogleWalletService google = mock(GoogleWalletService.class);
        WalletEntwertung e = new WalletEntwertung(mock(WalletGrabsteinRepository.class),
                mock(AppleDeviceRepository.class), mock(CustomerCardRepository.class), 90);
        e.apns(apns);
        e.google(google);

        e.versende(List.of("CC-1", "CC-2"), List.of("CC-1", "CC-2"));

        verify(apns).pushAnGeraete("CC-1", true);
        verify(apns, never()).pushAnGeraete("CC-2", true);
        verify(google).entwerteObjekt("CC-2");
    }

    @Test
    void google_zustandFolgtDerKarte() {
        Card card = Card.create(Shop.create("g@test.de", "hash", "L", 3), "K", "x", 10, "Kaffee");
        assertThat(GoogleWalletService.objektZustand(card)).isEqualTo("ACTIVE");
        card.setActive(false);
        assertThat(GoogleWalletService.objektZustand(card)).isEqualTo("EXPIRED");
    }

    @Test
    void registrierungMitGrabstein_bleibtMoeglich() {
        // Ein iPhone, das den Pass aus dem Backup wiederherstellt, meldet sich
        // neu an - und soll den ungueltigen Stand bekommen.
        WalletGrabstein g = WalletGrabstein.create("CC-WEG", TOKEN, "de", "L", "K", Instant.now());
        WalletEntwertung entwertung = mock(WalletEntwertung.class);
        when(entwertung.grabstein("CC-WEG")).thenReturn(Optional.of(g));
        CustomerService kunden = mock(CustomerService.class);
        when(kunden.getCustomerCardById("CC-WEG")).thenThrow(new NoSuchElementException("weg"));
        AppleWalletWebService w = webService(mock(AppleDeviceRepository.class), kunden,
                mock(ApplePassService.class), entwertung);

        assertThat(w.register("geraet", "pass.test", "CC-WEG", Map.of("pushToken", "p"), anfrage(TOKEN))
                .getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }
}
