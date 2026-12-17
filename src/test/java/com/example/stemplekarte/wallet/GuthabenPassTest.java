package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.GuthabenArt;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.GuthabenService;
import com.example.stemplekarte.service.GuthabenService.BuchungAnsicht;
import com.example.stemplekarte.service.GuthabenService.KartenAnsicht;
import com.example.stemplekarte.service.RewardService;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.example.stemplekarte.wallet.WalletPruefstand.feld;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Die Guthabenkarte im Apple-Pass, am fertig signierten pass.json geprueft.
 *
 * Worum es geht: der Kopf-Key darf sich nie aendern (sonst meldet iOS die
 * Buchung nicht), der Stand kommt immer frisch aus dem Konto und nicht aus
 * dem Zwischenspeicher, und die private Nachricht steht nur hinten auf der
 * eigenen Karte.
 *
 * Und das Aussehen vorne: der Ladenname steht nur einmal im Kopf (logoText,
 * kein gezeichnetes Text-Logo daneben), es gibt kein Feld "Laden", und lange
 * Kundennamen werden nicht abgeschnitten (vorne Vorname, hinten ganz).
 */
class GuthabenPassTest {

    private static final String ZAHL = "Z".repeat(43), SEITE = "S".repeat(43);

    private static final String NACHRICHT = "Alles Gute!\nSchau mal: https://boese.test <b>\"fett\"</b>";
    private static final LocalDate BIS = LocalDate.of(2029, 12, 31);
    private static final Instant GEBUCHT = Instant.parse("2026-12-15T12:00:00Z");

    @TempDir Path ordner;

    private final GuthabenService guthaben = mock(GuthabenService.class);
    private ApplePassService apple;
    private CustomerCard cc;

    @BeforeEach
    void aufbau() throws Exception {
        apple = WalletPruefstand.apple(ordner, mock(RewardService.class));
        apple.guthabenWallet(new GuthabenWallet(guthaben));
        Shop shop = Shop.create("g@test.invalid", "hash", "Café Mokka", 3);
        cc = CustomerCard.create(Customer.createOhneMail(), Card.createBalance(shop, "Guthaben", "x"));
    }

    private void konto(long cents, boolean abgelaufen, String nachricht, String von) {
        when(guthaben.ansicht(eq(cc.getId()), anyInt())).thenReturn(Optional.of(
                new KartenAnsicht(cc.getId(), cents, BIS, abgelaufen, nachricht, von,
                        List.of(new BuchungAnsicht(GuthabenArt.AUFLADUNG, cents, cents, GEBUCHT, false)),
                        new com.example.stemplekarte.service.GuthabenService.Codes(ZAHL, SEITE))));
    }

    private JsonNode pass() throws Exception { return WalletPruefstand.passJson(apple.generatePass(cc)); }

