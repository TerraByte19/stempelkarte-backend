package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.controller.AppleWalletWebService;
import com.example.stemplekarte.model.AppleDeviceRegistration;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.service.CustomerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Meldet sich ein iPhone fuer eine Karte an, bekommt NUR dieses Geraet einen
 * Push - nicht die anderen Geraete derselben Karte.
 *
 * Vorher ging bei jeder neuen Registrierung notifyUpdate raus, also an alle
 * Geraete der Karte. Das zweite Geraet derselben Apple-ID (iPhone, Watch)
 * fragte daraufhin nach, bekam "nichts geaendert" und Apple protokollierte
 * einen "spurious push" - der ausserdem einen der ~3 Pass-Pushes pro Tag
 * verbrauchte. Das neue Geraet bekommt seinen Push weiter, damit es einen
 * Stempel, der vor seiner Anmeldung kam, sicher abholt.
 */
class RegistrierungOhneFremdPushTest {

    @TempDir Path tmp;

    private AppleDeviceRepository devices;
    private CustomerService kunden;
    private ApnsPushService apnsMock;
    private AppleWalletWebService webService;
    private CustomerCard cc;

    @BeforeEach
    void aufbau() {
        devices = mock(AppleDeviceRepository.class);
        kunden = mock(CustomerService.class);
        apnsMock = mock(ApnsPushService.class);
        Shop shop = Shop.create("laden@test.de", "hash", "Laden", 3);
        Card card = Card.create(shop, "Kaffee", "10 Stempel", 10, "Kaffee");
        cc = CustomerCard.create(Customer.create("Kunde", "kunde@test.de"), card);
        when(kunden.getCustomerCardById(cc.getId())).thenReturn(cc);
        webService = new AppleWalletWebService(devices, kunden, mock(ApplePassService.class), apnsMock,
                new WalletDiagnose(), new WalletHostZaehler(List.of("api.test")));
    }

    private MockHttpServletRequest anfrage() {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.addHeader("Authorization", "ApplePass " + cc.getAuthToken());
        r.addHeader("Host", "api.test");
        return r;
    }

    @Test
    void neueRegistrierung_pushtNurDasNeueGeraet() {
        when(devices.existsById(any())).thenReturn(false);

        var antwort = webService.register("neues-iphone", "pass.test", cc.getId(),
                Map.of("pushToken", "token-neu"), anfrage());

        assertThat(antwort.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        verify(apnsMock).notifyNeuesGeraet(cc.getId(), "neues-iphone");
        // Der alte Weg an ALLE Geraete der Karte darf hier nicht mehr laufen.
        verify(apnsMock, never()).notifyUpdate(anyString());
        verify(apnsMock, never()).pushOnce(anyString());
        verify(apnsMock, never()).pushAnGeraete(anyString(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void erneuteRegistrierung_pushtGarNicht() {
        when(devices.existsById(any())).thenReturn(true);

        var antwort = webService.register("altes-iphone", "pass.test", cc.getId(),
                Map.of("pushToken", "token-alt"), anfrage());

        assertThat(antwort.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(apnsMock, never()).notifyNeuesGeraet(anyString(), anyString());
        verify(apnsMock, never()).notifyUpdate(anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void pushAnEinGeraet_erreichtNurDessenToken() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        Path key = tmp.resolve("AuthKey.p8");
        Files.writeString(key, "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(gen.generateKeyPair().getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n");
        AppProperties props = new AppProperties(10, "https://alt.example",
                new AppProperties.Apple("pass.test.karte", "TEAM", "Org", null, null, null, null, null),
                null,
                new AppProperties.Apns(true, "KEYID", "TEAM", key.toString(), false),
                null);
        HttpClient http = mock(HttpClient.class);
        HttpResponse<String> ok = mock(HttpResponse.class);
        when(ok.statusCode()).thenReturn(200);
        when(ok.body()).thenReturn("");
        when(ok.headers()).thenReturn(HttpHeaders.of(Map.of(), (a, b) -> true));
        ArgumentCaptor<HttpRequest> req = ArgumentCaptor.forClass(HttpRequest.class);
        when(http.send(req.capture(), any(HttpResponse.BodyHandler.class))).thenReturn(ok);
        ApnsPushService apns = new ApnsPushService(props, devices, new WalletDiagnose(), http);

        // Zwei Geraete an der Karte, nur eins ist neu.
        when(devices.findBySerialNumber("CC-1")).thenReturn(List.of(
                AppleDeviceRegistration.of("altes-geraet", "CC-1", "token-alt"),
                AppleDeviceRegistration.of("neues-geraet", "CC-1", "token-neu")));
        when(devices.findById(new AppleDeviceRegistration.PK("neues-geraet", "CC-1")))
                .thenReturn(Optional.of(AppleDeviceRegistration.of("neues-geraet", "CC-1", "token-neu")));

        ApnsPushService.PushErgebnis e = apns.pushAnEinGeraet("CC-1", "neues-geraet");

        assertThat(e).isEqualTo(new ApnsPushService.PushErgebnis(1, 1, 0, 0));
        verify(http, times(1)).send(any(), any());
        assertThat(req.getValue().uri().toString()).endsWith("/3/device/token-neu");
    }

    @Test
    void pushAnEinGeraet_unbekanntesGeraet_keinAufruf() throws Exception {
        HttpClient http = mock(HttpClient.class);
        ApnsPushService apns = new ApnsPushService(
                new AppProperties(10, "https://alt.example",
                        new AppProperties.Apple("pass.test.karte", "TEAM", "Org", null, null, null, null, null),
                        null, new AppProperties.Apns(true, "KEYID", "TEAM", "fehlt.p8", false), null),
                devices, new WalletDiagnose(), http);
        when(devices.findById(any())).thenReturn(Optional.empty());

        assertThat(apns.pushAnEinGeraet("CC-9", "wer")).isEqualTo(ApnsPushService.PushErgebnis.KEIN_GERAET);
        verify(http, never()).send(any(), any());
    }
}
