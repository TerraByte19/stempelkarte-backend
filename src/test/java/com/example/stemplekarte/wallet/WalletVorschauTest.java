package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.PointsRounding;
import com.example.stemplekarte.model.Reward;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.service.RewardService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.brendamour.jpasskit.signing.PKSigningInformation;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * "In meinem Wallet testen" (WalletVorschau): der Apple-Pass der Testkarte
 * einmal ECHT gebaut und signiert (selbst erzeugtes Zertifikat, wie
 * PassSignaturTest), dazu Pruefung, Drossel und Links.
 *
 * Was nie passieren darf: dass die gespeicherte Karte veraendert wird, dass
 * etwas gespeichert wird, dass die Testkarte sich beim Server anmelden kann
 * (webServiceURL) oder dass der Server ein fremdes Bild abruft.
 */
class WalletVorschauTest {

    private static final String LOGO = "https://bilder.test/stampit/logo-1.png";
    private static final String STEMPEL = "https://bilder.test/stampit/stamp-1.png";

    @TempDir Path ordner;

    private final ObjectMapper json = new ObjectMapper();
    private final CardService cardService = mock(CardService.class);
    private final RewardService rewardService = mock(RewardService.class);
    private final GoogleWalletService google = mock(GoogleWalletService.class);
    private ApplePassService apple;
    private WalletVorschau vorschau;
    private Shop laden;
    private Card karte;
    private final Instant jetzt = Instant.parse("2026-12-15T10:00:00Z");

    @BeforeEach
    void aufbau() throws Exception {
        AppProperties props = mock(AppProperties.class);
        when(props.baseUrl()).thenReturn("https://api.test");
        when(props.apple()).thenReturn(
                new AppProperties.Apple("pass.test.karte", "TEAM", "Org", null, null, null, null, null));
        PassTemplateGenerator vorlagen = new PassTemplateGenerator(rewardService);
        ReflectionTestUtils.setField(vorlagen, "uploadPath", ordner.toString());
        apple = new ApplePassService(props, vorlagen, rewardService);

        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair schluessel = gen.generateKeyPair();
        X500Name name = new X500Name("CN=Stampit Test");
        X509CertificateHolder holder = new JcaX509v3CertificateBuilder(name, BigInteger.ONE,
                Date.from(jetzt.minus(1, ChronoUnit.DAYS)), Date.from(Instant.now().plus(1, ChronoUnit.DAYS)),
                name, schluessel.getPublic())
                .build(new JcaContentSignerBuilder("SHA256withRSA").build(schluessel.getPrivate()));
        X509Certificate zertifikat = new JcaX509CertificateConverter().getCertificate(holder);
        apple.signingInfo(new PKSigningInformation(zertifikat, schluessel.getPrivate(), zertifikat));

        vorschau = new WalletVorschau(cardService, rewardService, apple, google, props);

        laden = Shop.create("vorschau@test.invalid", "hash", "Café Mokka", 3);
        karte = Card.create(laden, "Kaffeekarte", "x", 10, "Gratis Kaffee");
        karte.setLogoUrl(LOGO);
        karte.setStampIconListe(List.of(STEMPEL));
        when(cardService.getByIdAndShop(karte.getId(), laden)).thenReturn(karte);
    }

    private static WalletVorschau.Design design(String bg, String fg, String label) {
        return new WalletVorschau.Design("Testname", "Gratis Kuchen", 8, null, bg, fg, label,
                null, null, null, "number", null, null, null, null, null, "de");
    }

    private static WalletVorschau.Design nurBilder(String logo, String strip, List<String> stempel) {
        return new WalletVorschau.Design(null, null, null, null, null, null, null,
                logo, null, strip, null, null, null, null, null, stempel, null);
    }