    private static String wert(JsonNode pass, String seite, String key) {
        return feld(pass, seite, key).path("value").asText();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "de | 13,50 € | Neuer Stand: %@  | GÜLTIG BIS     | Anbieter des Guthabens ist Café Mokka.",
            "en | €13.50  | New balance: %@  | VALID UNTIL    | This balance is provided by Café Mokka.",
            "ar | 13,50 € | رصيدك الجديد: %@ | صالح حتى       | مقدّم هذا الرصيد هو Café Mokka.",
            "tr | 13,50 € | Yeni bakiye: %@  | SON GEÇERLİLİK | Bu bakiyenin sağlayıcısı: Café Mokka."})
    void standGrossUndImKopf_inDerSpracheDesKunden(String lang, String betrag, String meldung, String bis,
                                                   String anbieter) throws Exception {
        cc.getCustomer().setLanguage(lang);
        konto(1350, false, null, null);

        JsonNode p = pass();

        JsonNode kopf = p.path("storeCard").path("headerFields");
        assertThat(kopf).hasSize(1);
        assertThat(kopf.get(0).path("key").asText()).isEqualTo("balance-header");
        assertThat(kopf.get(0).path("value").asText()).isEqualTo(betrag);
        assertThat(kopf.get(0).path("changeMessage").asText()).isEqualTo(meldung);
        assertThat(wert(p, "primaryFields", "balance-big")).isEqualTo(betrag);
        assertThat(feld(p, "secondaryFields", "balance-valid").path("label").asText()).isEqualTo(bis);
        assertThat(wert(p, "secondaryFields", "balance-valid")).isEqualTo("31.12.2029");
        assertThat(feld(p, "secondaryFields", "balance-shop")).as("kein Feld Laden, steht im Kopf").isNull();
        assertThat(wert(p, "backFields", "balance-provider")).isEqualTo(anbieter);
        assertThat(wert(p, "backFields", "balance-validity")).contains("31.12.2029");
        assertThat(p.path("barcodes").get(0).path("message").asText()).isEqualTo("SG:" + ZAHL);
        assertThat(p.path("sharingProhibited").asBoolean()).isTrue();
    }

    @Test
    void nurDerKopfMeldet_sonstKlingeltEsDoppelt() throws Exception {
        konto(1350, false, NACHRICHT, "Anna");
        assertThat(pass().path("storeCard").findValues("changeMessage")).hasSize(1);
    }

    @Test
    void keinStempelUndKeinePraemie() throws Exception {
        konto(1350, false, null, null);
        assertThat(pass().path("storeCard").findValuesAsText("key")).containsExactlyInAnyOrder(
                "balance-header", "balance-big", "balance-valid",
                "balance-validity", "balance-provider", "karte-link");
    }

    // ── Kopf und vordere Zeile ──────────────────────────────────────────

    @Test
    void ladenName_nurEinmal_alsLogoText_ohneGezeichnetesTextLogo() throws Exception {
        konto(1350, false, null, null);
        Map<String, byte[]> dateien = WalletPruefstand.entpacke(apple.generatePass(cc));
        // Vorher: weisses Text-Logo (logo.png) UND logoText - der Name stand doppelt im Kopf.
        assertThat(dateien).doesNotContainKeys("logo.png", "logo@2x.png", "logo@3x.png");
        assertThat(dateien).containsKey("icon.png");
        assertThat(WalletPruefstand.JSON.readTree(dateien.get("pass.json")).path("logoText").asText())
                .isEqualTo("Café Mokka");
    }

    @Test
    void altesTextLogoInDerVorlage_wirdEntfernt() throws Exception {
        konto(1350, false, null, null);
        PassTemplateGenerator vorlagen =
                (PassTemplateGenerator) ReflectionTestUtils.getField(apple, "templateGenerator");
        Path vorlage = Path.of(vorlagen.vorlagenOrdner(cc));
        Files.createDirectories(vorlage);
        for (String n : List.of("logo.png", "logo@2x.png", "logo@3x.png")) {
            Files.write(vorlage.resolve(n), new byte[]{1, 2, 3});
        }

        assertThat(WalletPruefstand.entpacke(apple.generatePass(cc)))
                .doesNotContainKeys("logo.png", "logo@2x.png", "logo@3x.png");
    }

    @Test
    void stempelkarte_behaeltIhrTextLogo() throws Exception {
        Card stempel = Card.create(cc.getCard().getShop(), "Kaffee", "10 Stempel", 10, "Gratis Kaffee");
        Map<String, byte[]> dateien = WalletPruefstand.entpacke(
                apple.generatePass(CustomerCard.create(Customer.createOhneMail(), stempel)));
        assertThat(dateien).containsKeys("logo.png", "logo@2x.png", "logo@3x.png");
    }

    @Test
    void langerKundenname_vorneNurVorname_hintenGanz() throws Exception {
        cc = CustomerCard.create(Customer.create("Maximilian Mustermann-Schulz", "max@test.invalid"), cc.getCard());
        konto(1350, false, null, null);
        JsonNode p = pass();
        // Vorne eine Zeile mit genau zwei Feldern: Gueltig bis und Kunde.
        assertThat(p.path("storeCard").path("secondaryFields").findValuesAsText("key"))
                .containsExactly("balance-valid");
        assertThat(p.path("storeCard").path("auxiliaryFields").findValuesAsText("key"))
                .containsExactly("name");
        assertThat(wert(p, "auxiliaryFields", "name")).isEqualTo("Maximilian");
        assertThat(wert(p, "backFields", "name-ganz")).isEqualTo("Maximilian Mustermann-Schulz");
    }

    @Test
    void kurzerKundenname_ganzVorne_hintenNichtNochmal() throws Exception {
        cc = CustomerCard.create(Customer.create("Anna", "anna@test.invalid"), cc.getCard());
        konto(1350, false, null, null);
        JsonNode p = pass();
        assertThat(wert(p, "auxiliaryFields", "name")).isEqualTo("Anna");
        assertThat(feld(p, "backFields", "name-ganz")).isNull();
    }

    @Test
    void nameVomGutscheinVerkauf_vorneVorname_hintenGanz() throws Exception {
        cc = CustomerCard.create(Customer.createOhneMail("Kim Muster"), cc.getCard());
        konto(2500, false, null, null);
        JsonNode p = pass();
        assertThat(wert(p, "auxiliaryFields", "name")).isEqualTo("Kim");
        assertThat(wert(p, "backFields", "name-ganz")).isEqualTo("Kim Muster");
    }

    @Test
    void ohneAnmeldungUndOhneName_keinFeldKunde() throws Exception {
        konto(2500, false, null, null);
        JsonNode p = pass();
        assertThat(feld(p, "auxiliaryFields", "name")).isNull();
        assertThat(feld(p, "backFields", "name-ganz")).isNull();
    }

    // ── Nachricht zum Geschenk ──────────────────────────────────────────

    @Test
    void nachrichtMitName_nurAufDerRueckseite_ohneAutomatischeLinks() throws Exception {
        konto(2000, false, NACHRICHT, "Anna");
        JsonNode p = pass();
        JsonNode f = feld(p, "backFields", "balance-gift");
        assertThat(f.path("label").asText()).isEqualTo("PERSÖNLICHE NACHRICHT VON Anna");
        assertThat(f.path("value").asText()).isEqualTo(NACHRICHT);
        assertThat(f.has("attributedValue")).isFalse();
        // Leere Liste = keine Link-Erkennung. Fehlte das Feld, waeren alle an.
        assertThat(f.path("dataDetectorTypes").isArray()).isTrue();
        assertThat(f.path("dataDetectorTypes")).isEmpty();
        assertThat(p.toString().split("boese.test", -1)).as("steht genau einmal im Pass").hasSize(2);
    }

    @Test
    void nurName_nurNachricht_keins() throws Exception {
        konto(2000, false, " ", "Anna");
        JsonNode f = feld(pass(), "backFields", "balance-gift");
        assertThat(f.path("label").asText()).isEqualTo("GESCHENK VON");
        assertThat(f.path("value").asText()).isEqualTo("Anna");

        konto(2001, false, "Hallo", null);
        assertThat(feld(pass(), "backFields", "balance-gift").path("label").asText())
                .isEqualTo("PERSÖNLICHE NACHRICHT");

        konto(2002, false, null, null);
        assertThat(feld(pass(), "backFields", "balance-gift")).isNull();
    }

    @Test
    void nachrichtStehtNieImToString() {
        konto(2000, false, NACHRICHT, "Anna");
        assertThat(new GuthabenWallet(guthaben).stand(cc).toString())
                .doesNotContain("Alles Gute").doesNotContain("Anna");
    }

    // ── Frischer Stand ──────────────────────────────────────────────────

    /** Dieselbe Kundenkarte, derselbe updatedAt: der Zwischenspeicher darf trotzdem nicht antworten. */
    @Test
    void neuerStand_kommtAuchWennUpdatedAtStehenBleibt() throws Exception {
        konto(2000, false, null, null);
        assertThat(wert(pass(), "headerFields", "balance-header")).isEqualTo("20,00 €");
        konto(1500, false, null, null);
        assertThat(wert(pass(), "headerFields", "balance-header")).isEqualTo("15,00 €");
    }

    @Test
    void gleicherStand_kommtAusDemZwischenspeicher() throws Exception {
        konto(2000, false, null, null);
        assertThat(apple.generatePass(cc)).isSameAs(apple.generatePass(cc));
    }

    @Test
    void ohneKonto_lieberFehlerAlsNullEuro() {
        when(guthaben.ansicht(cc.getId(), 1)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> apple.generatePass(cc)).isInstanceOf(IllegalStateException.class);
    }

    // ── Ablauf und Entwertung ───────────────────────────────────────────

    @Test
    void abgelaufen_istSichtbar_undDasGeldBleibtStehen() throws Exception {
        konto(1350, true, null, null);
        JsonNode p = pass();
        assertThat(feld(p, "primaryFields", "balance-big").path("label").asText()).isEqualTo("ABGELAUFENES GUTHABEN");
        assertThat(wert(p, "primaryFields", "balance-big")).isEqualTo("13,50 €");
        // Gleicher Key und Wert im Kopf: der Ablauf selbst klingelt nicht.
        assertThat(wert(p, "headerFields", "balance-header")).isEqualTo("13,50 €");
        assertThat(feld(p, "secondaryFields", "balance-valid").path("label").asText()).isEqualTo("ABGELAUFEN AM");
        assertThat(wert(p, "backFields", "balance-validity")).contains("nicht mehr bezahlen");
        assertThat(p.has("expirationDate")).isFalse();
        assertThat(p.path("voided").asBoolean()).isFalse();
    }

    @Test
    void geaendertAm_zaehltBuchungUndAblauf() {
        GuthabenWallet w = new GuthabenWallet(guthaben);
        ReflectionTestUtils.setField(cc, "updatedAt", Instant.parse("2026-01-01T00:00:00Z"));
        konto(1350, false, null, null);
        assertThat(w.geaendertAm(cc)).isEqualTo(GEBUCHT);
        konto(1350, true, null, null);
        // 1.1.2030, 0 Uhr in Berlin
        assertThat(w.geaendertAm(cc)).isEqualTo(Instant.parse("2029-12-31T23:00:00Z"));
        when(guthaben.ansicht(cc.getId(), 1)).thenReturn(Optional.empty());
        assertThat(w.geaendertAm(cc)).isEqualTo(cc.getUpdatedAt());
    }

    @Test
    void deaktivierteKarte_ungueltigOhneGeldUndNachricht() throws Exception {
        konto(1350, false, NACHRICHT, "Anna");
        cc.getCard().setActive(false);
        JsonNode p = pass();
        assertThat(p.path("voided").asBoolean()).isTrue();
        assertThat(p.path("barcodes")).isEmpty();
        assertThat(p.toString()).doesNotContain("Anna").doesNotContain("Alles Gute").doesNotContain("€");
    }

    // ── Bild und Testkarte ──────────────────────────────────────────────

    @Test
    void rasterStil_zeichnetKeinenStempelstreifen() throws Exception {
        cc.getCard().updateDesign("grid", null, null, null, null);
        konto(1350, false, null, null);
        assertThat(WalletPruefstand.entpacke(apple.generatePass(cc)).keySet()).noneMatch(n -> n.startsWith("strip"));
    }

    @Test
    void testkarteDesLadens_beispielStand_ohneNachricht() throws Exception {
        Card karte = cc.getCard();
        CustomerCard test = WalletVorschau.testKarte(
                WalletVorschau.vorschauKarte(karte, karte.getShop(), null), "de", List.of());
        // Ohne Guthaben-Dienst: die Testkarte darf gar kein Konto lesen.
        apple.guthabenWallet(null);
        JsonNode p = WalletPruefstand.passJson(apple.generateVorschau(test));
        assertThat(wert(p, "primaryFields", "balance-big")).isEqualTo("25,00 €");
        assertThat(wert(p, "secondaryFields", "balance-valid")).startsWith("31.12.");
        assertThat(feld(p, "backFields", "balance-gift")).isNull();
        assertThat(p.has("webServiceURL")).isFalse();
    }

    // ── Fehler beim Bau ─────────────────────────────────────────────────

    private static String stacktrace(Throwable t) {
        java.io.StringWriter w = new java.io.StringWriter();
        t.printStackTrace(new java.io.PrintWriter(w));
        return w.toString();
    }

    /** Der Aufrufer loggt den Fehler mit Stacktrace: Art und Stelle ja, Inhalt nein. */
    @Test
    void fehlerBeimBau_verraetDieNachrichtNicht_nurBeiGuthaben() throws Exception {
        konto(1350, false, NACHRICHT, "Anna");
        PassTemplateGenerator kaputt = mock(PassTemplateGenerator.class, i -> {
            throw new IllegalArgumentException("Error when writing pass.json",
                    new java.io.IOException("Alles Gute von Anna"));
        });
        ApplePassService a = new ApplePassService(WalletPruefstand.PROPS, kaputt, mock(RewardService.class));
        a.signingInfo(WalletPruefstand.zertifikat());
        a.guthabenWallet(new GuthabenWallet(guthaben));

        assertThatThrownBy(() -> a.generatePass(cc)).satisfies(e -> assertThat(stacktrace(e))
                .contains("java.io.IOException").contains("GuthabenPassTest")
                .doesNotContain("Alles Gute").doesNotContain("Anna"));

        CustomerCard stempel = CustomerCard.create(Customer.createOhneMail(),
                Card.create(cc.getCard().getShop(), "Kaffee", "x", 10, "Kaffee"));
        assertThatThrownBy(() -> a.generatePass(stempel))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("pass.json");
    }
}
