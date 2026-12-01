package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.model.Stimme;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.repository.StimmeRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Einen Laden komplett loeschen: frueher Code im AdminController, jetzt ein
 * Dienst, den auch LoeschAufraeumer nach 30 Tagen nutzt. Vorher blieb eine
 * Stimme (Zitat fuer die Startseite) haengen und liess das Loeschen am
 * Fremdschluessel scheitern; Kunden ohne andere Karte blieben als Waisen
 * mit Name und Mail liegen.
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ladenloeschungtest;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class LadenLoeschungTest {

    @Autowired private LadenLoeschung loeschung;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository karten;
    @Autowired private CustomerRepository kunden;
    @Autowired private CustomerCardRepository kundenKarten;
    @Autowired private StaffTokenRepository zugaenge;
    @Autowired private StimmeRepository stimmen;
    @Autowired private MockMvc mockMvc;
    @MockitoBean private EmailService mail;

    private Shop laden(String name) {
        return shops.save(Shop.create("loesch-" + UUID.randomUUID() + "@test.invalid", "hash", name, 3));
    }

    @Test
    void loeschtDenLadenMitAllemUndKundenOhneAndereKarte() {
        Shop weg = laden("Weg");
        Shop bleibt = laden("Bleibt");
        Card karte = karten.save(Card.create(weg, "Kaffee", "x", 10, "Gratis Kaffee"));
        Card andere = karten.save(Card.create(bleibt, "Brot", "x", 10, "Gratis Brot"));
        Customer nurHier = kunden.save(Customer.create("Nur Hier", "nur-" + UUID.randomUUID() + "@test.invalid"));
        Customer beide = kunden.save(Customer.create("Beide", "beide-" + UUID.randomUUID() + "@test.invalid"));
        kundenKarten.save(CustomerCard.create(nurHier, karte));
        kundenKarten.save(CustomerCard.create(beide, karte));
        kundenKarten.save(CustomerCard.create(beide, andere));
        StaffToken kasse = zugaenge.save(StaffToken.create(weg, "Kasse"));
        Stimme zitat = stimmen.save(Stimme.create(weg, "Super", "Ayşe, Inhaberin", "Berlin", Instant.now()));

        assertThat(loeschung.loeschen(weg.getId())).isEqualTo("Weg");

        assertThat(shops.findById(weg.getId())).isEmpty();
        assertThat(karten.findById(karte.getId())).isEmpty();
        assertThat(zugaenge.findAll()).extracting(StaffToken::getToken).doesNotContain(kasse.getToken());
        assertThat(stimmen.findById(zitat.getId())).isEmpty();
        assertThat(kunden.findById(nurHier.getId())).isEmpty();
        // Hat noch eine Karte bei einem anderen Laden: bleibt.
        assertThat(kunden.findById(beide.getId())).isPresent();
        assertThat(shops.findById(bleibt.getId())).isPresent();
        assertThat(karten.findById(andere.getId())).isPresent();
    }

    @Test
    void unbekannterLaden_wirftNichtGefunden() {
        assertThatThrownBy(() -> loeschung.loeschen("gibt-es-nicht"))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void adminEndpunkt_nutztDenDienst() throws Exception {
        Shop weg = laden("Admin-Weg");
        mockMvc.perform(delete("/api/admin/shops/" + weg.getId()).with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk());
        assertThat(shops.findById(weg.getId())).isEmpty();
        mockMvc.perform(delete("/api/admin/shops/gibt-es-nicht").with(user("admin").roles("ADMIN")))
                .andExpect(status().isNotFound());
    }

    /**
     * Aufraeumer-Rennen: der Admin nimmt die Loeschung zurueck, waehrend der
     * Lauf um 03:30 seine Liste schon geladen hat. Frueher war der Laden dann
     * trotzdem weg; jetzt prueft die Loesch-Transaktion den frischen Stand.
     */
    @Test
    void wennFaellig_loeschtNurBeiStehendemAntragVorDerGrenze() {
        Instant jetzt = Instant.parse("2026-12-01T10:00:00Z");
        Instant grenze = jetzt.minus(Duration.ofDays(Shop.LOESCH_FRIST_TAGE));

        Shop faellig = laden("Faellig");
        faellig.loeschungBeantragen(jetzt.minus(Duration.ofDays(31)));
        shops.save(faellig);

        Shop zurueck = laden("Zurueck");
        zurueck.loeschungBeantragen(jetzt.minus(Duration.ofDays(31)));
        shops.save(zurueck);
        // Admin nimmt zurueck, nachdem der Aufraeumer seine Liste geladen hat.
        Shop zurueckFrisch = shops.findById(zurueck.getId()).orElseThrow();
        zurueckFrisch.loeschungZuruecknehmen();
        shops.save(zurueckFrisch);

        Shop jung = laden("Jung");
        jung.loeschungBeantragen(jetzt.minus(Duration.ofDays(29)));
        shops.save(jung);

        assertThat(loeschung.loeschenWennFaellig(faellig.getId(), grenze)).isTrue();
        assertThat(loeschung.loeschenWennFaellig(zurueck.getId(), grenze)).isFalse();
        assertThat(loeschung.loeschenWennFaellig(jung.getId(), grenze)).isFalse();
        assertThat(loeschung.loeschenWennFaellig("gibt-es-nicht", grenze)).isFalse();

        assertThat(shops.findById(faellig.getId())).isEmpty();
        assertThat(shops.findById(zurueck.getId())).isPresent();
        assertThat(shops.findById(jung.getId())).isPresent();
    }

    @Test
    void abfrageFuerAufraeumer_nimmtNurAntraegeVorDerGrenze() {
        Instant jetzt = Instant.parse("2026-12-01T10:00:00Z");
        Shop alt = laden("Alt");
        alt.loeschungBeantragen(jetzt.minus(Duration.ofDays(31)));
        shops.save(alt);
        Shop jung = laden("Jung");
        jung.loeschungBeantragen(jetzt.minus(Duration.ofDays(29)));
        shops.save(jung);

        assertThat(shops.findByLoeschungBeantragtAmBefore(jetzt.minus(Duration.ofDays(30))))
                .extracting(Shop::getId)
                .contains(alt.getId())
                .doesNotContain(jung.getId());
    }
}
