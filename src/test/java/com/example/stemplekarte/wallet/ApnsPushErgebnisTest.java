package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.model.AppleDeviceRegistration;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Der Push selbst, gegen einen nachgebauten APNs: was zurueckkommt, wird
 * gezaehlt, ein 410 loescht die Registrierung (wie bisher), und der Push
 * traegt keinen sichtbaren Text.
 */
class ApnsPushErgebnisTest {

    @TempDir Path tmp;

    private AppleDeviceRepository devices;
    private HttpClient http;
    private ApnsPushService apns;

    @BeforeEach
    void aufbau() throws Exception {
        // Echter EC-Schluessel, damit der Provider-Token gebaut werden kann.
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        String pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(gen.generateKeyPair().getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
        Path key = tmp.resolve("AuthKey.p8");
        Files.writeString(key, pem);

        AppProperties props = new AppProperties(10, "https://alt.example",
                new AppProperties.Apple("pass.test.karte", "TEAM", "Org", null, null, null, null, null),
                null,
                new AppProperties.Apns(true, "KEYID", "TEAM", key.toString(), false),
                null);
        devices = mock(AppleDeviceRepository.class);
        http = mock(HttpClient.class);
        apns = new ApnsPushService(props, devices, new WalletDiagnose(), http);
    }

    @SuppressWarnings("unchecked")
    private HttpResponse<String> antwort(int status, String body) {
        HttpResponse<String> r = mock(HttpResponse.class);
        when(r.statusCode()).thenReturn(status);
        when(r.body()).thenReturn(body);
        when(r.headers()).thenReturn(HttpHeaders.of(Map.of(), (a, b) -> true));
        return r;
    }

    @Test
    @SuppressWarnings("unchecked")
    void gesendetUnd410_410LoeschtDieRegistrierung() throws Exception {
        when(devices.findBySerialNumber("CC-1")).thenReturn(List.of(
                AppleDeviceRegistration.of("geraet-aaaaaaaa", "CC-1", "token-lebt"),
                AppleDeviceRegistration.of("geraet-bbbbbbbb", "CC-1", "token-tot")));
        HttpResponse<String> ok = antwort(200, "");
        HttpResponse<String> weg = antwort(410, "{\"reason\":\"Unregistered\"}");
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenAnswer(inv -> ((HttpRequest) inv.getArgument(0)).uri().toString().endsWith("token-tot") ? weg : ok);

        ApnsPushService.PushErgebnis e = apns.pushAnGeraete("CC-1", true);

        assertThat(e).isEqualTo(new ApnsPushService.PushErgebnis(2, 1, 0, 1));
        verify(devices).deleteByPushToken("token-tot");
        verify(devices, never()).deleteByPushToken("token-lebt");
    }

    @Test
    @SuppressWarnings("unchecked")
    void andererFehler_zaehltAlsFehler_loeschtNichts() throws Exception {
        when(devices.findBySerialNumber("CC-2")).thenReturn(List.of(
                AppleDeviceRegistration.of("geraet-cccccccc", "CC-2", "token-x")));
        HttpResponse<String> zuViel = antwort(429, "{\"reason\":\"TooManyRequests\"}");
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(zuViel);

        assertThat(apns.pushAnGeraete("CC-2", true)).isEqualTo(new ApnsPushService.PushErgebnis(1, 0, 1, 0));
        verify(devices, never()).deleteByPushToken(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void push_ohneSichtbarenText() throws Exception {
        when(devices.findBySerialNumber("CC-3")).thenReturn(List.of(
                AppleDeviceRegistration.of("geraet-dddddddd", "CC-3", "token-y")));
        HttpResponse<String> ok = antwort(200, "");
        ArgumentCaptor<HttpRequest> req = ArgumentCaptor.forClass(HttpRequest.class);
        when(http.send(req.capture(), any(HttpResponse.BodyHandler.class))).thenReturn(ok);

        apns.pushAnGeraete("CC-3", false);

        HttpRequest r = req.getValue();
        String body = body(r);
        assertThat(body).isEqualTo("{\"aps\":{}}");
        assertThat(body).doesNotContain("alert").doesNotContain("sound").doesNotContain("badge");
        assertThat(r.headers().firstValue("apns-push-type")).contains("background");
        assertThat(r.headers().firstValue("apns-topic")).contains("pass.test.karte");
        assertThat(r.timeout()).contains(java.time.Duration.ofSeconds(15));
    }

    @Test
    void schluesselFehler_leiseWirft_lautZaehltFehler() throws Exception {
        AppProperties kaputt = new AppProperties(10, "https://alt.example",
                new AppProperties.Apple("pass.test.karte", "TEAM", "Org", null, null, null, null, null),
                null,
                new AppProperties.Apns(true, "KEYID", "TEAM", tmp.resolve("fehlt.p8").toString(), false),
                null);
        ApnsPushService ohneSchluessel = new ApnsPushService(kaputt, devices, new WalletDiagnose(), http);
        when(devices.findBySerialNumber("CC-5")).thenReturn(List.of(
                AppleDeviceRegistration.of("geraet-eeeeeeee", "CC-5", "token-z")));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ohneSchluessel.pushAnGeraete("CC-5", true))
                .isInstanceOf(ApnsPushService.SchluesselFehler.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(ohneSchluessel::pruefeSchluessel)
                .isInstanceOf(ApnsPushService.SchluesselFehler.class);
        assertThat(ohneSchluessel.pushAnGeraete("CC-5", false))
                .isEqualTo(new ApnsPushService.PushErgebnis(1, 0, 1, 0));
        verify(http, never()).send(any(), any());
    }

    @Test
    void keinGeraet_keinAufruf() throws Exception {
        when(devices.findBySerialNumber("CC-4")).thenReturn(List.of());
        assertThat(apns.pushAnGeraete("CC-4", true)).isEqualTo(ApnsPushService.PushErgebnis.KEIN_GERAET);
        verify(http, never()).send(any(), any());
    }

    /** Liest den Body eines HttpRequest (BodyPublisher) als Text. */
    private static String body(HttpRequest r) {
        List<ByteBuffer> teile = new ArrayList<>();
        r.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
            @Override public void onSubscribe(Flow.Subscription s) { s.request(Long.MAX_VALUE); }
            @Override public void onNext(ByteBuffer b) { teile.add(b); }
            @Override public void onError(Throwable t) { }
            @Override public void onComplete() { }
        });
        StringBuilder sb = new StringBuilder();
        for (ByteBuffer b : teile) sb.append(StandardCharsets.UTF_8.decode(b));
        return sb.toString();
    }
}
