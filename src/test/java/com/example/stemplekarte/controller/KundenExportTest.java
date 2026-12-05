package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.PointsRounding;
import com.example.stemplekarte.model.ScanLog;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopOrt;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.ScanLogRepository;
import com.example.stemplekarte.repository.ShopOrtRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.TarifPruefung;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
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
 * Haelt fest: nur die eigenen Kunden (kein Fremd-Laden), keine internen IDs
 * (die Kunden-ID oeffnet Kundenseiten ohne Anmeldung), Excel-taugliches
 * Format je Sprache, Formeln aus Kundeneingaben werden entschaerft, bei
 * Ketten die Filiale des ersten Besuchs, und nur der Inhaber darf -
 * Filial-Login und Scanner-Geraet nicht. Ein gesperrter Laden (Testphase
 * vorbei, Zahlung offen) darf weiter exportieren: der AVV verspricht ihm
 * seine Daten auch nach der Kuendigung. Und 50.000 Zeilen gehen durch.
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:kundenexport;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class KundenExportTest {

    private static final String PFAD = "/api/shop/kunden/export";
    /** Spalten ohne Filiale: Nr. bis Sprache. */
    private static final int SPALTEN = 18;

    @Autowired private MockMvc mockMvc;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;
    @Autowired private CustomerCardRepository customerCards;
    @Autowired private ShopOrtRepository orte;
    @Autowired private ScanLogRepository scanLogs;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtService jwt;

    private Shop laden(String name) {
        return shops.save(Shop.create("export-" + UUID.randomUUID() + "@test.invalid", "hash", name, 3));
    }

    private CustomerCard kunde(Card card, String name, String email) {
        Customer c = customers.save(Customer.create(name, email));
        return customerCards.save(CustomerCard.create(c, card));
    }

    private static String mail(String vorne) {
        return vorne + "-" + UUID.randomUUID() + "@test.de";
    }

    private String token(Shop s) {
        return "Bearer " + jwt.generateToken(s.getId(), s.getEmail());
    }

    private String csv(Shop s, String lang) throws Exception {
        var anfrage = get(PFAD).header("Authorization", token(s));
        if (lang != null) anfrage = anfrage.param("lang", lang);
        MvcResult r = mockMvc.perform(anfrage).andExpect(status().isOk()).andReturn();
        return new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    private static String[] zeilen(String csv) {
        return csv.substring(1).split("\r\n");
    }

    private static List<String> zeileMit(String csv, String inhalt, String trenner) {
        String z = Arrays.stream(zeilen(csv)).filter(x -> x.contains(inhalt)).findFirst().orElseThrow();
        return Arrays.asList(z.split(trenner, -1));
    }

    @Test
    void inhalt_nurEigeneKunden_mitAllenFeldern() throws Exception {
        Shop shop = laden("Café Eigen");
        Card kaffee = cards.save(Card.create(shop, "Kaffee", "x", 10, "Gratis Kaffee"));
        CustomerCard maria = kunde(kaffee, "Maria Müller", mail("maria"));
        maria.anmeldedatenErgaenzen(LocalDate.of(1990, 5, 17), "0171 1234567");
        maria.addStamp();
        maria.addStamp();
        maria.giveMarketingConsent();
        customerCards.save(maria);
        // Ausgeschaltete Karte: die Daten gehoeren trotzdem dem Laden.
        Card alt = Card.create(shop, "Alte Aktion", "x", 5, "Tee");
        alt.setActive(false);
        alt = cards.save(alt);
        kunde(alt, "Ali Alt", mail("ali"));

        Shop fremd = laden("Fremder Laden");
        Card fremdeKarte = cards.save(Card.create(fremd, "Tee", "x", 5, "Tee"));
        kunde(fremdeKarte, "Fremder Kunde", mail("fremd"));

        MvcResult r = mockMvc.perform(get(PFAD).header("Authorization", token(shop)))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        assertThat(r.getResponse().getHeader("Content-Disposition"))
                .startsWith("attachment;").contains("stampit-kunden-").contains(".csv");

        String csv = new String(r.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("﻿");
        assertThat(csv).doesNotContain("Fremder Kunde");
        String[] z = zeilen(csv);
        assertThat(z).hasSize(3);   // Kopf + zwei eigene Kundenkarten
        assertThat(z[0]).startsWith("Nr.;Name;E-Mail;").endsWith(";Sprache").doesNotContain("Filiale");
        // Laufende Nummer in Anlage-Reihenfolge.
        assertThat(z[1]).startsWith("1;Maria Müller;");
        assertThat(z[2]).startsWith("2;Ali Alt;");

        List<String> m = zeileMit(csv, "Maria Müller", ";");
        assertThat(m).hasSize(SPALTEN);
        assertThat(m.get(4)).isEqualTo("0171 1234567");
        assertThat(m.get(5)).isEqualTo("1990-05-17");
        assertThat(m.get(6)).isEqualTo("Kaffee");
        assertThat(m.get(7)).isEqualTo("Stempelkarte");
        assertThat(m.get(8)).isEqualTo("ja");
        assertThat(m.get(9)).isEqualTo("2");
        assertThat(m.get(14)).matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}");
        assertThat(m.get(15)).isEqualTo("ja");

        assertThat(zeileMit(csv, "Ali Alt", ";").get(8)).isEqualTo("nein");
    }

    @Test
    void keineInternenIds() throws Exception {
        // Die Kunden-ID oeffnet /api/customer/{id}/... ohne Anmeldung - sie
        // darf nicht in einer Datei stehen, die der Laden weitergibt.
        Shop shop = laden("Ohne IDs");
        Card card = cards.save(Card.create(shop, "Kaffee", "x", 10, "Kaffee"));
        CustomerCard cc = kunde(card, "Ida Intern", mail("ida"));

        String csv = csv(shop, null);
        assertThat(csv).doesNotContain(cc.getCustomer().getId())
                .doesNotContain(cc.getId())
                .doesNotContain(card.getId())
                .doesNotContain("CUST-")
                .doesNotContain(cc.getAuthToken());
    }

    @Test
    void kundeOhneMail_wederPlatzhalterAdresseNochPlatzhalterName() throws Exception {
        Shop shop = laden("Ohne Mail");
        Card card = cards.save(Card.create(shop, "Kaffee", "x", 10, "Kaffee"));
        // Die ersten Kunden ohne Anmeldung wurden noch als "Kunde 12345"
        // gespeichert - Customer.getName() blendet das aus, der Export auch.
        Customer c = Customer.createOhneMail();
        ReflectionTestUtils.setField(c, "name", "Kunde 12345");
        c = customers.save(c);
        customerCards.save(CustomerCard.create(c, card));

        String csv = csv(shop, null);
        assertThat(csv).doesNotContain(Customer.OHNE_MAIL_ENDUNG).doesNotContain("Kunde 12345");
        List<String> z = Arrays.asList(zeilen(csv)[1].split(";", -1));
        assertThat(z.get(0)).isEqualTo("1");
        assertThat(z.get(1)).isEmpty();   // Name
        assertThat(z.get(2)).isEmpty();   // E-Mail
        assertThat(z.get(3)).isEmpty();   // E-Mail bestaetigt
    }

    @Test
    void formelnAusKundeneingaben_werdenEntschaerft() throws Exception {
        Shop shop = laden("Injection");
        Card card = cards.save(Card.create(shop, "=1+1", "x", 10, "Kaffee"));
        CustomerCard cc = kunde(card, "=HYPERLINK(\"http://boese.test\";\"klick\")", mail("inj"));
        cc.anmeldedatenErgaenzen(null, "+49 171 1234567");
        customerCards.save(cc);
        kunde(card, "@SUMME(A1)", mail("inj2"));
        kunde(card, "-2+3", mail("inj3"));

        String csv = csv(shop, null);
        // Mit ";" und Anfuehrungszeichen im Namen: gequotet, " verdoppelt, Hochkomma davor.
        assertThat(csv).contains("\"'=HYPERLINK(\"\"http://boese.test\"\";\"\"klick\"\")\"");
        assertThat(csv).contains(";'+49 171 1234567;");
        assertThat(csv).contains(";'@SUMME(A1);");
        assertThat(csv).contains(";'-2+3;");
        assertThat(csv).contains(";'=1+1;");
        for (String zeile : zeilen(csv)) {
            for (String zelle : zeile.split(";", -1)) {
                String ohneQuote = zelle.startsWith("\"") ? zelle.substring(1) : zelle;
                assertThat(ohneQuote).as(zelle).doesNotStartWith("=").doesNotStartWith("+")
                        .doesNotStartWith("@");
            }
        }
    }

    @Test
    void spracheBestimmtKopfTrennzeichenUndDezimalzeichen() throws Exception {
        Shop shop = laden("Sprache");
        Card punkte = cards.save(Card.createPoints(shop, "Punkte, Plus", "x", 100, PointsRounding.GENAU));
        CustomerCard cc = kunde(punkte, "Paula Punkt", mail("paula"));
        cc.bonusPunkte(1250);
        customerCards.save(cc);

        // Englisch: "," trennt, Punkt als Dezimalzeichen, Kartenname mit Komma gequotet.
        String en = csv(shop, "en");
        assertThat(en).startsWith("﻿No.,Name,Email,");
        assertThat(en).contains(",\"Punkte, Plus\",Points card,yes,,12.5,");

        // Deutsch und Tuerkisch: ";" und Komma.
        assertThat(csv(shop, "de")).contains(";Punkte, Plus;Punktekarte;ja;;12,5;");
        String tr = csv(shop, "tr");
        assertThat(tr).startsWith("﻿No;Ad;E-posta;").contains(";12,5;");
        // Arabisch wie Deutsch (Laeden in Deutschland, deutsches Excel).
        String ar = csv(shop, "ar");
        assertThat(ar).contains("البريد الإلكتروني;").contains(";12,5;");
        // Unbekannte Sprache: Deutsch.
        assertThat(csv(shop, "xx")).startsWith("﻿Nr.;Name;");
    }

    @Test
    void kette_alleFilialen_mitFilialeDesErstenBesuchs() throws Exception {
        // Filialen sind Orte (ShopOrt) DESSELBEN Ladens: die Karten und damit
        // die Kunden aller Filialen haengen am Hauptkonto.
        Shop kette = laden("Kette");
        kette.setTarif(Tarif.KETTE);
        kette = shops.save(kette);
        ShopOrt nord = orte.save(ShopOrt.create(kette, "Filiale Nord", 52.5, 13.4));
        ShopOrt sued = orte.save(ShopOrt.create(kette, "Filiale Süd", 48.1, 11.6));
        Card card = cards.save(Card.create(kette, "Brötchen", "x", 10, "Brötchen"));
        CustomerCard anna = kunde(card, "Anna Nord", mail("anna"));
        CustomerCard bert = kunde(card, "Bert Haupt", mail("bert"));
        CustomerCard cleo = kunde(card, "Cleo Nie", mail("cleo"));
        Instant t = Instant.now().minus(Duration.ofDays(10));
        // Anna: zuerst Nord, spaeter Sued - zaehlt fuer Nord.
        scan(kette, card, anna, nord.getId(), t);
        scan(kette, card, anna, sued.getId(), t.plus(Duration.ofDays(2)));
        // Bert: zuerst am Hauptstandort (kein Ort), dann Sued.
        scan(kette, card, bert, null, t.plus(Duration.ofDays(1)));
        scan(kette, card, bert, sued.getId(), t.plus(Duration.ofDays(3)));
        // Cleo: nie gescannt.
        // Dora: erster Scan gleichzeitig am Hauptstandort und in Sued -
        // immer der Hauptstandort, nicht je nach Datenbank mal so, mal so.
        CustomerCard dora = kunde(card, "Dora Gleich", mail("dora"));
        scan(kette, card, dora, sued.getId(), t);
        scan(kette, card, dora, null, t);

        String csv = csv(kette, null);
        assertThat(zeilen(csv)[0]).endsWith(";Sprache;Filiale (erster Besuch)");
        assertThat(zeileMit(csv, "Anna Nord", ";")).hasSize(SPALTEN + 1).last().isEqualTo("Filiale Nord");
        assertThat(zeileMit(csv, "Bert Haupt", ";")).last().isEqualTo("Hauptstandort");
        assertThat(zeileMit(csv, "Cleo Nie", ";")).last().isEqualTo("");
        assertThat(zeileMit(csv, "Dora Gleich", ";")).last().isEqualTo("Hauptstandort");

        assertThat(zeileMit(csv(kette, "en"), "Bert Haupt", ",")).last().isEqualTo("Main location");
    }

    private void scan(Shop shop, Card card, CustomerCard cc, String ortId, Instant am) {
        ScanLog l = ScanLog.create(shop.getId(), card.getId(), cc.getCustomer().getId(), 1, 0, "Kasse", ortId);
        ReflectionTestUtils.setField(l, "scannedAt", am);
        scanLogs.save(l);
    }

    @Test
    void gesperrterLaden_darfWeiterExportieren() throws Exception {
        Shop shop = laden("Gesperrt");
        // Testphase samt Schonfrist lange vorbei = gesperrt (Scanner, Nachrichten).
        shop.setTestBis(Instant.now().minus(Duration.ofDays(60)));
        shop = shops.save(shop);
        assertThat(TarifPruefung.testVorbei(shop, Instant.now())).isTrue();
        Card card = cards.save(Card.create(shop, "Kaffee", "x", 10, "Kaffee"));
        kunde(card, "Treue Kundin", mail("treu"));

        assertThat(csv(shop, null)).contains("Treue Kundin");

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
        // Ein unbekannter X-Staff-Token macht hoechstens ROLE_STAFF.
        mockMvc.perform(get(PFAD).header("X-Staff-Token", "irgendwas")).andExpect(status().isForbidden());
    }

    @Test
    void protokolliertWerExportiert_ohneKundendaten(CapturedOutput log) throws Exception {
        Shop shop = laden("Protokoll");
        Card card = cards.save(Card.create(shop, "Kaffee", "x", 10, "Kaffee"));
        String adresse = mail("geheim");
        kunde(card, "Geheim Kunde", adresse);

        csv(shop, null);
        assertThat(log.getOut()).contains("[EXPORT] Laden " + shop.getId() + " hat Kundendaten exportiert (1 Zeilen");
        assertThat(log.getOut()).doesNotContain("Geheim Kunde").doesNotContain(adresse);
    }

    @Test
    void fuenfzigtausendZeilen() throws Exception {
        // Gestreamt aus einer Projektion: so viele Kundenkarten muessen
        // durchgehen, ohne dass jede als Entity im Speicher haengen bleibt.
        // Direkt per JDBC angelegt - 100.000 JPA-Speicherungen dauerten zu lange.
        Shop shop = laden("Gross");
        Card card = cards.save(Card.create(shop, "Kaffee", "x", 10, "Kaffee"));
        int anzahl = 50_000;
        String vorne = UUID.randomUUID().toString().substring(0, 8);
        Timestamp jetzt = Timestamp.from(Instant.now());
        List<Object[]> kunden = new ArrayList<>(anzahl);
        List<Object[]> karten = new ArrayList<>(anzahl);
        for (int i = 0; i < anzahl; i++) {
            String kid = "CUST-" + vorne + "-" + i;
            kunden.add(new Object[]{kid, "Kunde " + i, "k" + i + "-" + vorne + "@gross.test", jetzt});
            karten.add(new Object[]{"CC-" + vorne + "-" + i, kid, card.getId(), i % 10,
                    Timestamp.from(Instant.parse("2026-01-01T00:00:00Z").plusSeconds(i)), jetzt});
        }
        jdbc.batchUpdate("insert into customers (id, name, email, created_at, email_confirmed) "
                + "values (?, ?, ?, ?, false)", kunden);
        jdbc.batchUpdate("insert into customer_cards (id, customer_id, card_id, stamps, total_rewards, points_x100, "
                + "auth_token, created_at, updated_at, marketing_consent) values (?, ?, ?, ?, 0, 0, 'x', ?, ?, false)",
                karten);

        String csv = csv(shop, null);
        String[] z = zeilen(csv);
        assertThat(z).hasSize(anzahl + 1);
        assertThat(z[1]).startsWith("1;Kunde 0;");
        assertThat(z[anzahl]).startsWith(anzahl + ";Kunde " + (anzahl - 1) + ";");
    }
}
