package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.ScanResult;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.security.StaffTokenFilter;
import com.example.stemplekarte.service.CardEventHub;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.wallet.ApnsPushService;
import com.example.stemplekarte.wallet.GoogleWalletService;
import com.example.stemplekarte.wallet.WalletNotifier;
import org.hibernate.LazyInitializationException;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Der Shop kommt als Lazy-Proxy aus dem StaffTokenFilter. Wird im Controller
 * ein Feld davon angefasst, das der Proxy nicht selbst kennt, laedt Hibernate
 * nach - und die Session ist dort schon geschlossen.
 *
 * Genau das ist am 12.09.2026 passiert: eine Protokollzeile las shop.getName(),
 * jeder Scan endete in einer LazyInitializationException, und der Scanner
 * meldete pauschal "Ungueltiger QR-Code". Der Stempel war zu dem Zeitpunkt
 * bereits gesetzt - der Fehler war also nicht nur kosmetisch, sondern hat
 * doppelte Stempel provoziert.
 */
class ScanControllerTest {

    private ScanController controllerMitShop(Shop shop) {
        CustomerService service = mock(CustomerService.class);

        Customer customer = mock(Customer.class);
        when(customer.getId()).thenReturn("CUST-TEST");

        Card card = mock(Card.class);
        when(card.getId()).thenReturn("CARD-TEST");
        when(card.getRewardThreshold()).thenReturn(10);
        when(card.getRewardText()).thenReturn("Gratis Kaffee");

        CustomerCard cc = mock(CustomerCard.class);
        when(cc.getId()).thenReturn("CC-TEST");
        when(cc.getCustomer()).thenReturn(customer);
        when(cc.getCard()).thenReturn(card);
        when(cc.getStamps()).thenReturn(1);

        when(service.processScan(anyString(), any(Shop.class), anyInt(), any(), any()))
                .thenReturn(new ScanResult.Stamped(cc, "Stempel hinzugefuegt", 0));

        return new ScanController(service, new WalletNotifier(
                mock(CardEventHub.class), mock(ApnsPushService.class),
                mock(GoogleWalletService.class)),
                mock(com.example.stemplekarte.service.PointsService.class),
                new com.example.stemplekarte.service.GeoPruefung(
                        mock(com.example.stemplekarte.repository.GeoVorfallRepository.class)),
                mock(com.example.stemplekarte.service.PaketService.class));
    }

    private Authentication authFuer(Shop shop) {
        StaffToken staff = mock(StaffToken.class);
        when(staff.getShop()).thenReturn(shop);
        return new UsernamePasswordAuthenticationToken(
                new StaffTokenFilter.StaffPrincipal(staff), null, List.of());
    }

    @Test
    void scanLaeuftDurch_wennNurDieShopIdVerfuegbarIst() {
        // Proxy-Verhalten: die ID kennt er, alles andere wuerde er nachladen.
        Shop shop = mock(Shop.class);
        when(shop.getId()).thenReturn("SHOP-TEST");
        when(shop.getName()).thenThrow(new LazyInitializationException(
                "Could not initialize proxy [Shop#SHOP-TEST] - no session"));

        ScanController controller = controllerMitShop(shop);
        var req = new ScanController.ScanRequest("{\"cid\":\"CUST-TEST\",\"cardId\":\"CARD-TEST\"}", 1, 0.0, 0.0);
        // Mock-Laden steht bei 0/0 (Mockito-Standard), gescannt wird am selben Ort.

        var antwort = assertDoesNotThrow(() -> controller.scan(req, authFuer(shop)));

        assertEquals("stamped", antwort.action());
        assertEquals("CARD-TEST", antwort.cardId());
        assertEquals(1, antwort.stamps());
    }

