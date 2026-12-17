package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.GuthabenArt;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.service.GuthabenMeldung.Aenderung;
import com.example.stemplekarte.service.GuthabenService;
import com.example.stemplekarte.service.GuthabenService.KartenAnsicht;
import com.example.stemplekarte.service.RewardService;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static com.example.stemplekarte.wallet.WalletPruefstand.baustein;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Die Guthabenkarte in Google Wallet: was wirklich ueber die Leitung ginge.
 *
 * Wichtig: eigene Klasse (die Laden-Klasse teilen sich alle Karten, eine
 * Abbuchung benannte sonst die Stempelkarten aller Kunden um), die private
 * Nachricht nur am Objekt und nie im Log, und nach zwei schnellen Buchungen
 * bleibt der neue Stand stehen.
 */
@ExtendWith(OutputCaptureExtension.class)
class GuthabenGoogleTest {

    private static final String ZAHL = "Z".repeat(43), SEITE = "S".repeat(43);

    private final GuthabenService guthaben = mock(GuthabenService.class);
    private final CustomerCardRepository repo = mock(CustomerCardRepository.class);
    private final WalletPruefstand.Leitung leitung = new WalletPruefstand.Leitung();
    private final AtomicLong stand = new AtomicLong(1350);
    private final AtomicBoolean abgelaufen = new AtomicBoolean();
    private GoogleWalletService google;
    private Shop shop;
    private CustomerCard cc;

    @BeforeEach
    void aufbau() {
        google = WalletPruefstand.google(leitung, repo, mock(RewardService.class));
        google.guthabenWallet(new GuthabenWallet(guthaben));
        shop = Shop.create("g@test.invalid", "hash", "Café Mokka", 3);
        cc = CustomerCard.create(Customer.createOhneMail(), Card.createBalance(shop, "Guthaben", "x"));
        ReflectionTestUtils.setField(cc, "googleGeholt", true);
        when(repo.findById(cc.getId())).thenReturn(Optional.of(cc));
        when(guthaben.ansicht(eq(cc.getId()), anyInt())).thenAnswer(i -> Optional.of(new KartenAnsicht(cc.getId(),
                stand.get(), LocalDate.of(2029, 12, 31), abgelaufen.get(), "Geheime Glückwünsche", "Anna", List.of(),
                new com.example.stemplekarte.service.GuthabenService.Codes(ZAHL, SEITE))));
    }

    private Aenderung aenderung(GuthabenArt art, long delta, long danach) {
        return new Aenderung(cc.getId(), art, delta, danach);
    }

