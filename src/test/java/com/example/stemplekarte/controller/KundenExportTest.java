package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.TarifPruefung;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * CSV-Export der Kundendaten durch die ECHTE Filterkette.
 *
 * Haelt fest: nur die eigenen Kunden (kein Fremd-Laden), Excel-taugliches
 * Format (BOM, ";"), Formeln aus Kundeneingaben werden entschaerft, und nur
 * der Inhaber darf - Filial-Login und Scanner-Geraet nicht, die sollen die
 * Kundendaten der ganzen Kette nicht mitnehmen koennen. Ein gesperrter Laden
 * (Testphase vorbei, Zahlung offen) darf weiter exportieren: der AVV
 * verspricht ihm seine Daten auch nach der Kuendigung.
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:kundenexport;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class KundenExportTest {

    private static final String PFAD = "/api/shop/kunden/export";

    @Autowired private MockMvc mockMvc;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;
    @Autowired private CustomerCardRepository customerCards;
    @Autowired private JwtService jwt;

    private Shop laden(String name) {
        return shops.save(Shop.create("export-" + UUID.randomUUID() + "@test.invalid", "hash", name, 3));
    }

    private CustomerCard kunde(Card card, String name, String email) {
        Customer c = customers.save(Customer.create(name, email));
        return customerCards.save(CustomerCard.create(c, card));
    }

    private String token(Shop s) {
        return "Bearer " + jwt.generateToken(s.getId(), s.getEmail());
    }

    private String csv(MvcResult r) {
        return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    private static String[] zeilen(String csv) {
        return csv.split("\r\n");
    }

    @Test
    void inhalt_nurEigeneKunden_mitAllenFeldern() throws Exception {
        Shop shop = laden("Café Eigen");
        Card kaffee = cards.save(Card.create(shop, "Kaffee", "x", 10, "Gratis Kaffee"));
        CustomerCard maria = kunde(kaffee, "Maria Müller", "maria-" + UUID.randomUUID() + "@test.de");
        maria.anmeldedatenErgaenzen(LocalDate.of(1990, 5, 17), "0171 1234567");
        maria.addStamp();
        maria.addStamp();
        maria.giveMarketingConsent();
        customerCards.save(maria);
        // Ausgeschaltete Karte: die Daten gehoeren trotzdem dem Laden.
        Card alt = Card.create(shop, "Alte Aktion", "x", 5, "Tee");
        alt.setActive(false);
        alt = cards.save(alt);
        kunde(alt, "Ali Alt", "ali-" + UUID.randomUUID() + "@test.de");

        Shop fremd = laden("Fremder Laden");
        Card fremdeKarte = cards.save(Card.create(fremd, "Tee", "x", 5, "Tee"));
        kunde(fremdeKarte, "Fremder Kunde", "fremd-" + UUID.randomUUID() + "@test.de");

        MvcResult r = mockMvc.perform(get(PFAD).header("Authorization", token(shop)))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        assertThat(r.getResponse().getHeader("Content-Disposition"))
                .startsWith("attachment;").contains("stampit-kunden-").contains(".csv");

        String csv = csv(r);
        assertThat(csv).startsWith("﻿");
        assertThat(csv).doesNotContain("Fremder Kunde");
        String[] z = zeilen(csv.substring(1));
        assertThat(z).hasSize(3);   // Kopf + zwei eigene Kundenkarten
        assertThat(z[0]).startsWith("Kunden-ID;Kundenkarten-ID;Name;E-Mail;").endsWith(";Sprache");

        List<String> mariaZeile = Arrays.asList(Arrays.stream(z).filter(x -> x.contains("Maria Müller"))
                .findFirst().orElseThrow().split(";", -1));
        assertThat(mariaZeile).hasSize(19);
        assertThat(mariaZeile.get(0)).isEqualTo(maria.getCustomer().getId());
        assertThat(mariaZeile.get(1)).isEqualTo(maria.getId());
        assertThat(mariaZeile.get(5)).isEqualTo("0171 1234567");
        assertThat(mariaZeile.get(6)).isEqualTo("1990-05-17");
        assertThat(mariaZeile.get(7)).isEqualTo("Kaffee");
        assertThat(mariaZeile.get(8)).isEqualTo("Stempelkarte");
        assertThat(mariaZeile.get(9)).isEqualTo("ja");
        assertThat(mariaZeile.get(10)).isEqualTo("2");
        assertThat(mariaZeile.get(16)).isEqualTo("ja");
        assertThat(mariaZeile.get(15)).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}");

        String aliZeile = Arrays.stream(z).filter(x -> x.contains("Ali Alt")).findFirst().orElseThrow();
        assertThat(aliZeile.split(";", -1)[9]).isEqualTo("nein");
    }

    @Test
    void kundeOhneMail_platzhalterAdresseStehtNichtDrin() throws Exception {
        Shop shop = laden("Ohne Mail");
        Card card = cards.save(Card.create(shop, "Kaffee", "x", 10, "Kaffee"));
        Customer c = customers.save(Customer.createOhneMail());
        customerCards.save(CustomerCard.create(c, card));

        String csv = csv(mockMvc.perform(get(PFAD).header("Authorization", token(shop)))
                .andExpect(status().isOk()).andReturn());
        assertThat(csv).doesNotContain(Customer.OHNE_MAIL_ENDUNG);
    }

    @Test
    void formelnAusKundeneingaben_werdenEntschaerft() throws Exception {
        Shop shop = laden("Injection");
        Card card = cards.save(Card.create(shop, "=1+1", "x", 10, "Kaffee"));
        CustomerCard cc = kunde(card, "=HYPERLINK(\"http://boese.test\";\"klick\")",
                "inj-" + UUID.randomUUID() + "@test.de");
        cc.anmeldedatenErgaenzen(null, "+49 171 1234567");
        customerCards.save(cc);
        kunde(card, "@SUMME(A1)", "inj2-" + UUID.randomUUID() + "@test.de");
        kunde(card, "-2+3", "inj3-" + UUID.randomUUID() + "@test.de");

        String csv = csv(mockMvc.perform(get(PFAD).header("Authorization", token(shop)))
                .andExpect(status().isOk()).andReturn());
        // Mit ";" und Anfuehrungszeichen im Namen: gequotet, " verdoppelt, Hochkomma davor.
        assertThat(csv).contains("\"'=HYPERLINK(\"\"http://boese.test\"\";\"\"klick\"\")\"");
        assertThat(csv).contains(";'+49 171 1234567;");
        assertThat(csv).contains(";'@SUMME(A1);");
        assertThat(csv).contains(";'-2+3;");
        assertThat(csv).contains(";'=1+1;");
        // Keine Zelle beginnt mehr mit einem Formelzeichen.
        for (String zeile : zeilen(csv.substring(1))) {
            for (String zelle : zeile.split(";", -1)) {
                String ohneQuote = zelle.startsWith("\"") ? zelle.substring(1) : zelle;
                assertThat(ohneQuote).as(zelle).doesNotStartWith("=").doesNotStartWith("+")
                        .doesNotStartWith("@");
            }
        }
    }

    @Test
    void kopfzeileInDerGewaehltenSprache() throws Exception {
        Shop shop = laden("Sprache");
        String csv = csv(mockMvc.perform(get(PFAD).param("lang", "tr").header("Authorization", token(shop)))
                .andExpect(status().isOk()).andReturn());
        assertThat(csv).startsWith("﻿Müşteri ID;");
        String ar = csv(mockMvc.perform(get(PFAD).param("lang", "ar").header("Authorization", token(shop)))
                .andExpect(status().isOk()).andReturn());
        assertThat(ar).contains("البريد الإلكتروني");
        // Unbekannte Sprache: Deutsch.
        String xx = csv(mockMvc.perform(get(PFAD).param("lang", "xx").header("Authorization", token(shop)))
                .andExpect(status().isOk()).andReturn());
        assertThat(xx).startsWith("﻿Kunden-ID;");
    }

    @Test
    void kette_inhaberBekommtAlleFilialen() throws Exception {
        // Filialen sind Orte (ShopOrt) DESSELBEN Ladens: die Karten und damit
        // die Kunden aller Filialen haengen am Hauptkonto.
        Shop kette = laden("Kette");
        kette.setTarif(Tarif.KETTE);
        kette = shops.save(kette);
        Card card = cards.save(Card.create(kette, "Brötchen", "x", 10, "Brötchen"));
        kunde(card, "Kunde Filiale Nord", "nord-" + UUID.randomUUID() + "@test.de");
        kunde(card, "Kunde Filiale Süd", "sued-" + UUID.randomUUID() + "@test.de");

        String csv = csv(mockMvc.perform(get(PFAD).header("Authorization", token(kette)))
                .andExpect(status().isOk()).andReturn());
        assertThat(csv).contains("Kunde Filiale Nord").contains("Kunde Filiale Süd");
    }

    @Test
    void gesperrterLaden_darfWeiterExportieren() throws Exception {
        Shop shop = laden("Gesperrt");
        // Testphase samt Schonfrist lange vorbei = gesperrt (Scanner, Nachrichten).
        shop.setTestBis(Instant.now().minus(Duration.ofDays(60)));
        shop = shops.save(shop);
        assertThat(TarifPruefung.testVorbei(shop, Instant.now())).isTrue();
        Card card = cards.save(Card.create(shop, "Kaffee", "x", 10, "Kaffee"));
        kunde(card, "Treue Kundin", "treu-" + UUID.randomUUID() + "@test.de");

        String csv = csv(mockMvc.perform(get(PFAD).header("Authorization", token(shop)))
                .andExpect(status().isOk()).andReturn());
        assertThat(csv).contains("Treue Kundin");

        Shop zahlung = laden("Zahlung offen");
        zahlung.setZahlungGesperrtAb(Instant.now().minus(Duration.ofDays(1)));
        zahlung = shops.save(zahlung);
        mockMvc.perform(get(PFAD).header("Authorization", token(zahlung))).andExpect(status().isOk());
    }

    @Test
    void filialLogin_scannerGeraet_api_undOhneLogin_duerfenNicht() throws Exception {
        mockMvc.perform(get(PFAD).with(user("filiale").roles("FILIALE"))).andExpect(status().isForbidden());
        mockMvc.perform(get(PFAD).with(user("geraet").roles("STAFF"))).andExpect(status().isForbidden());
        mockMvc.perform(get(PFAD).with(user("kasse").roles("API"))).andExpect(status().isForbidden());
        mockMvc.perform(get(PFAD)).andExpect(status().isForbidden());
    }

    @Test
    void echterScannerToken_kommtNichtRan() throws Exception {
        // Ein unbekannter oder echter X-Staff-Token macht hoechstens ROLE_STAFF.
        mockMvc.perform(get(PFAD).header("X-Staff-Token", "irgendwas")).andExpect(status().isForbidden());
    }
}
