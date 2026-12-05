package com.example.stemplekarte.service;

import com.example.stemplekarte.model.AppleDeviceRegistration;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.AdminApiKeyFilter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Stilles Wallet-Update durch die ECHTE Filterkette und gegen eine echte
 * Datenbank: nur ROLE_ADMIN, Trockenlauf aendert nichts, das Anheben von
 * updatedAt laesst Stempel und Nachrichtenlimit in Ruhe und bringt die Karte
 * in passesUpdatedSince.
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 * APNs ist im Test aus (APNS_ENABLED fehlt) - es geht nichts an Apple.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:stillesupdate;DB_CLOSE_DELAY=-1",
        "stempelkarte.admin-api-key=" + StillesUpdateZugangTest.KEY
})
@AutoConfigureMockMvc
class StillesUpdateZugangTest {

    static final String KEY = "test-schluessel-stilles-update-0123456789abcdef";
    private static final String BASIS = "/api/admin/wallet/stilles-update";

    @Autowired private MockMvc mockMvc;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;
    @Autowired private CustomerCardRepository customerCards;
    @Autowired private AppleDeviceRepository devices;

    private CustomerCard karteMitIphone() {
        Shop shop = shops.save(Shop.create("still-" + UUID.randomUUID() + "@test.invalid", "hash", "Still", 3));
        Card card = cards.save(Card.create(shop, "Kaffee", "10 Stempel", 10, "Gratis Kaffee"));
        Customer c = customers.save(Customer.create("Kunde", UUID.randomUUID() + "@test.de"));
        CustomerCard cc = customerCards.save(CustomerCard.create(c, card));
        devices.save(AppleDeviceRegistration.of("geraet-" + UUID.randomUUID(), cc.getId(), "push-" + UUID.randomUUID()));
        return cc;
    }

    // ── Rolle ───────────────────────────────────────────────────────────

    @Test
    void ohneLogin_gesperrt() throws Exception {
        mockMvc.perform(post(BASIS + "/alle")).andExpect(status().isForbidden());
        mockMvc.perform(get(BASIS + "/status")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/wallet/hosts")).andExpect(status().isForbidden());
    }

    @Test
    void laden_gesperrt() throws Exception {
        mockMvc.perform(post(BASIS + "/alle").with(user("laden").roles("SHOP")))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(BASIS + "/karte/CC-1").with(user("laden").roles("SHOP")))
                .andExpect(status().isForbidden());
    }

    @Test
    void aboSchluessel_gesperrt() throws Exception {
        mockMvc.perform(post(BASIS + "/alle").header(AdminApiKeyFilter.HEADER, KEY))
                .andExpect(status().isForbidden());
    }

