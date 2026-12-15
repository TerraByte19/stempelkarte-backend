package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.PointsRounding;
import com.example.stemplekarte.model.Reward;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.service.RewardService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Stempel-, Punkte-, Mitglieds- und 10er-Karten in Apple und Google Wallet,
 * Feld fuer Feld. Die Vergleichsdatei wallet-bestand.json entstand mit dem
 * Stand f61403d, also BEVOR die Guthabenkarte ins Wallet kam: neue
 * Kartenarten duerfen an den Paessen, die schon auf Handys liegen, nichts
 * aendern. Ein umbenannter Kopf-Key zum Beispiel faellt sonst erst auf, wenn
 * Kunden keine Mitteilung mehr bekommen.
 *
 * Ist eine Aenderung gewollt: Test mit -Dwallet.bestand.schreiben=true laufen
 * lassen und den Unterschied in der Datei durchsehen.
 */
class WalletBestandTest {

    private static final String DATEI = "/wallet-bestand.json";
    private static final Instant SEIT = Instant.parse("2026-01-15T10:00:00Z");

    @TempDir Path ordner;

    private final RewardService rewards = mock(RewardService.class);
    private final CustomerCardRepository repo = mock(CustomerCardRepository.class);

    private static void setze(Object o, String feld, Object wert) { ReflectionTestUtils.setField(o, feld, wert); }

    private CustomerCard kundenkarte(String kennung, Card card, String lang) {
        setze(card, "id", "CARD-" + kennung);
        Customer kunde = Customer.create("Maxi Muster", "m@test.invalid");
        setze(kunde, "id", "CUST-" + kennung);
        kunde.setLanguage(lang);
        CustomerCard cc = CustomerCard.create(kunde, card);
        setze(cc, "id", "CC-" + kennung);
        setze(cc, "authToken", "0123456789abcdef0123456789abcdef");
        setze(cc, "createdAt", SEIT);
        setze(cc, "updatedAt", SEIT);
        return cc;
    }

    private Map<String, CustomerCard> karten(String lang) {
        Shop shop = Shop.create("bestand@test.invalid", "hash", "Laden Bestand", 3);
        setze(shop, "id", "SHOP-BESTAND");

        CustomerCard stempel = kundenkarte("STEMPEL", Card.create(shop, "Kaffeekarte", "x", 10, "1 Kaffee"), lang);
        setze(stempel, "stamps", 3);
        CustomerCard voll = kundenkarte("VOLL", Card.create(shop, "Kaffeekarte", "x", 10, "1 Kaffee"), lang);
        setze(voll, "stamps", 10);
        Card gridKarte = Card.create(shop, "Rasterkarte", "x", 8, "1 Kuchen");
        gridKarte.updateDesign("grid", null, null, null, null);
        CustomerCard grid = kundenkarte("GRID", gridKarte, lang);
        setze(grid, "stamps", 2);

        Card punkteKarte = Card.createPoints(shop, "Punktekarte", "x", 100, PointsRounding.values()[0]);
        CustomerCard punkte = kundenkarte("PUNKTE", punkteKarte, lang);
        setze(punkte, "pointsX100", 2550L);
        Reward praemie = Reward.create(punkteKarte, "Torte", 5000, 1);
        setze(praemie, "id", "RW-1");
        when(rewards.list(any())).thenReturn(List.of(praemie));

        CustomerCard mitglied = kundenkarte("MITGLIED", Card.createMember(shop, "Mitglied", "x"), lang);
        setze(mitglied, "stamps", 7);
        CustomerCard paket = kundenkarte("PAKET", Card.createPackage(shop, "Yogakarte", "x", 10, "Kurse"), lang);
        setze(paket, "paketRest", 4);
        CustomerCard leer = kundenkarte("PAKETLEER", Card.createPackage(shop, "Yogakarte", "x", 10, null), lang);
        setze(leer, "paketRest", 0);

        Map<String, CustomerCard> m = new LinkedHashMap<>();
        for (CustomerCard cc : List.of(stempel, voll, grid, punkte, mitglied, paket, leer)) m.put(cc.getId(), cc);
        return m;
    }

    private static GoogleWalletService.Meldung meldung(CustomerCard cc) {
        Card c = cc.getCard();
        return c.isPoints() ? GoogleWalletService.Meldung.PUNKTE : c.isMember() ? GoogleWalletService.Meldung.BESUCH
                : c.isPackage() ? GoogleWalletService.Meldung.PAKET
                : cc.getStamps() >= c.getRewardThreshold() ? GoogleWalletService.Meldung.VOLL
                : GoogleWalletService.Meldung.STEMPEL;
    }

    /** Alles, was Apple und Google ueber diese Karte bekommen. */
    private ObjectNode aufnahme(CustomerCard cc) throws Exception {
        ObjectNode out = WalletPruefstand.JSON.createObjectNode();

        Map<String, byte[]> dateien = WalletPruefstand.entpacke(
                WalletPruefstand.apple(ordner, rewards).generatePass(cc));
        ArrayNode namen = out.putArray("appleDateien");
        dateien.keySet().forEach(namen::add);
        out.set("applePass", WalletPruefstand.JSON.readTree(dateien.get("pass.json")));

        when(repo.findById(cc.getId())).thenReturn(Optional.of(cc));
        setze(cc, "googleGeholt", true);
        WalletPruefstand.Leitung leitung = new WalletPruefstand.Leitung();
        WalletPruefstand.google(leitung, repo, rewards).notifyUpdate(cc.getId(), meldung(cc));
        ArrayNode google = out.putArray("google");
        for (WalletPruefstand.Anfrage a : leitung.anfragen) {
            ObjectNode z = google.addObject().put("was", a.was()).put("url", a.url());
            if (a.inhalt() == null) continue;
            JsonNode inhalt = a.inhalt().deepCopy();
            // Kennung und Anzeigedauer der Mitteilung tragen die Uhrzeit.
            if (inhalt.path("message") instanceof ObjectNode m) m.remove(List.of("id", "displayInterval"));
            z.set("inhalt", inhalt);
        }
        return out;
    }

    @Test
    void vorhandeneKartenarten_sindUnveraendert() throws Exception {
        ObjectNode heute = WalletPruefstand.JSON.createObjectNode();
        for (String lang : List.of("de", "en", "ar", "tr")) {
            for (CustomerCard cc : karten(lang).values()) heute.set(lang + " " + cc.getId(), aufnahme(cc));
        }

        if (Boolean.getBoolean("wallet.bestand.schreiben")) {
            Files.writeString(Path.of("src/test/resources" + DATEI), WalletPruefstand.JSON.copy()
                    .enable(SerializationFeature.INDENT_OUTPUT).writeValueAsString(heute) + "\n");
            return;
        }
        JsonNode bestand;
        try (InputStream in = getClass().getResourceAsStream(DATEI)) {
            bestand = WalletPruefstand.JSON.readTree(in);
        }
        assertThat(heute.size()).isEqualTo(28).isEqualTo(bestand.size());
        // Ueber den Text zurueck: sonst waere 3 (int) ungleich 3 (long).
        JsonNode vergleich = WalletPruefstand.JSON.readTree(heute.toString());
        bestand.fieldNames().forEachRemaining(k ->
                assertThat(vergleich.get(k)).as(k).isEqualTo(bestand.get(k)));
    }
}
