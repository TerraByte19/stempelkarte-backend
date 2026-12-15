package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.ApiKey;
import com.example.stemplekarte.model.Automation;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.FilialZugang;
import com.example.stemplekarte.model.Kampagne;
import com.example.stemplekarte.model.KampagneEmpfaenger;
import com.example.stemplekarte.model.KorrekturLog;
import com.example.stemplekarte.model.NfcTag;
import com.example.stemplekarte.model.PointsBooking;
import com.example.stemplekarte.model.PointsRounding;
import com.example.stemplekarte.model.Reward;
import com.example.stemplekarte.model.Rueckmeldung;
import com.example.stemplekarte.model.ScanLog;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopOrt;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.ApiKeyRepository;
import com.example.stemplekarte.repository.AutomationRepository;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.FilialZugangRepository;
import com.example.stemplekarte.repository.KampagneEmpfaengerRepository;
import com.example.stemplekarte.repository.KampagneRepository;
import com.example.stemplekarte.repository.KorrekturLogRepository;
import com.example.stemplekarte.repository.NfcTagRepository;
import com.example.stemplekarte.repository.PointsBookingRepository;
import com.example.stemplekarte.repository.RewardRepository;
import com.example.stemplekarte.repository.RueckmeldungRepository;
import com.example.stemplekarte.repository.ScanLogRepository;
import com.example.stemplekarte.repository.ShopOrtRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.TarifPruefung;
import com.example.stemplekarte.service.Zielgruppe;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * "Alle Daten herunterladen" (ZIP) durch die ECHTE Filterkette.
 *
 * Haelt fest: alle Dateien samt LIESMICH, nur Daten des eigenen Ladens
 * (auch nicht ueber Kunden, die in zwei Laeden Karten haben), keine
 * Geheimnisse und keine internen IDs, Kurzzeichen verbinden die Dateien,
 * Kette mit allen Filialen, gesperrt und nach "Konto loeschen" weiter
 * erlaubt, nur der Inhaber (nicht Filiale, Geraet, Schnittstelle,
 * Support-Zugang), Drossel 5 je Stunde, Protokollzeile ohne Kundendaten.
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:datenexport;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class DatenExportTest {

    private static final String PFAD = "/api/shop/daten/export";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired private MockMvc mockMvc;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;
    @Autowired private CustomerCardRepository customerCards;
    @Autowired private ShopOrtRepository orte;
    @Autowired private ScanLogRepository scanLogs;
    @Autowired private PointsBookingRepository buchungen;
    @Autowired private RewardRepository praemien;
    @Autowired private StaffTokenRepository geraete;
    @Autowired private FilialZugangRepository filialZugaenge;
    @Autowired private ApiKeyRepository apiKeys;
    @Autowired private NfcTagRepository nfcTags;
    @Autowired private RueckmeldungRepository rueckmeldungen;
    @Autowired private KorrekturLogRepository korrekturen;
    @Autowired private KampagneRepository kampagnen;
    @Autowired private KampagneEmpfaengerRepository empfaenger;
    @Autowired private AutomationRepository automationen;
    @Autowired private JwtService jwt;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;

    private Shop laden(String name) {
        return shops.save(Shop.create("daten-" + UUID.randomUUID() + "@test.invalid",
                "$2a$10$GEHEIMERHASH" + UUID.randomUUID(), name, 3));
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

    /** Laedt die ZIP und gibt Dateiname -> Inhalt (UTF-8) zurueck. */
    private Map<String, String> zip(Shop s) throws Exception {
        MvcResult r = mockMvc.perform(get(PFAD).header("Authorization", token(s)))
                .andExpect(status().isOk()).andReturn();
        return entpacke(r.getResponse().getContentAsByteArray());
    }

    private static Map<String, String> entpacke(byte[] bytes) throws Exception {
        Map<String, String> dateien = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                dateien.put(e.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return dateien;
    }

    /** Zeilen ohne BOM; Zelle i einer Zeile, die inhalt enthaelt. */
    private static String[] zeilen(String csv) {
        return csv.substring(1).split("\r\n");
    }

    private static List<String> zeileMit(String csv, String inhalt) {
        String z = Arrays.stream(zeilen(csv)).filter(x -> x.contains(inhalt)).findFirst().orElseThrow();
        return Arrays.asList(z.split(";", -1));
    }

    private static int spalte(String csv, String name) {
        return Arrays.asList(zeilen(csv)[0].split(";", -1)).indexOf(name);
    }

    private static String alles(Map<String, String> zip) {
        return String.join("\n", zip.values());
    }

    @Test
    void alleDateien_mitLiesmich_undKoepfen() throws Exception {
        Shop shop = laden("Café Alles");
        MvcResult r = mockMvc.perform(get(PFAD).header("Authorization", token(shop)))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/zip"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn();
        assertThat(r.getResponse().getHeader("Content-Disposition"))
                .startsWith("attachment;").contains("stampit-daten-" + LocalDate.now()).contains(".zip");

        Map<String, String> zip = entpacke(r.getResponse().getContentAsByteArray());
        assertThat(zip.keySet()).containsExactly("LIESMICH.txt", "laden.json", "karten.json", "filialen.csv",
                "kunden.csv", "stempel_verlauf.csv", "punkte_verlauf.csv", "guthaben_konten.csv",
                "guthaben_buchungen.csv", "gutscheine.csv", "guthaben_verlauf.csv", "korrekturen.csv", "bewertungen.csv",
                "kampagnen.csv", "kampagnen_empfaenger.csv", "newsletter.csv", "automationen.csv",
                "auto_nachrichten.csv", "team_geraete.csv", "team_filial_logins.csv", "api_schluessel.csv",
                "nfc_aufsteller.csv", "standort_vorfaelle.csv");
        // LIESMICH erklaert jede andere Datei.
        for (String name : zip.keySet()) {
            if (!name.equals("LIESMICH.txt")) assertThat(zip.get("LIESMICH.txt")).as(name).contains(name);
        }
        assertThat(zip.get("LIESMICH.txt")).contains("Café Alles");
        // Jede CSV: BOM und Kopfzeile, auch wenn leer.
        zip.forEach((name, inhalt) -> {
            if (name.endsWith(".csv")) assertThat(inhalt).as(name).startsWith("﻿").contains("\r\n");
        });
        JsonNode laden = JSON.readTree(zip.get("laden.json"));
        assertThat(laden.get("name").asText()).isEqualTo("Café Alles");
        assertThat(laden.get("format_version").asInt()).isEqualTo(1);
    }

    @Test
    void inhalt_nurEigeneDaten_undKurzzeichenVerbindenDieDateien() throws Exception {
        Shop shop = laden("Eigen");
        Card kaffee = cards.save(Card.create(shop, "Kaffee", "x", 10, "Gratis Kaffee"));
        Card punkte = cards.save(Card.createPoints(shop, "Punkte", "x", 100, PointsRounding.GENAU));
        Reward praemie = praemien.save(Reward.create(punkte, "Croissant", 500, 0));
        CustomerCard maria = kunde(kaffee, "Maria Müller", mail("maria"));
        maria.anmeldedatenErgaenzen(LocalDate.of(1990, 5, 17), "0171 1234567");
        maria.addStamp();
        maria.addStamp();
        maria.giveMarketingConsent();
        customerCards.save(maria);
        ScanLog scan = scanLogs.save(ScanLog.create(shop.getId(), kaffee.getId(), maria.getCustomer().getId(), 2, 0,
                "Kasse 1", null));
        CustomerCard paula = kunde(punkte, "Paula Punkt", mail("paula"));
        buchungen.save(PointsBooking.earn(paula, shop.getId(), 1250, 1250, 100, "Kasse 1"));
        korrekturen.save(KorrekturLog.create(shop.getId(), null, maria.getId(), "Inhaber", 2, 3));
        rueckmeldungen.save(Rueckmeldung.neu(shop, maria.getId(), 5, "Sehr lecker", Instant.now()));
        Automation auto = automationen.save(Automation.neu(shop, "Ruhige zurückholen", "INAKTIV", 30,
                kaffee.getId(), "ALLE", "Wir vermissen dich", true, Instant.now()));
        Kampagne kp = kampagnen.save(Kampagne.starte(shop, "Heute Kuchen", Zielgruppe.ALLE, 1, Instant.now()));
        empfaenger.save(KampagneEmpfaenger.neu(kp.getId(), maria.getId()));

        // Fremder Laden mit einer Kundin, die AUCH bei uns eine Karte hat.
        Shop fremd = laden("Fremder Laden");
        Card fremdeKarte = cards.save(Card.create(fremd, "Fremdtee", "x", 5, "Fremdtee gratis"));
        CustomerCard fremdeKarteVonMaria = customerCards.save(CustomerCard.create(maria.getCustomer(), fremdeKarte));
        for (int i = 0; i < 7; i++) fremdeKarteVonMaria.addStamp();
        customerCards.save(fremdeKarteVonMaria);
        kunde(fremdeKarte, "Fremder Kunde", mail("fremd"));
        scanLogs.save(ScanLog.create(fremd.getId(), fremdeKarte.getId(), maria.getCustomer().getId(), 7, 0,
                "Fremdkasse", null));
        rueckmeldungen.save(Rueckmeldung.neu(fremd, fremdeKarteVonMaria.getId(), 1, "Fremdbewertung", Instant.now()));
        Kampagne fremdKp = kampagnen.save(Kampagne.starte(fremd, "Fremdkampagne", Zielgruppe.ALLE, 1, Instant.now()));
        empfaenger.save(KampagneEmpfaenger.neu(fremdKp.getId(), fremdeKarteVonMaria.getId()));
        geraete.save(StaffToken.create(fremd, "Fremdgeraet"));

        Map<String, String> zip = zip(shop);
        String alles = alles(zip);
        assertThat(alles).doesNotContain("Fremd").doesNotContain(fremd.getName());

        String kunden = zip.get("kunden.csv");
        assertThat(zeilen(kunden)).hasSize(3);   // Kopf + Maria (Kaffee) + Paula; nicht Marias Fremdkarte
        List<String> m = zeileMit(kunden, "Maria Müller");
        assertThat(m.get(spalte(kunden, "telefon"))).isEqualTo("0171 1234567");
        assertThat(m.get(spalte(kunden, "geburtstag"))).isEqualTo("1990-05-17");
        assertThat(m.get(spalte(kunden, "stempel"))).isEqualTo("2");
        assertThat(m.get(spalte(kunden, "werbe_einwilligung"))).isEqualTo("ja");
        assertThat(m.get(spalte(kunden, "einwilligung_am"))).matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}[+-]\\d{2}:\\d{2}");
        assertThat(zeileMit(kunden, "Paula Punkt").get(spalte(kunden, "punkte"))).isEqualTo("0");

        // Kurzzeichen: Maria im Verlauf = Maria in der Kundenliste.
        String kundeRef = m.get(spalte(kunden, "kunde_ref"));
        String kkRef = m.get(spalte(kunden, "kundenkarte_ref"));
        String karteRef = m.get(spalte(kunden, "karte_ref"));
        assertThat(kundeRef).matches("KU-[0-9a-f]{12}");
        assertThat(kkRef).matches("KK-[0-9a-f]{12}");
        List<String> s = zeileMit(zip.get("stempel_verlauf.csv"), "Kasse 1");
        assertThat(zeilen(zip.get("stempel_verlauf.csv"))).hasSize(2);
        assertThat(s.get(1)).isEqualTo(karteRef);
        assertThat(s.get(2)).isEqualTo(kundeRef);
        assertThat(s.get(3)).isEqualTo("2");
        assertThat(s.get(7)).isEqualTo("HAUPT");
        assertThat(zeileMit(zip.get("korrekturen.csv"), "Inhaber").get(1)).isEqualTo(kkRef);
        assertThat(zeileMit(zip.get("bewertungen.csv"), "Sehr lecker").get(1)).isEqualTo(kkRef);
        assertThat(zeilen(zip.get("kampagnen_empfaenger.csv"))).hasSize(2);
        assertThat(zeilen(zip.get("kampagnen_empfaenger.csv"))[1]).contains(kkRef);
        assertThat(zip.get("kampagnen.csv")).contains("Heute Kuchen");
        assertThat(zeileMit(zip.get("automationen.csv"), "Wir vermissen dich")).contains(karteRef);

        String punkteCsv = zip.get("punkte_verlauf.csv");
        List<String> b = zeileMit(punkteCsv, "EARN");
        assertThat(b.get(spalte(punkteCsv, "punkte"))).isEqualTo("12,5");
        assertThat(b.get(spalte(punkteCsv, "einkauf_euro"))).isEqualTo("12,5");
        assertThat(b.get(spalte(punkteCsv, "kundenkarte_ref")))
                .isEqualTo(zeileMit(kunden, "Paula Punkt").get(spalte(kunden, "kundenkarte_ref")));

        JsonNode karten = JSON.readTree(zip.get("karten.json"));
        assertThat(karten).hasSize(2);
        assertThat(karten.get(0).get("name").asText()).isEqualTo("Kaffee");
        assertThat(karten.get(0).get("karte_ref").asText()).isEqualTo(karteRef);
        assertThat(karten.get(0).get("regeln").get("stempel_bis_praemie").asInt()).isEqualTo(10);
        assertThat(karten.get(0).get("regeln").get("praemie_text").asText()).isEqualTo("Gratis Kaffee");
        assertThat(karten.get(1).get("art").asText()).isEqualTo("POINTS");
        assertThat(karten.get(1).get("praemien").get(0).get("name").asText()).isEqualTo("Croissant");
        assertThat(karten.get(1).get("praemien").get(0).get("kosten_punkte").asText()).isEqualTo("5");
        assertThat(praemie.getId()).isNotBlank();
        assertThat(scan.getId()).isNotBlank();
    }

    @Test
    void keineGeheimnisse_undKeineInternenIds() throws Exception {
        Shop shop = laden("Geheim");
        shop.webhookSetzen("https://kasse.test/hook", "whsec_SUPERGEHEIM");
        shop = shops.save(shop);
        Card card = cards.save(Card.create(shop, "Kaffee", "x", 10, "Kaffee"));
        CustomerCard cc = kunde(card, "Ida Intern", mail("ida"));
        StaffToken geraet = geraete.save(StaffToken.create(shop, "Tresen"));
        ApiKey key = apiKeys.save(ApiKey.neu(shop, "Kasse", "sk_PRAEFIX", "HASHDESAPISCHLUESSELS", Instant.now()));
        NfcTag tag = nfcTags.save(NfcTag.create(shop.getId(), card.getId(), null, "Aufsteller Tresen"));

        Map<String, String> zip = zip(shop);
        String alles = alles(zip);
        assertThat(alles)
                .doesNotContain(shop.getPasswordHash()).doesNotContain("GEHEIMERHASH")
                .doesNotContain("whsec_SUPERGEHEIM")
                .doesNotContain(geraet.getToken())
                .doesNotContain("HASHDESAPISCHLUESSELS").doesNotContain("sk_PRAEFIX")
                .doesNotContain(tag.getToken())
                .doesNotContain(cc.getAuthToken())
                .doesNotContain(cc.getCustomer().getId())
                .doesNotContain(cc.getId())
                .doesNotContain(card.getId())
                .doesNotContain(shop.getId())
                .doesNotContain(key.getId());
        // Aber die Dinge selbst sind da.
        assertThat(zip.get("laden.json")).contains("https://kasse.test/hook");
        assertThat(zip.get("team_geraete.csv")).contains("Tresen");
        assertThat(zip.get("api_schluessel.csv")).contains("Kasse");
        assertThat(zip.get("nfc_aufsteller.csv")).contains("Aufsteller Tresen");
        assertThat(zip.get("kunden.csv")).contains("Ida Intern");
    }

    @Test
    void kurzzeichen_jeExportNeu() throws Exception {
        Shop shop = laden("Neu je Export");
        Card card = cards.save(Card.create(shop, "Kaffee", "x", 10, "Kaffee"));
        kunde(card, "Kurt Kurz", mail("kurt"));
        String eins = zeileMit(zip(shop).get("kunden.csv"), "Kurt Kurz").get(0);
        String zwei = zeileMit(zip(shop).get("kunden.csv"), "Kurt Kurz").get(0);
        assertThat(eins).isNotEqualTo(zwei);
    }

    @Test
    void formelnWerdenEntschaerft() throws Exception {
        Shop shop = laden("Injection");
        Card card = cards.save(Card.create(shop, "=1+1", "x", 10, "Kaffee"));
        CustomerCard cc = kunde(card, "=HYPERLINK(\"http://boese.test\";\"klick\")", mail("inj"));
        cc.anmeldedatenErgaenzen(null, "+49 171 1234567");
        customerCards.save(cc);
        rueckmeldungen.save(Rueckmeldung.neu(shop, cc.getId(), 1, "@SUMME(A1)", Instant.now()));

        Map<String, String> zip = zip(shop);
        assertThat(zip.get("kunden.csv")).contains("\"'=HYPERLINK(\"\"http://boese.test\"\";\"\"klick\"\")\"")
                .contains(";'+49 171 1234567;");
        assertThat(zip.get("bewertungen.csv")).contains(";'@SUMME(A1);");
        // In JSON gibt es keine Formeln: der Name steht unveraendert.
        assertThat(JSON.readTree(zip.get("karten.json")).get(0).get("name").asText()).isEqualTo("=1+1");
    }

    @Test
    void kette_hauptkontoBekommtAlleFilialen() throws Exception {
        Shop kette = laden("Kette");
        kette.setTarif(Tarif.KETTE);
        kette = shops.save(kette);
        ShopOrt nord = orte.save(ShopOrt.create(kette, "Filiale Nord", 52.5, 13.4));
        Card card = cards.save(Card.create(kette, "Brötchen", "x", 10, "Brötchen"));
        CustomerCard anna = kunde(card, "Anna Nord", mail("anna"));
        scanLogs.save(ScanLog.create(kette.getId(), card.getId(), anna.getCustomer().getId(), 1, 0, "Nord-Kasse",
                nord.getId()));
        filialZugaenge.save(FilialZugang.create(kette, "nord-login", "$2a$10$FILIALHASH", nord.getId()));
        StaffToken nordGeraet = StaffToken.create(kette, "Nord-Tablet");
        geraete.save(nordGeraet);

        Map<String, String> zip = zip(kette);
        String filialen = zip.get("filialen.csv");
        String nordRef = zeileMit(filialen, "Filiale Nord").get(0);
        assertThat(nordRef).matches("FI-[0-9a-f]{12}");
        assertThat(zeileMit(filialen, "Filiale Nord").get(3)).isEqualTo("52,5");
        assertThat(zeileMit(zip.get("stempel_verlauf.csv"), "Nord-Kasse").get(7)).isEqualTo(nordRef);
        assertThat(zeileMit(zip.get("team_filial_logins.csv"), "nord-login").get(1)).isEqualTo(nordRef);
        assertThat(alles(zip)).doesNotContain("FILIALHASH").doesNotContain(nord.getId());
        assertThat(zip.get("kunden.csv")).contains("Anna Nord");
        assertThat(JSON.readTree(zip.get("laden.json")).get("tarif").asText()).isEqualTo("KETTE");
    }

    @Test
    void gesperrt_zahlungOffen_undNachKontoLoeschen_weiterErlaubt() throws Exception {
        Shop test = laden("Testphase vorbei");
        test.setTestBis(Instant.now().minus(Duration.ofDays(60)));
        test = shops.save(test);
        assertThat(TarifPruefung.testVorbei(test, Instant.now())).isTrue();
        Card card = cards.save(Card.create(test, "Kaffee", "x", 10, "Kaffee"));
        kunde(card, "Treue Kundin", mail("treu"));
        assertThat(zip(test).get("kunden.csv")).contains("Treue Kundin");

        Shop zahlung = laden("Zahlung offen");
        zahlung.setZahlungGesperrtAb(Instant.now().minus(Duration.ofDays(1)));
        zahlung = shops.save(zahlung);
        assertThat(zip(zahlung)).containsKey("kunden.csv");

        Shop weg = laden("Wird geloescht");
        weg.loeschungBeantragen(Instant.now().minus(Duration.ofDays(3)));
        weg = shops.save(weg);
        assertThat(TarifPruefung.sperrGrund(weg)).isEqualTo(TarifPruefung.GRUND_LOESCHUNG);
        JsonNode laden = JSON.readTree(zip(weg).get("laden.json"));
        assertThat(laden.get("loeschung_beantragt_am").asText()).isNotBlank();
    }

    @Test
    void nurDerInhaber() throws Exception {
        mockMvc.perform(get(PFAD).with(user("filiale").roles("FILIALE"))).andExpect(status().isForbidden());
        mockMvc.perform(get(PFAD).with(user("geraet").roles("STAFF"))).andExpect(status().isForbidden());
        mockMvc.perform(get(PFAD).with(user("kasse").roles("API"))).andExpect(status().isForbidden());
        mockMvc.perform(get(PFAD)).andExpect(status().isForbidden());
        mockMvc.perform(get(PFAD).header("X-Staff-Token", "irgendwas")).andExpect(status().isForbidden());

        // Echtes Filial-Login einer Kette: 403, obwohl es zum Laden gehoert.
        Shop kette = laden("Kette Rechte");
        kette.setTarif(Tarif.KETTE);
        kette = shops.save(kette);
        ShopOrt ort = orte.save(ShopOrt.create(kette, "Filiale Ost", 52.5, 13.5));
        FilialZugang z = filialZugaenge.save(FilialZugang.create(kette, "ost-" + UUID.randomUUID(), "hash", ort.getId()));
        mockMvc.perform(get(PFAD).header("Authorization",
                        "Bearer " + jwt.generateFilialToken(z.getId(), kette.getId(), z.getTokenVersion())))
                .andExpect(status().isForbidden());
    }

    @Test
    void supportZugang_409_nicht403() throws Exception {
        Shop shop = laden("Support");
        mockMvc.perform(get(PFAD).header("Authorization", "Bearer " + jwt.generateSupportToken(shop.getId())))
                .andExpect(status().isConflict());
    }

    @Test
    void drossel_fuenfJeStunde_jeLaden() throws Exception {
        Shop shop = laden("Drossel");
        for (int i = 0; i < DatenExportController.MAX_JE_STUNDE; i++) {
            mockMvc.perform(get(PFAD).header("Authorization", token(shop))).andExpect(status().isOk());
        }
        mockMvc.perform(get(PFAD).header("Authorization", token(shop))).andExpect(status().isTooManyRequests());
        // Ein anderer Laden ist davon nicht betroffen.
        Shop anderer = laden("Drossel anderer");
        mockMvc.perform(get(PFAD).header("Authorization", token(anderer))).andExpect(status().isOk());
    }

    @Test
    void zwanzigtausendKundenkarten_undScans_gehenDurch() throws Exception {
        // Gestreamt als Object[] - die Zeilen haengen nicht im Persistenzkontext.
        // Direkt per JDBC angelegt, JPA-Speicherungen dauerten zu lange.
        Shop shop = laden("Gross");
        Card card = cards.save(Card.create(shop, "Kaffee", "x", 10, "Kaffee"));
        int anzahl = 20_000;
        String vorne = UUID.randomUUID().toString().substring(0, 8);
        java.sql.Timestamp jetzt = java.sql.Timestamp.from(Instant.now());
        List<Object[]> kunden = new java.util.ArrayList<>(anzahl);
        List<Object[]> karten = new java.util.ArrayList<>(anzahl);
        List<Object[]> scans = new java.util.ArrayList<>(anzahl);
        for (int i = 0; i < anzahl; i++) {
            String kid = "CUST-" + vorne + "-" + i;
            kunden.add(new Object[]{kid, "Kunde " + i, "k" + i + "-" + vorne + "@gross.test", jetzt});
            karten.add(new Object[]{"CC-" + vorne + "-" + i, kid, card.getId(), i % 10,
                    java.sql.Timestamp.from(Instant.parse("2026-01-01T00:00:00Z").plusSeconds(i)), jetzt});
            scans.add(new Object[]{"SL-" + vorne + "-" + i, shop.getId(), card.getId(), kid, jetzt});
        }
        jdbc.batchUpdate("insert into customers (id, name, email, created_at, email_confirmed) "
                + "values (?, ?, ?, ?, false)", kunden);
        jdbc.batchUpdate("insert into customer_cards (id, customer_id, card_id, stamps, total_rewards, points_x100, "
                + "auth_token, created_at, updated_at, marketing_consent) values (?, ?, ?, ?, 0, 0, 'x', ?, ?, false)",
                karten);
        jdbc.batchUpdate("insert into scan_logs (id, shop_id, card_id, customer_id, stamps_added, rewards_earned, "
                + "scanned_at) values (?, ?, ?, ?, 1, 0, ?)", scans);

        Map<String, String> zip = zip(shop);
        assertThat(zeilen(zip.get("kunden.csv"))).hasSize(anzahl + 1);
        assertThat(zeilen(zip.get("stempel_verlauf.csv"))).hasSize(anzahl + 1);
        assertThat(zeilen(zip.get("kunden.csv"))[anzahl]).contains(";Kunde " + (anzahl - 1) + ";");
    }

    @Test
    void protokolliert_ohneKundendaten(CapturedOutput log) throws Exception {
        Shop shop = laden("Protokoll");
        Card card = cards.save(Card.create(shop, "Kaffee", "x", 10, "Kaffee"));
        String adresse = mail("geheim");
        kunde(card, "Geheim Kunde", adresse);

        zip(shop);
        assertThat(log.getOut()).contains("[EXPORT] Laden " + shop.getId()
                + " hat alle Daten exportiert (ZIP, 23 Dateien, 1 Kundenkarten)");
        assertThat(log.getOut()).doesNotContain("Geheim Kunde").doesNotContain(adresse);
    }
}