    @Test
    void admin_trockenlauf_zaehltUndAendertNichts() throws Exception {
        CustomerCard cc = karteMitIphone();
        Instant vorher = customerCards.findById(cc.getId()).orElseThrow().getUpdatedAt();

        // Ohne trockenlauf=false wird nur gezaehlt.
        mockMvc.perform(post(BASIS + "/alle").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trockenlauf").value(true))
                .andExpect(jsonPath("$.karten").isNumber())
                .andExpect(jsonPath("$.apnsAktiv").value(false));

        assertThat(customerCards.findById(cc.getId()).orElseThrow().getUpdatedAt()).isEqualTo(vorher);
        mockMvc.perform(get(BASIS + "/status").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk());
    }

    @Test
    void admin_echterLauf_ohneApns_503() throws Exception {
        mockMvc.perform(post(BASIS + "/alle").param("trockenlauf", "false").with(user("admin").roles("ADMIN")))
                .andExpect(status().isServiceUnavailable());
        mockMvc.perform(post(BASIS + "/karte/CC-1").with(user("admin").roles("ADMIN")))
                .andExpect(status().isServiceUnavailable());
    }

    // ── Auffrischen: Stempel und Limit bleiben ──────────────────────────

    @Test
    void auffrischen_hebtNurUpdatedAt_limitUnberuehrt() {
        CustomerCard cc = karteMitIphone();
        cc.addStamp();
        cc.addStamp();
        Instant morgens = Instant.now().minus(2, ChronoUnit.HOURS);
        cc.kampagneErhalten("Heute 2 fuer 1", morgens);
        customerCards.save(cc);
        CustomerCard vorher = customerCards.findById(cc.getId()).orElseThrow();
        Instant tagesbeginn = KampagnenService.tagesbeginn(Instant.now());
        boolean limitVorher = KampagnenService.heuteSchon(vorher, tagesbeginn);

        Instant jetzt = Instant.now().plusMillis(5);
        assertThat(customerCards.passStillAuffrischen(cc.getId(), jetzt)).isEqualTo(1);

        CustomerCard nachher = customerCards.findById(cc.getId()).orElseThrow();
        assertThat(nachher.getUpdatedAt()).isAfter(vorher.getUpdatedAt());
        assertThat(nachher.getStamps()).isEqualTo(2);
        assertThat(nachher.getTotalRewards()).isEqualTo(vorher.getTotalRewards());
        assertThat(nachher.getKampagneAm()).isEqualTo(vorher.getKampagneAm());
        assertThat(nachher.getKampagneText()).isEqualTo("Heute 2 fuer 1");
        assertThat(nachher.letzterBesuch()).isEqualTo(vorher.letzterBesuch()); // kein Besuch
        assertThat(KampagnenService.heuteSchon(nachher, tagesbeginn)).isEqualTo(limitVorher);
        assertThat(nachher.nachrichtFrisch()).isEqualTo(vorher.nachrichtFrisch());
    }

    @Test
    void auffrischen_ohneNachricht_verbrauchtKeinLimit() {
        CustomerCard cc = karteMitIphone();
        customerCards.passStillAuffrischen(cc.getId(), Instant.now().plusMillis(5));
        CustomerCard nachher = customerCards.findById(cc.getId()).orElseThrow();
        assertThat(nachher.getKampagneAm()).isNull();
        assertThat(KampagnenService.heuteSchon(nachher, KampagnenService.tagesbeginn(Instant.now()))).isFalse();
        assertThat(nachher.nachrichtText()).isNull();
    }

    @Test
    void auffrischen_unbekannteKarte_null() {
        assertThat(customerCards.passStillAuffrischen("CC-GIBTSNICHT", Instant.now())).isZero();
    }

    @Test
    void nachAuffrischen_liefertPassesUpdatedSinceDieKarte() throws Exception {
        CustomerCard cc = karteMitIphone();
        String geraet = devices.findBySerialNumber(cc.getId()).get(0).getDeviceLibraryIdentifier();
        long tag = customerCards.findById(cc.getId()).orElseThrow().getUpdatedAt().toEpochMilli();

        // Vorher: nichts neu seit dem letzten Tag
        mockMvc.perform(get("/wallet/v1/devices/" + geraet + "/registrations/pass.test")
                        .param("passesUpdatedSince", String.valueOf(tag)))
                .andExpect(status().isNoContent());

        customerCards.passStillAuffrischen(cc.getId(), Instant.now().plusMillis(5));

        mockMvc.perform(get("/wallet/v1/devices/" + geraet + "/registrations/pass.test")
                        .param("passesUpdatedSince", String.valueOf(tag)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.serialNumbers", hasItem(cc.getId())));
    }

    // ── Host-Zaehler ────────────────────────────────────────────────────

    @Test
    void hostZaehler_zaehltDenAufgerufenenHost() throws Exception {
        CustomerCard cc = karteMitIphone();
        String geraet = devices.findBySerialNumber(cc.getId()).get(0).getDeviceLibraryIdentifier();
        mockMvc.perform(get("/wallet/v1/devices/" + geraet + "/registrations/pass.test")
                .header("Host", "stempelkarte-backend.onrender.com"));

        mockMvc.perform(get("/api/admin/wallet/hosts").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hosts['stempelkarte-backend.onrender.com'].POLL").isNumber());
    }

    @Test
    void hostZaehler_zaehltErstNachDerAuth() throws Exception {
        // Unbekanntes Geraet bzw. falscher Token: kein Eintrag fuer diesen Host
        mockMvc.perform(get("/wallet/v1/devices/unbekannt-123/registrations/pass.test")
                .header("Host", "scanner-poll.example"));
        mockMvc.perform(get("/wallet/v1/passes/pass.test/CC-GIBTSNICHT")
                .header("Host", "scanner-pass.example")
                .header("Authorization", "ApplePass falsch"));

        mockMvc.perform(get("/api/admin/wallet/hosts").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hosts['scanner-poll.example']").doesNotExist())
                .andExpect(jsonPath("$.hosts['scanner-pass.example']").doesNotExist())
                // bekannte Hosts stehen immer drin
                .andExpect(jsonPath("$.hosts['stempelkarte-backend.onrender.com']").exists());
    }

    // ── 410: Registrierung loeschen ohne umschliessende Transaktion ──────

    @Test
    void totesToken_loeschenGehtOhneTransaktionDesAufrufers() {
        CustomerCard cc = karteMitIphone();
        String token = devices.findBySerialNumber(cc.getId()).get(0).getPushToken();
        // ApnsPushService ruft das ohne eigene Transaktion auf (keine DB-
        // Verbindung ueber den HTTP-Aufruf). Ohne @Transactional am
        // Repository-Methode scheiterte das mit "No EntityManager with actual
        // transaction".
        devices.deleteByPushToken(token);
        assertThat(devices.findBySerialNumber(cc.getId())).isEmpty();
    }
}