    private static Map<String, byte[]> entpacke(byte[] zip) throws Exception {
        Map<String, byte[]> dateien = new HashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) dateien.put(e.getName(), in.readAllBytes());
        }
        return dateien;
    }

    private JsonNode passJson(WalletVorschau.Link link) throws Exception {
        String token = link.url().substring(link.url().lastIndexOf('/') + 1);
        WalletVorschau.Abholung a = vorschau.abholen(token, jetzt).orElseThrow();
        Map<String, byte[]> dateien = entpacke(a.pkpass());
        assertThat(dateien).containsKeys("pass.json", "manifest.json", "signature", "icon.png", "logo.png");
        return json.readTree(dateien.get("pass.json"));
    }

    private static List<String> keys(JsonNode felder) {
        List<String> k = new ArrayList<>();
        felder.forEach(f -> k.add(f.path("key").asText()));
        return k;
    }

    // ── Der Pass ────────────────────────────────────────────────────────

    @Test
    void applePass_traegtDasUngespeicherteDesign_undIstAlsTestMarkiert() throws Exception {
        WalletVorschau.Link link = vorschau.apple(laden, karte.getId(),
                design("#102030", "#FAFAFA", "#C0C0C0"), jetzt);

        assertThat(link.url()).startsWith("https://api.test/api/public/wallet-vorschau/");
        assertThat(link.gueltigBis()).isEqualTo(jetzt.plus(WalletVorschau.GUELTIG));

        JsonNode p = passJson(link);
        assertThat(p.path("serialNumber").asText()).isEqualTo("VORSCHAU-" + karte.getId());
        assertThat(p.path("backgroundColor").asText()).isEqualTo("rgb(16,32,48)");
        assertThat(p.path("foregroundColor").asText()).isEqualTo("rgb(250,250,250)");
        assertThat(p.path("labelColor").asText()).isEqualTo("rgb(192,192,192)");
        assertThat(p.path("description").asText()).isEqualTo("TEST: Testname");
        assertThat(p.path("organizationName").asText()).isEqualTo("Café Mokka");
        assertThat(p.path("sharingProhibited").asBoolean()).isTrue();
        // Ohne Anmeldung beim Server: kein Update, kein Push, keine Registrierung.
        assertThat(p.has("webServiceURL")).isFalse();
        assertThat(p.has("authenticationToken")).isFalse();
        assertThat(p.path("locations").isEmpty()).isTrue();
        assertThat(p.path("barcodes").get(0).path("message").asText()).isEqualTo("SK:VORSCHAU-" + karte.getId());

        JsonNode felder = p.path("storeCard");
        // Neue Stempelzahl 8, drei Stempel: noch 5.
        assertThat(felder.path("headerFields").get(0).path("value").asText()).isEqualTo("3/8");
        assertThat(felder.path("primaryFields").get(0).path("value").asText()).isEqualTo("5");
        assertThat(felder.path("secondaryFields").get(0).path("value").asText()).isEqualTo("Gratis Kuchen");
        assertThat(felder.path("auxiliaryFields").get(0).path("value").asText()).isEqualTo("TEST · Max Muster");
        assertThat(keys(felder.path("backFields"))).contains("vorschau").doesNotContain("karte-link");
    }

    @Test
    void gespeicherteKarte_bleibtUnberuehrt_undNichtsWirdGespeichert() throws Exception {
        vorschau.apple(laden, karte.getId(), design("#000000", "#111111", "#222222"), jetzt);

        assertThat(karte.getName()).isEqualTo("Kaffeekarte");
        assertThat(karte.getRewardThreshold()).isEqualTo(10);
        assertThat(karte.getRewardText()).isEqualTo("Gratis Kaffee");
        assertThat(karte.getColorBackground()).isEqualTo("#3C3489");
        verify(cardService, never()).save(any());
    }

    @Test
    void vorlagenOrdner_wirdNachDemSignierenGeloescht() throws Exception {
        vorschau.apple(laden, karte.getId(), design("#102030", "#FFFFFF", "#FFFFFF"), jetzt);

        Path vorlagen = ordner.resolve("pass-templates");
        try (var liste = Files.list(vorlagen)) {
            assertThat(liste.map(p -> p.getFileName().toString()))
                    .noneMatch(n -> n.startsWith("VORSCHAU-"));
        }
    }

    @Test
    void vorlageLoeschen_ruehrtKeinenFremdenOrdnerAn() throws Exception {
        PassTemplateGenerator vorlagen = new PassTemplateGenerator(rewardService);
        ReflectionTestUtils.setField(vorlagen, "uploadPath", ordner.toString());
        Path echt = Files.createDirectories(ordner.resolve("pass-templates").resolve("CC-1234.pass"));
        Files.writeString(echt.resolve("pass.json"), "{}");
        Path daneben = Files.createDirectories(ordner.resolve("VORSCHAU-X.pass"));

        vorlagen.vorschauVorlageLoeschen(echt.toString());
        vorlagen.vorschauVorlageLoeschen(daneben.toString());
        vorlagen.vorschauVorlageLoeschen(ordner.resolve("pass-templates").resolve("..").toString());

        assertThat(echt.resolve("pass.json")).exists();
        assertThat(daneben).exists();
    }

    @Test
    void mitgliedskarte_zeigtTestStattNummer() throws Exception {
        Card mitglied = Card.createMember(laden, "Club", "x");
        when(cardService.getByIdAndShop(mitglied.getId(), laden)).thenReturn(mitglied);

        JsonNode p = passJson(vorschau.apple(laden, mitglied.getId(), null, jetzt));
        JsonNode felder = p.path("storeCard");
        assertThat(felder.path("headerFields").get(0).path("value").asText()).isEqualTo("3");
        assertThat(felder.path("auxiliaryFields").get(0).path("value").asText()).isEqualTo("TEST");
        assertThat(felder.path("primaryFields").get(0).path("value").asText()).isEqualTo("TEST · Max Muster");
    }

    @Test
    void punktekarte_haelfteDerBilligstenPraemie() throws Exception {
        Card punkte = Card.createPoints(laden, "Punkte", "x", 100, PointsRounding.GENAU);
        when(cardService.getByIdAndShop(punkte.getId(), laden)).thenReturn(punkte);
        Reward kaffee = mock(Reward.class);
        when(kaffee.getName()).thenReturn("Kaffee");
        when(kaffee.getId()).thenReturn("R1");
        when(kaffee.getCostPointsX100()).thenReturn(1000L);
        when(rewardService.list(any())).thenReturn(List.of(kaffee));

        JsonNode p = passJson(vorschau.apple(laden, punkte.getId(), null, jetzt));
        assertThat(p.path("storeCard").path("headerFields").get(0).path("value").asText()).isEqualTo("5");
    }

    @Test
    void spracheDerTestkarte_folgtDemEditor() throws Exception {
        WalletVorschau.Design en = new WalletVorschau.Design(null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, "en");
        JsonNode p = passJson(vorschau.apple(laden, karte.getId(), en, jetzt));
        assertThat(p.path("storeCard").path("auxiliaryFields").get(0).path("value").asText())
                .isEqualTo("TEST · Max Sample");
    }

    // ── Google ──────────────────────────────────────────────────────────

    @Test
    void google_linkLeitetWeiter_undTestkarteTraegtDasDesign() {
        when(google.istBereit()).thenReturn(true);
        org.mockito.ArgumentCaptor<CustomerCard> test = org.mockito.ArgumentCaptor.forClass(CustomerCard.class);
        when(google.vorschauSaveUrl(test.capture())).thenReturn("https://pay.google.com/gp/v/save/abc");

        WalletVorschau.Link link = vorschau.google(laden, karte.getId(), design("#102030", "#FFFFFF", "#FFFFFF"), jetzt);

        String token = link.url().substring(link.url().lastIndexOf('/') + 1);
        assertThat(vorschau.abholen(token, jetzt).orElseThrow().googleUrl())
                .isEqualTo("https://pay.google.com/gp/v/save/abc");
        assertThat(test.getValue().getId()).isEqualTo("VORSCHAU-" + karte.getId());
        assertThat(test.getValue().getCard().getColorBackground()).isEqualTo("#102030");
        assertThat(test.getValue().getCard().getName()).isEqualTo("Testname");
        assertThat(karte.getColorBackground()).isNotEqualTo("#102030");
    }

    @Test
    void google_nichtEingerichtet_503_undKeineDrossel() {
        when(google.istBereit()).thenReturn(false);
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> vorschau.google(laden, karte.getId(), null, jetzt))
                    .isInstanceOf(IllegalStateException.class);
        }
        verify(google, never()).vorschauSaveUrl(any());
    }

    @Test
    void appleUndGoogle_teilenSichDieDrossel() throws Exception {
        when(google.istBereit()).thenReturn(true);
        when(google.vorschauSaveUrl(any())).thenReturn("https://pay.google.com/gp/v/save/abc");
        for (int i = 0; i < WalletVorschau.MAX_JE_MINUTE; i++) vorschau.google(laden, karte.getId(), null, jetzt);
        assertThatThrownBy(() -> vorschau.apple(laden, karte.getId(), null, jetzt))
                .isInstanceOf(ResponseStatusException.class);
    }

    // ── Pruefen wie beim Speichern ──────────────────────────────────────

    @Test
    void falscheFarbe_400_undKeinPassGebaut() {
        assertThatThrownBy(() -> vorschau.apple(laden, karte.getId(), design("rot", "#FFFFFF", "#FFFFFF"), jetzt))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(vorschau.anzahlLinks()).isZero();
    }

    @Test
    void grenzenWieBeimSpeichern() {
        Card k = karte;
        assertThatThrownBy(() -> WalletVorschau.vorschauKarte(k, laden, new WalletVorschau.Design(
                "x".repeat(19), null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null))).isInstanceOf(IllegalArgumentException.class);
        for (int schwelle : new int[] {0, 101}) {
            assertThatThrownBy(() -> WalletVorschau.vorschauKarte(k, laden, new WalletVorschau.Design(
                    null, null, schwelle, null, null, null, null, null, null, null,
                    null, null, null, null, null, null, null))).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> WalletVorschau.vorschauKarte(k, laden, new WalletVorschau.Design(
                null, null, null, "x".repeat(21), null, null, null, null, null, null,
                null, null, null, null, null, null, null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WalletVorschau.vorschauKarte(k, laden, new WalletVorschau.Design(
                null, "x".repeat(256), null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WalletVorschau.vorschauKarte(k, laden, new WalletVorschau.Design(
                null, null, null, null, null, null, null, null, null, null,
                "grid;drop", null, null, null, null, null, null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WalletVorschau.vorschauKarte(k, laden, new WalletVorschau.Design(
                null, null, null, null, null, null, null, null, null, null,
                null, null, null, "blau", null, null, null))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nurBilderDieSchonAnKarteOderLadenHaengen() {
        for (String fremd : List.of("https://evil.example/x.png", "http://169.254.169.254/latest/meta-data/",
                "https://res.cloudinary.com/anderer-laden/logo.png", "file:///etc/passwd")) {
            assertThatThrownBy(() -> WalletVorschau.vorschauKarte(karte, laden, nurBilder(fremd, null, null)))
                    .as(fremd).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> WalletVorschau.vorschauKarte(karte, laden, nurBilder(null, fremd, null)))
                    .as(fremd).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> WalletVorschau.vorschauKarte(karte, laden, nurBilder(null, null, List.of(STEMPEL, fremd))))
                    .as(fremd).isInstanceOf(IllegalArgumentException.class);
        }
        Card ok = WalletVorschau.vorschauKarte(karte, laden, nurBilder(LOGO, "", List.of(STEMPEL)));
        assertThat(ok.getLogoUrl()).isEqualTo(LOGO);
        assertThat(ok.getStripImageUrl()).isNull();
        assertThat(ok.getStampIconListe()).containsExactly(STEMPEL);

        Card ohneLogo = WalletVorschau.vorschauKarte(karte, laden, nurBilder("", null, List.of()));
        assertThat(ohneLogo.getLogoUrl()).isNull();
        assertThat(ohneLogo.getStampIconListe()).isEmpty();
        // Die gespeicherte Karte behaelt alles.
        assertThat(karte.getLogoUrl()).isEqualTo(LOGO);
        assertThat(karte.getStampIconListe()).containsExactly(STEMPEL);
    }

    @Test
    void zuVieleStempelBilder_400() {
        List<String> elf = new ArrayList<>(java.util.Collections.nCopies(11, STEMPEL));
        assertThatThrownBy(() -> WalletVorschau.vorschauKarte(karte, laden, nurBilder(null, null, elf)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void belohnungUndStempelzahl_nurBeiDerStempelkarte() {
        Card paket = Card.createPackage(laden, "10er", "x", 10, "Kurse");
        Card k = WalletVorschau.vorschauKarte(paket, laden, design(null, null, null));
        assertThat(k.getRewardThreshold()).isEqualTo(10);
        assertThat(k.getRewardText()).isEmpty();
        assertThat(k.getName()).isEqualTo("Testname");
    }

    @Test
    void geloeschteKarte_404() {
        karte.setActive(false);
        assertThatThrownBy(() -> vorschau.apple(laden, karte.getId(), null, jetzt))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void ohneZertifikat_503StattDrossel() {
        apple.signingInfo(null);
        assertThatThrownBy(() -> vorschau.apple(laden, karte.getId(), null, jetzt))
                .isInstanceOf(IllegalStateException.class);
    }

    // ── Erfundener Stand ────────────────────────────────────────────────

    @Test
    void testKarte_nieVoll() {
        for (int[] fall : new int[][] {{10, 3}, {4, 3}, {3, 2}, {2, 1}, {1, 0}}) {
            Card c = Card.create(laden, "K", "x", fall[0], "R");
            assertThat(WalletVorschau.testKarte(c, "de", List.of()).getStamps()).as("Schwelle " + fall[0])
                    .isEqualTo(fall[1]);
        }
        Card paket = Card.createPackage(laden, "10er", "x", 10, "Kurse");
        assertThat(WalletVorschau.testKarte(paket, "de", List.of()).getPaketRest()).isEqualTo(7);
        Card klein = Card.createPackage(laden, "2er", "x", 2, "Kurse");
        assertThat(WalletVorschau.testKarte(klein, "de", List.of()).getPaketRest()).isEqualTo(1);
    }

    // ── Drossel und Links ───────────────────────────────────────────────

    @Test
    void drossel_5JeMinuteUndLaden_429() {
        for (int i = 0; i < WalletVorschau.MAX_JE_MINUTE; i++) vorschau.drosseln(laden, jetzt.plusSeconds(i));
        assertThatThrownBy(() -> vorschau.drosseln(laden, jetzt.plusSeconds(10)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
        // Ein anderer Laden ist davon frei, und nach einer Minute geht es wieder.
        vorschau.drosseln(Shop.create("b@test.invalid", "hash", "B", 3), jetzt.plusSeconds(10));
        vorschau.drosseln(laden, jetzt.plusSeconds(70));
    }

    @Test
    void drossel_30JeStunde() {
        for (int i = 0; i < WalletVorschau.MAX_JE_STUNDE; i++) vorschau.drosseln(laden, jetzt.plusSeconds(i * 61L));
        assertThatThrownBy(() -> vorschau.drosseln(laden, jetzt.plusSeconds(WalletVorschau.MAX_JE_STUNDE * 61L)))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void link_giltZehnMinuten_undIstNichtZuErraten() {
        WalletVorschau.Abholung a = new WalletVorschau.Abholung(new byte[] {1}, "x.pkpass", null);
        WalletVorschau.Link l1 = vorschau.ablegen(a, jetzt);
        WalletVorschau.Link l2 = vorschau.ablegen(a, jetzt);
        String t1 = l1.url().substring(l1.url().lastIndexOf('/') + 1);
        String t2 = l2.url().substring(l2.url().lastIndexOf('/') + 1);

        assertThat(t1).hasSize(32).matches("[A-Za-z0-9_-]+").isNotEqualTo(t2);
        assertThat(vorschau.abholen(t1, jetzt.plusSeconds(599))).isPresent();
        assertThat(vorschau.abholen(t1, jetzt.plusSeconds(600))).isEmpty();
        assertThat(vorschau.abholen("../../etc/passwd", jetzt)).isEmpty();
        assertThat(vorschau.abholen(null, jetzt)).isEmpty();
        assertThat(vorschau.abholen("A".repeat(32), jetzt)).isEmpty();
    }

    @Test
    void hoechstens200Links_derAeltesteFaellt() {
        WalletVorschau.Abholung a = new WalletVorschau.Abholung(new byte[] {1}, "x.pkpass", null);
        WalletVorschau.Link erster = vorschau.ablegen(a, jetzt);
        for (int i = 1; i <= WalletVorschau.MAX_LINKS; i++) vorschau.ablegen(a, jetzt.plusMillis(i));

        assertThat(vorschau.anzahlLinks()).isEqualTo(WalletVorschau.MAX_LINKS);
        String t = erster.url().substring(erster.url().lastIndexOf('/') + 1);
        assertThat(vorschau.abholen(t, jetzt.plusSeconds(1))).isEmpty();
    }

    @Test
    void erlaubteBilder_ohneLeere() {
        assertThat(WalletVorschau.erlaubteBilder(karte, laden)).containsExactlyInAnyOrder(LOGO, STEMPEL);
        assertThat(Arrays.asList(CustomerCard.VORSCHAU_PRAEFIX)).containsExactly("VORSCHAU-");
    }
}