    @Test
    void antwortTraegtDiePraemieFuerDenUebersetztenText() {
        // Der Scanner zeigt "Stempel hinzugefuegt" / "... eingeloest" in der
        // Sprache des Geraets und braucht dafuer die Praemie auch dann, wenn
        // in diesem Scan keine verdient wurde (rewardText bleibt dann null).
        Shop shop = mock(Shop.class);
        when(shop.getId()).thenReturn("SHOP-TEST");
        ScanController controller = controllerMitShop(shop);
        var req = new ScanController.ScanRequest("{\"cid\":\"CUST-TEST\",\"cardId\":\"CARD-TEST\"}", 1, 0.0, 0.0);

        var antwort = controller.scan(req, authFuer(shop));

        assertEquals("Gratis Kaffee", antwort.praemie());
        assertEquals(null, antwort.rewardText());
        assertEquals(10, antwort.rewardThreshold());
    }

    // ── Tablet (Rolle KIOSK) ────────────────────────────────────────────

    private static final String QR = "{\"cid\":\"CUST-TEST\",\"cardId\":\"CARD-TEST\"}";

    private com.example.stemplekarte.service.KioskService kioskIn(ScanController c) {
        var kiosk = mock(com.example.stemplekarte.service.KioskService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(c, "kiosk", kiosk);
        when(kiosk.stempeln(any(), any(), any(), any(), any()))
                .thenThrow(new com.example.stemplekarte.service.KioskService.Ablehnung("gesperrt", null));
        return kiosk;
    }

    private Authentication zugang(Shop shop, String rolle) {
        return new UsernamePasswordAuthenticationToken(
                new StaffTokenFilter.StaffPrincipal(StaffToken.create(shop, "Theke", rolle)), null, List.of());
    }

    @Test
    void tablet_siehtKeineKundendaten() {
        Shop shop = mock(Shop.class);
        ScanController c = controllerMitShop(shop);
        var e = org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> c.state(new ScanController.StateRequest(QR), zugang(shop, "KIOSK")));
        assertEquals(403, e.getStatusCode().value());
        // Personal darf weiter nachschlagen.
        assertDoesNotThrow(() -> c.state(new ScanController.StateRequest(QR), zugang(shop, "AUSHILFE")));
    }

    @Test
    void anfrageVomTablet_giltAlsTablet_auchWennDieRolleInzwischenAndersIst() {
        Shop shop = mock(Shop.class);
        ScanController c = controllerMitShop(shop);
        kioskIn(c);
        var vomTablet = new ScanController.ScanRequest(QR, 20, 0.0, 0.0, true);
        var normal = new ScanController.ScanRequest(QR, 1, 0.0, 0.0);
        for (String rolle : List.of("KIOSK", "MITARBEITER")) {
            org.junit.jupiter.api.Assertions.assertThrows(
                    com.example.stemplekarte.service.KioskService.Ablehnung.class,
                    () -> c.scan(vomTablet, zugang(shop, rolle)));
        }
        assertEquals("stamped", c.scan(normal, zugang(shop, "MITARBEITER")).action());
    }

    @Test
    void karteGiltInDerFilialeNicht_tabletBekommtTextFuerDenKunden() {
        Shop shop = mock(Shop.class);
        ScanController c = controllerMitShop(shop);
        kioskIn(c);
        var geltung = mock(com.example.stemplekarte.service.KartenGeltung.class);
        org.mockito.Mockito.doThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.FORBIDDEN, "x")).when(geltung).pruefe(any(), any(), any());
        org.springframework.test.util.ReflectionTestUtils.setField(c, "kartenGeltung", geltung);
        var req = new ScanController.ScanRequest(QR, 1, 0.0, 0.0);
        var e = org.junit.jupiter.api.Assertions.assertThrows(
                com.example.stemplekarte.service.KioskService.Ablehnung.class,
                () -> c.scan(req, zugang(shop, "KIOSK")));
        assertEquals(com.example.stemplekarte.service.KioskService.FILIALE, e.getCode());
        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> c.scan(req, zugang(shop, "MITARBEITER")));
    }
}
