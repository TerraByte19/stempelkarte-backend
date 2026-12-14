package com.example.stemplekarte.wallet;

import com.example.stemplekarte.controller.AppleWalletWebService;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.service.CustomerService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Die Testkarte aus dem Karten-Editor (Seriennummer "VORSCHAU-...") kann
 * sich beim Apple-Webservice nicht anmelden, keinen neuen Pass holen und
 * nichts abmelden - auch nicht mit einem gebastelten Token. Es wird weder
 * nachgeschlagen noch gespeichert.
 */
class VorschauOhneAnmeldungTest {

    private final AppleDeviceRepository devices = mock(AppleDeviceRepository.class);
    private final CustomerService kunden = mock(CustomerService.class);
    private final ApplePassService passes = mock(ApplePassService.class);
    private final AppleWalletWebService webService = new AppleWalletWebService(devices, kunden, passes,
            mock(ApnsPushService.class), new WalletDiagnose(), new WalletHostZaehler(List.of("api.test")));

    private static MockHttpServletRequest anfrage() {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.addHeader("Authorization", "ApplePass irgendwas");
        r.addHeader("Host", "api.test");
        return r;
    }

    @Test
    void anmelden_holen_abmelden_alle401() throws Exception {
        String serial = "VORSCHAU-CARD-1234";

        assertThat(webService.register("iphone", "pass.test", serial, Map.of("pushToken", "t"), anfrage())
                .getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(webService.latestPass("pass.test", serial, anfrage())
                .getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(webService.unregister("iphone", "pass.test", serial, anfrage())
                .getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        verify(devices, never()).save(any());
        verify(devices, never()).deleteByDeviceLibraryIdentifierAndSerialNumber(anyString(), anyString());
        verify(kunden, never()).getCustomerCardById(anyString());
        verifyNoInteractions(passes);
    }
}