    @Test
    void abbuchung_standGueltigkeitBausteineUndEineMitteilung() {
        google.notifyGuthaben(aenderung(GuthabenArt.ABBUCHUNG, -650, 1350));

        assertThat(leitung.was()).containsExactly(
                "objekt:get", "klasse:get", "klasse:patch", "objekt:patch", "objekt:addMessage");
        JsonNode o = leitung.letzte("objekt:patch");
        assertThat(o.at("/loyaltyPoints/label").asText()).isEqualTo("Guthaben");
        assertThat(o.at("/loyaltyPoints/balance/string").asText()).isEqualTo("13,50 €");
        assertThat(o.at("/secondaryLoyaltyPoints/label").asText()).isEqualTo("Gültig bis");
        assertThat(o.at("/secondaryLoyaltyPoints/balance/string").asText()).isEqualTo("31.12.2029");
        assertThat(o.path("state").asText()).isEqualTo("ACTIVE");
        assertThat(baustein(o, "geschenk").path("header").asText()).isEqualTo("PERSÖNLICHE NACHRICHT VON Anna");
        assertThat(baustein(o, "geschenk").path("body").asText()).isEqualTo("Geheime Glückwünsche");
        assertThat(baustein(o, "anbieter").path("body").asText()).isEqualTo("Anbieter des Guthabens ist Café Mokka.");
        assertThat(baustein(o, "gueltigkeit").path("body").asText()).contains("31.12.2029");
        JsonNode m = leitung.letzte("objekt:addMessage").path("message");
        assertThat(m.path("messageType").asText()).isEqualTo("TEXT_AND_NOTIFY");
        assertThat(m.path("body").asText()).isEqualTo("6,50 € abgebucht. Neuer Stand: 13,50 €.");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "de | AUFLADUNG |  2000 | Aufgeladen bei Café Mokka     | 20,00 € aufgeladen. Neuer Stand: 33,50 €.",
            "de | ABBUCHUNG | -2000 | Bezahlt bei Café Mokka        | 20,00 € abgebucht. Neuer Stand: 33,50 €.",
            "de | STORNO    |  2000 | Zurückgenommen bei Café Mokka | 20,00 € sind wieder auf deiner Karte. Neuer Stand: 33,50 €.",
            "de | STORNO    | -2000 | Zurückgenommen bei Café Mokka | Die Aufladung über 20,00 € wurde zurückgenommen. Neuer Stand: 33,50 €.",
            "en | AUFLADUNG |  2000 | Topped up at Café Mokka       | €20.00 added. New balance: €33.50.",
            "ar | ABBUCHUNG | -2000 | تم الدفع لدى Café Mokka       | تم خصم 20,00 €. رصيدك الجديد: 33,50 €.",
            "tr | STORNO    |  2000 | Café Mokka: Geri alındı       | 20,00 € kartına geri yüklendi. Yeni bakiye: 33,50 €."})
    void texte(String lang, GuthabenArt art, long delta, String kopf, String text) {
        cc.getCustomer().setLanguage(lang);
        assertThat(GoogleWalletService.guthabenText(cc, aenderung(art, delta, 3350))).containsExactly(kopf, text);
    }

    @Test
    void ohneBuchung_nurStillesUpdate() {
        google.notifyUpdate(cc.getId());
        assertThat(leitung.was()).contains("objekt:patch").doesNotContain("objekt:addMessage");
    }

    @Test
    void abgelaufen_sichtbar_aberNichtWeggeraeumt() {
        abgelaufen.set(true);
        google.notifyUpdate(cc.getId());
        JsonNode o = leitung.letzte("objekt:patch");
        assertThat(o.at("/secondaryLoyaltyPoints/label").asText()).isEqualTo("Abgelaufen am");
        assertThat(o.at("/loyaltyPoints/balance/string").asText()).isEqualTo("13,50 €");
        assertThat(baustein(o, "gueltigkeit").path("body").asText()).contains("nicht mehr bezahlen");
        assertThat(o.path("state").asText()).isEqualTo("ACTIVE");
    }

    @Test
    void nieInGoogleWallet_googleErfaehrtNichts() {
        ReflectionTestUtils.setField(cc, "googleGeholt", false);
        google.notifyGuthaben(aenderung(GuthabenArt.ABBUCHUNG, -650, 1350));
        assertThat(leitung.was()).isEmpty();
    }

    // ── Klasse ──────────────────────────────────────────────────────────

    @Test
    void eigeneKlasse_dieStempelkartenDesLadensBleibenWieSieSind() {
        String eigene = "338.guthaben_" + cc.getCard().getId().replace("-", "_");
        google.notifyGuthaben(aenderung(GuthabenArt.ABBUCHUNG, -650, 1350));
        google.generateSaveUrl(cc);
        google.refreshClassForCard(cc.getCard());

        assertThat(leitung.anfragen).filteredOn(a -> a.was().startsWith("klasse:")).isNotEmpty()
                .allMatch(a -> a.url().contains(eigene));
        assertThat(leitung.letzte("objekt:patch").path("classId").asText()).isEqualTo(eigene);

        leitung.anfragen.clear();
        google.refreshClassForCard(Card.create(shop, "Kaffeekarte", "x", 10, "Kaffee"));
        assertThat(leitung.anfragen).isNotEmpty()
                .allMatch(a -> a.url().contains(".shop_" + shop.getId().replace("-", "_")));
    }

    @Test
    void nameVomGutscheinVerkauf_stehtAmObjekt() {
        cc = CustomerCard.create(Customer.createOhneMail("Kim Muster"), cc.getCard());
        ReflectionTestUtils.setField(cc, "googleGeholt", true);
        when(repo.findById(cc.getId())).thenReturn(Optional.of(cc));
        when(guthaben.ansicht(eq(cc.getId()), anyInt())).thenReturn(Optional.of(new KartenAnsicht(cc.getId(),
                2500, LocalDate.of(2029, 12, 31), false, null, null, List.of(),
                new com.example.stemplekarte.service.GuthabenService.Codes(ZAHL, SEITE))));
        google.notifyGuthaben(aenderung(GuthabenArt.AUFLADUNG, 2500, 2500));
        assertThat(leitung.letzte("objekt:patch").path("accountName").asText()).isEqualTo("Kim Muster");
    }

    // ── Nachricht bleibt privat ─────────────────────────────────────────

    @Test
    void nachricht_nurAmObjekt_nieInKlasseOderMitteilung() {
        google.notifyGuthaben(aenderung(GuthabenArt.AUFLADUNG, 500, 1350));
        google.generateSaveUrl(cc);
        assertThat(leitung.anfragen).filteredOn(a -> a.inhalt() != null
                        && (a.inhalt().toString().contains("Geheime") || a.inhalt().toString().contains("Anna")))
                .isNotEmpty().allMatch(a -> a.was().equals("objekt:patch"));
    }

    @Test
    void nachricht_nieImLog_auchWennGoogleSieImFehlerZitiert(CapturedOutput log) {
        leitung.objektPatch = 400;
        leitung.fehlerText = "{\"error\":{\"code\":400,\"message\":\"Invalid value: Geheime Glückwünsche von Anna\"}}";
        google.notifyGuthaben(aenderung(GuthabenArt.AUFLADUNG, 500, 1350));
        google.generateSaveUrl(cc);
        assertThat(log.getAll()).contains("HTTP 400").doesNotContain("Geheime").doesNotContain("Anna");
        // Kam der Stand nicht an, waere eine Mitteilung darueber irrefuehrend.
        assertThat(leitung.was()).doesNotContain("objekt:addMessage");
    }

    @Test
    void testkarteDesLadens_beispielStand_ohneNachricht() {
        google.guthabenWallet(null);
        CustomerCard test = WalletVorschau.testKarte(
                WalletVorschau.vorschauKarte(cc.getCard(), shop, null), "en", List.of());
        google.vorschauSaveUrl(test);
        JsonNode o = leitung.letzte("objekt:patch");
        assertThat(o.at("/loyaltyPoints/balance/string").asText()).isEqualTo("€25.00");
        assertThat(baustein(o, "geschenk")).isNull();
        assertThat(o.path("classId").asText()).contains(".vorschau_");
    }

    // ── Reihenfolge ─────────────────────────────────────────────────────

    /**
     * Aufladen, gleich danach bezahlen: der erste Auftrag haengt gerade in der
     * Leitung (alter Stand schon gelesen), der zweite kommt hinterher. Ohne
     * Sperre waere der zweite zuerst bei Google und der erste ueberschriebe
     * ihn mit dem alten Stand.
     */
    @Test
    void zweiSchnelleBuchungen_derNeueStandGewinnt() throws Exception {
        CountDownLatch ersterHaengt = new CountDownLatch(1);
        CountDownLatch weiter = new CountDownLatch(1);
        List<String> angekommen = new CopyOnWriteArrayList<>();
        AtomicBoolean erster = new AtomicBoolean(true);
        leitung.vorher = a -> {
            if (!a.was().equals("objekt:patch")) return;
            if (erster.compareAndSet(true, false)) {
                ersterHaengt.countDown();
                try {
                    weiter.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
            angekommen.add(a.inhalt().at("/loyaltyPoints/balance/string").asText());
        };

        stand.set(3000);
        Thread eins = new Thread(() -> google.notifyGuthaben(aenderung(GuthabenArt.AUFLADUNG, 1000, 3000)));
        eins.start();
        assertThat(ersterHaengt.await(10, TimeUnit.SECONDS)).isTrue();
        stand.set(500);
        Thread zwei = new Thread(() -> google.notifyGuthaben(aenderung(GuthabenArt.ABBUCHUNG, -2500, 500)));
        zwei.start();
        zwei.join(700); // wartet an der Sperre; ohne sie waere er jetzt durch
        weiter.countDown();
        eins.join(10_000);
        zwei.join(10_000);

        assertThat(angekommen).containsExactly("30,00 €", "5,00 €");
    }

    // ── Fehlertexte im Log ──────────────────────────────────────────────

    private static final String ZITAT = "Invalid value: Geheime Glückwünsche von Anna";

    /** Jeder Weg zu Google, einmal durch. */
    private void alleWege() {
        String id = cc.getId();
        google.notifyUpdate(id);
        google.notifyGuthaben(aenderung(GuthabenArt.AUFLADUNG, 500, 1350));
        google.notifyCardFull(id, "x");
        google.notifyFreigeschaltet(id);
        google.sendeNachricht(id, "Titel", "Text");
        google.entwerteObjekt(id);
        google.refreshClassForCard(cc.getCard());
        try {
            google.generateSaveUrl(cc);
        } catch (RuntimeException erwartet) {
            // Ohne Datenbank gibt es keinen Link; hier zaehlt nur das Log.
        }
    }

    /** Die Karte liess sich nicht laden: Kartenart unbekannt, also kein voller Text. */
    @Test
    void karteUnbekannt_nurDieFehlerartImLog(CapturedOutput log) {
        when(repo.findById(cc.getId())).thenThrow(new IllegalArgumentException(ZITAT));
        alleWege();
        assertThat(log.getAll()).contains("Update Fehler: IllegalArgumentException karte=" + cc.getId())
                .doesNotContain("Geheime").doesNotContain("Anna");
    }

    /** Fehler ohne sauberes Google-JSON landen in anderen catch-Zweigen als ein 400. */
    @Test
    void guthabenkarte_keinWegSchreibtDenFehlertextInsLog(CapturedOutput log) {
        leitung.vorher = a -> { throw new IllegalArgumentException(ZITAT); };
        alleWege();
        leitung.vorher = a -> { if (!a.was().equals("objekt:get")) throw new IllegalArgumentException(ZITAT); };
        alleWege();
        leitung.vorher = a -> { if (a.was().equals("objekt:addMessage")) throw new IllegalArgumentException(ZITAT); };
        alleWege();
        assertThat(log.getAll()).contains("IllegalArgumentException")
                .doesNotContain("Geheime").doesNotContain("Anna");
    }

    /** Bei allen anderen Karten bleibt der volle Grund stehen, sonst sucht man Fehler blind. */
    @Test
    void stempelkarte_vollerFehlertextBleibt(CapturedOutput log) {
        CustomerCard stempel = CustomerCard.create(Customer.createOhneMail(), Card.create(shop, "Kaffee", "x", 10, "Kaffee"));
        ReflectionTestUtils.setField(stempel, "googleGeholt", true);
        when(repo.findById(stempel.getId())).thenReturn(Optional.of(stempel));
        leitung.vorher = a -> { if (a.was().equals("objekt:patch")) throw new IllegalArgumentException("Feld xy fehlt"); };
        google.notifyUpdate(stempel.getId());
        assertThat(log.getAll()).contains("Feld xy fehlt");
    }
}
