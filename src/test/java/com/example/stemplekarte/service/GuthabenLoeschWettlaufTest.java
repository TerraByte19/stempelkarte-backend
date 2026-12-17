package com.example.stemplekarte.service;

import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Laden loeschen, waehrend an der Kasse gebucht oder ein Gutschein abgeholt
 * wird, mit echten Transaktionen. Haelt fest: es gibt nur zwei Ausgaenge -
 * der Laden ist mit allem weg und die Buchung gescheitert, oder er steht mit
 * allem Geld noch da. Nie ein geloeschter Laden, auf dessen Karte eben noch
 * Geld kam, und nie ein Konto ohne Laden.
 */
class GuthabenLoeschWettlaufTest extends GuthabenTestBasis {

    private static final int RUNDEN = 15;

    @Autowired private LadenLoeschung loeschung;
    @Autowired private TransactionTemplate tx;

    private long zeilen(String tabelle, Shop s) {
        return jdbc.queryForObject("select count(*) from " + tabelle + " where shop_id = ?", Long.class, s.getId());
    }

    private void allesWeg(Shop s, String customerId) {
        for (String t : new String[]{"guthaben_konten", "guthaben_buchungen", "gutscheine", "cards"}) {
            assertThat(zeilen(t, s)).as(t).isZero();
        }
        assertThat(jdbc.queryForObject("select count(*) from customer_cards cc left join cards c on c.id = cc.card_id "
                + "where c.id is null", Long.class)).as("Kundenkarten ohne Karte").isZero();
        if (customerId != null) assertThat(customers.existsById(customerId)).isFalse();
    }

    /** Wer verliert, bekommt eine erklaerte Antwort (404, 409), keinen 500. */
    private static void erklaert(Object ergebnis) {
        if (ergebnis instanceof Exception e) {
            assertThat(e).isInstanceOfAny(NoSuchElementException.class, GuthabenOffen.class);
        }
    }

    @Test
    void aufladen_gegenLoeschenMitLeeremStand() throws Exception {
        for (int i = 0; i < RUNDEN; i++) {
            Shop s = laden("Leer " + i);
            karte(s);
            CustomerCard cc = kunde(s, 500);
            abbuchen(s, cc, 500);
            List<Callable<?>> auf = List.of(() -> loeschung.loesche(s.getId()), () -> aufladen(s, cc, 700));
            List<Object> e = gleichzeitig(auf);
            e.forEach(GuthabenLoeschWettlaufTest::erklaert);
            assertThat(fehler(e)).isEqualTo(1);
            if (shops.existsById(s.getId())) {
                assertThat(e.get(0)).isInstanceOf(GuthabenOffen.class);
                stimmt(cc, 700);
            } else {
                allesWeg(s, cc.getCustomer().getId());
            }
        }
    }

    /** Auch mit bestaetigtem Betrag: kommt vorher Geld dazu, stimmt er nicht mehr. */
    @Test
    void aufladen_gegenLoeschenMitBestaetigtemBetrag() throws Exception {
        for (int i = 0; i < RUNDEN; i++) {
            Shop s = laden("Betrag " + i);
            karte(s);
            CustomerCard cc = kunde(s, 500);
            List<Callable<?>> auf = List.of(() -> loeschung.loesche(s.getId(), 500L), () -> aufladen(s, cc, 700));
            List<Object> e = gleichzeitig(auf);
            e.forEach(GuthabenLoeschWettlaufTest::erklaert);
            assertThat(fehler(e)).isEqualTo(1);
            if (shops.existsById(s.getId())) stimmt(cc, 1200);
            else allesWeg(s, cc.getCustomer().getId());
        }
    }

    /**
     * Einloesen aendert den offenen Betrag nicht, deshalb duerfen hier beide
     * durchkommen: dann ist auch die eben entstandene Karte mit weg.
     */
    @Test
    void einloesen_gegenLoeschen() throws Exception {
        int geloescht = 0, beide = 0;
        for (int i = 0; i < RUNDEN; i++) {
            // Immer spaeter, damit beide Seiten einmal zuerst an der Sperre sind.
            int warten = 2 * i;
            Shop s = laden("Einloesen " + i);
            karte(s);
            var g = gutscheine.ausstellen(500, "Kim Muster", key(), kasse(s));
            var v = gutscheine.verschenken(token(g.url()), null, null);
            List<Callable<?>> auf = List.of(() -> loeschung.loesche(s.getId(), 500L),
                    () -> {
                        Thread.sleep(warten);
                        return gutscheine.einloesen(token(v.geschenkUrl()), "de");
                    });
            List<Object> e = gleichzeitig(auf);
            e.forEach(GuthabenLoeschWettlaufTest::erklaert);
            assertThat(fehler(e)).isLessThanOrEqualTo(1);
            if (shops.existsById(s.getId())) {
                assertThat(e.get(1)).isInstanceOf(GutscheinService.Eingeloest.class);
                stimmt(karteVon(g.id()), 500);
            } else {
                geloescht++;
                if (fehler(e) == 0) beide++;
                allesWeg(s, null);
            }
        }
        System.out.println("[WETTLAUF] einloesen: geloescht " + geloescht + " von " + RUNDEN + ", beide " + beide);
    }

    /**
     * Das enge Fenster, das der Zufall oben kaum trifft: eingeloest, aber noch
     * nicht festgeschrieben, waehrend das Loeschen schon laeuft. Es muss auf
     * den Gutschein warten und danach auch das neue Konto mitnehmen.
     */
    @Test
    void einloesenNochOffen_loeschenWartet_keinKontoOhneLaden() throws Exception {
        Shop s = laden("Fenster");
        karte(s);
        var g = gutscheine.ausstellen(500, "Kim Muster", key(), kasse(s));
        CountDownLatch eingeloest = new CountDownLatch(1);
        List<Callable<?>> auf = List.of(
                () -> {
                    eingeloest.await();
                    return loeschung.loesche(s.getId(), 500L);
                },
                () -> tx.execute(st -> {
                    var e = gutscheine.fuerMich(token(g.url()), "de");
                    eingeloest.countDown();
                    // Laenger als das Loeschen bis zur Sperre braucht, kuerzer als H2 wartet.
                    try {
                        Thread.sleep(700);
                    } catch (InterruptedException x) {
                        throw new IllegalStateException(x);
                    }
                    return e;
                }));
        List<Object> e = gleichzeitig(auf);
        assertThat(e.get(1)).isInstanceOf(GutscheinService.Eingeloest.class);
        assertThat(e.get(0)).isInstanceOf(LadenLoeschung.Ergebnis.class);
        assertThat(shops.existsById(s.getId())).isFalse();
        allesWeg(s, null);
    }

    @Test
    void abbuchen_gegenLoeschen() throws Exception {
        for (int i = 0; i < RUNDEN; i++) {
            Shop s = laden("Abbuchen " + i);
            karte(s);
            CustomerCard cc = kunde(s, 500);
            List<Callable<?>> auf = List.of(() -> loeschung.loesche(s.getId(), 500L), () -> abbuchen(s, cc, 200));
            List<Object> e = gleichzeitig(auf);
            e.forEach(GuthabenLoeschWettlaufTest::erklaert);
            if (shops.existsById(s.getId())) stimmt(cc, 300);
            else allesWeg(s, cc.getCustomer().getId());
        }
    }
}
