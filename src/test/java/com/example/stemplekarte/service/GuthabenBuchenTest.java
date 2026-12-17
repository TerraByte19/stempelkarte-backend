package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.GuthabenArt;
import com.example.stemplekarte.model.GuthabenBuchung;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ScanLogRepository;
import com.example.stemplekarte.service.GuthabenService.Kasse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Aufladen, abbuchen, zuruecknehmen. Haelt fest: der Stand ist immer die
 * Summe der Buchungen und nie negativ; ein wiederholter Vorgang bucht nie
 * zweimal, auch nicht bei echt gleichzeitigen Anfragen; die Grenzen (250 Euro
 * Stand, 250 Euro im Berliner Kalendermonat); an sein Geld kommt der Kunde
 * auch bei ausgeschaltetem Guthaben und gesperrtem Laden; kein Laden kommt an
 * Karten eines anderen.
 */
class GuthabenBuchenTest extends GuthabenTestBasis {

    @Autowired private ScanLogRepository scanLogs;

    @Test
    void standIstImmerDieSummeDerBuchungen() {
        Shop s = laden("Summe");
        karte(s);
        CustomerCard cc = kunde(s, 5000);
        stimmt(cc, 5000);
        aufladen(s, cc, 1234);
        var ab = abbuchen(s, cc, 999);
        stimmt(cc, 5235);
        assertThat(ab.standCents()).isEqualTo(5235);
        assertThat(ab.hinweis()).isEqualTo(GuthabenRegeln.KASSEN_HINWEIS);
        guthaben.storno(qr(cc), ab.letzteBuchung().id(), key(), kasse(s));
        stimmt(cc, 6234);
        abbuchen(s, cc, 6234);
        stimmt(cc, 0);
    }

    @Test
    void zuWenigGuthaben_klarerText_nichtsGebucht() {
        Shop s = laden("Wenig");
        karte(s);
        CustomerCard cc = kunde(s, 1350);
        assertThatThrownBy(() -> abbuchen(s, cc, 1351))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Nur noch 13,50 € Guthaben");
        for (long falsch : new long[]{0, -1, Long.MIN_VALUE}) {
            assertThatThrownBy(() -> abbuchen(s, cc, falsch)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> aufladen(s, cc, falsch)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> aufladen(s, cc, Long.MAX_VALUE)).isInstanceOf(IllegalArgumentException.class);
        stimmt(cc, 1350);
        assertThat(buchungenVon(cc)).hasSize(1);
    }

    // ── Wiederholte Vorgaenge ───────────────────────────────────────────

    /**
     * Erstes Geraet bucht, die Antwort geht verloren, ein Kollege nimmt die
     * Buchung zurueck, das erste Geraet wiederholt: "gebucht" waere gelogen.
     */
    @Test
    void wiederholungNachRuecknahme_409_nichtsGebucht() {
        Shop s = laden("Zurueckgenommen");
        karte(s);
        CustomerCard cc = kunde(s, 1000);
        String auf = key(), ab = key(), zurueck = key(), verkauf = key();
        String a = guthaben.aufladen(qr(cc), 500, auf, kasse(s)).letzteBuchung().id();
        guthaben.storno(qr(cc), a, zurueck, kasse(s));
        String b = guthaben.abbuchen(qr(cc), 300, ab, kasse(s)).letzteBuchung().id();
        guthaben.storno(qr(cc), b, key(), kasse(s));
        var g = gutscheine.ausstellen(700, "Kim Muster", verkauf, kasse(s));
        gutscheine.stornieren(g.id(), kasse(s));

        for (Runnable r : List.<Runnable>of(() -> guthaben.aufladen(qr(cc), 500, auf, kasse(s)),
                () -> guthaben.abbuchen(qr(cc), 300, ab, kasse(s)))) {
            assertThatThrownBy(r::run).isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                assertThat(e.getStatusCode().value()).isEqualTo(409);
                assertThat(e.getReason()).isEqualTo("Diese Buchung wurde inzwischen zurückgenommen. Bitte neu scannen.");
            });
        }
        assertThatThrownBy(() -> gutscheine.ausstellen(700, "Kim Muster", verkauf, kasse(s))).isInstanceOfSatisfying(
                ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode().value()).isEqualTo(409);
                    assertThat(e.getReason()).contains("inzwischen storniert");
                });
        // Die Ruecknahme selbst bleibt wiederholbar.
        assertThat(guthaben.storno(qr(cc), a, zurueck, kasse(s)).standCents()).isEqualTo(1000);
        stimmt(cc, 1000);
    }

    @Test
    void derselbeVorgangNocheinmal_buchtNichtZweimal() {
        Shop s = laden("Nochmal");
        karte(s);
        CustomerCard cc = kunde(s, 2000);
        String auf = key(), ab = key(), zurueck = key();
        guthaben.aufladen(qr(cc), 500, auf, kasse(s));
        assertThat(guthaben.aufladen(qr(cc), 500, auf, kasse(s)).standCents()).isEqualTo(2500);
        var erste = guthaben.abbuchen(qr(cc), 700, ab, kasse(s));
        var zweite = guthaben.abbuchen(qr(cc), 700, ab, kasse(s));
        assertThat(zweite.standCents()).isEqualTo(1800);
        assertThat(zweite.letzteBuchung().id()).isEqualTo(erste.letzteBuchung().id());
        String id = erste.letzteBuchung().id();
        guthaben.storno(qr(cc), id, zurueck, kasse(s));
        assertThat(guthaben.storno(qr(cc), id, zurueck, kasse(s)).standCents()).isEqualTo(2500);
        stimmt(cc, 2500);
        // Auch gemeldet wird nur einmal: Gutschein, Aufladung, Abbuchung, Storno.
        assertThat(mitschrift.fuer(cc.getId())).extracting(GuthabenMeldung.Aenderung::art).containsExactly(
                GuthabenArt.GUTSCHEIN, GuthabenArt.AUFLADUNG, GuthabenArt.ABBUCHUNG, GuthabenArt.STORNO);
    }

    @Test
    void derselbeSchluesselMitAnderenWerten_409() {
        Shop s = laden("Konflikt");
        karte(s);
        CustomerCard a = kunde(s, 2000), b = kunde(s, 2000);
        String k = key();
        guthaben.abbuchen(qr(a), 500, k, kasse(s));
        List<Runnable> falsch = List.of(
                () -> guthaben.abbuchen(qr(a), 501, k, kasse(s)),
                () -> guthaben.abbuchen(qr(b), 500, k, kasse(s)),
                () -> guthaben.aufladen(qr(a), 500, k, kasse(s)),
                () -> guthaben.storno(qr(a), "egal", k, kasse(s)),
                () -> gutscheine.ausstellen(500, "Kim Muster", k, kasse(s)));
        for (Runnable r : falsch) {
            assertThatThrownBy(r::run).isInstanceOfSatisfying(ResponseStatusException.class,
                    e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        }
        String vomGutschein = key();
        gutscheine.ausstellen(500, "Kim Muster", vomGutschein, kasse(s));
        assertThatThrownBy(() -> guthaben.aufladen(qr(a), 500, vomGutschein, kasse(s)))
                .isInstanceOf(ResponseStatusException.class);
        stimmt(a, 1500);
        stimmt(b, 2000);
    }

    @Test
    void ohneVorgangsschluessel_keineBuchung() {
        Shop s = laden("Ohne");
        karte(s);
        CustomerCard cc = kunde(s, 2000);
        for (String k : new String[]{null, "", "kurz", "gutschein:GS-1234567890"}) {
            assertThatThrownBy(() -> guthaben.abbuchen(qr(cc), 1, k, kasse(s))).isInstanceOf(IllegalArgumentException.class);
        }
        stimmt(cc, 2000);
    }

    @Test
    void wiederholungZeigtDasErgebnis_auchWennInzwischenGesperrt() {
        Shop s = laden("Netzfehler");
        karte(s);
        CustomerCard cc = kunde(s, 1000);
        String k = key();
        guthaben.aufladen(qr(cc), 24000, k, kasse(s));
        s.setGuthabenAktiv(false);
        shops.save(s);
        // Schalter aus und Karte voll - aber gebucht ist es schon.
        assertThat(guthaben.aufladen(qr(cc), 24000, k, kasse(s)).standCents()).isEqualTo(25000);
        stimmt(cc, 25000);
    }

    @Test
    void derselbeVorgangEchtGleichzeitig_eineBuchung_keinFehler() throws Exception {
        Shop s = laden("Wettlauf");
        karte(s);
        CustomerCard cc = kunde(s, 10000);
        for (int runde = 0; runde < 5; runde++) {
            String k = key(), k2 = key();
            assertThat(gleichzeitig(Collections.nCopies(6,
                    () -> guthaben.abbuchen(qr(cc), 100, k, kasse(s)).standCents()))).containsOnly(9900L);
            assertThat(gleichzeitig(Collections.nCopies(6,
                    () -> guthaben.aufladen(qr(cc), 100, k2, kasse(s)).standCents()))).containsOnly(10000L);
        }
        stimmt(cc, 10000);
        assertThat(buchungenVon(cc)).hasSize(11);
    }

    /**
     * Zwei Karten, derselbe Schluessel: die Kontosperre hilft hier nicht, erst
     * die Unique-Regel trifft. In Postgres ist die Transaktion danach
     * unbrauchbar - es muss trotzdem ein 409 herauskommen und kein 500.
     */
    @Test
    void derselbeSchluesselFuerZweiKartenGleichzeitig_eineGewinnt_dieAndere409() throws Exception {
        Shop s = laden("Unique");
        karte(s);
        CustomerCard a = kunde(s, 10000), b = kunde(s, 10000);
        for (int runde = 0; runde < 10; runde++) {
            String k = key();
            List<Callable<?>> auf = List.of(() -> guthaben.abbuchen(qr(a), 100, k, kasse(s)),
                    () -> guthaben.abbuchen(qr(b), 100, k, kasse(s)));
            List<Object> e = gleichzeitig(auf);
            assertThat(fehler(e)).isEqualTo(1);
            assertThat(e).filteredOn(Exception.class::isInstance).allSatisfy(x ->
                    assertThat(((ResponseStatusException) x).getStatusCode().value()).isEqualTo(409));
        }
        assertThat(stand(a) + stand(b)).isEqualTo(20000 - 1000);
        stimmt(a, stand(a));
        stimmt(b, stand(b));
    }

    @Test
    void zweiKassenGleichzeitig_zusammenZuViel_eineBekommtNichts() throws Exception {
        Shop s = laden("Zwei Kassen");
        karte(s);
        for (int runde = 0; runde < 5; runde++) {
            CustomerCard cc = kunde(s, 1000);
            List<Object> e = gleichzeitig(Collections.nCopies(2, () -> abbuchen(s, cc, 600)));
            assertThat(fehler(e)).isEqualTo(1);
            assertThat(e).filteredOn(Exception.class::isInstance).allSatisfy(x ->
                    assertThat((Exception) x).hasMessageContaining("Nur noch 4,00 € Guthaben"));
            stimmt(cc, 400);
        }
    }

    @Test
    void vieleVerschiedeneBuchungenGleichzeitig_summeStimmt() throws Exception {
        Shop s = laden("Viele");
        karte(s);
        CustomerCard cc = kunde(s, 10000);
        List<Callable<?>> auf = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            auf.add(() -> aufladen(s, cc, 300));
            auf.add(() -> abbuchen(s, cc, 100));
        }
        assertThat(fehler(gleichzeitig(auf))).isZero();
        stimmt(cc, 10800);
        // Eindeutige Reihenfolge, sonst waere "die letzte Buchung" ein Zufall.
        assertThat(buchungenVon(cc).stream().map(GuthabenBuchung::getCreatedAt).distinct()).hasSize(9);
    }

    // ── Grenzen ─────────────────────────────────────────────────────────

    @Test
    void hoechstens250Euro_aufDerKarte() {
        Shop s = laden("Voll");
        karte(s);
        CustomerCard cc = kunde(s, 24000);
        assertThat(guthaben.stand(qr(cc), kasse(s)).aufladbarCents()).isEqualTo(1000);
        assertThatThrownBy(() -> aufladen(s, cc, 1001)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("10,00 €");
        assertThat(aufladen(s, cc, 1000).aufladbarCents()).isZero();
        stimmt(cc, 25000);
    }

    /** 31.12. 22:59:59 UTC ist in Berlin noch Dezember, eine Sekunde spaeter Januar. */
    @Test
    void monatsgrenze_giltBisMitternachtInBerlin() {
        Shop s = laden("Monat");
        karte(s);
        zeit("2026-12-01T10:00:00Z");
        CustomerCard cc = kunde(s, 100);
        aufladen(s, cc, 20000);
        abbuchen(s, cc, 20000);
        zeit("2026-12-31T22:59:59Z");
        assertThat(guthaben.stand(qr(cc), kasse(s)).aufladbarCents()).isEqualTo(5000);
        assertThatThrownBy(() -> aufladen(s, cc, 5001)).isInstanceOf(IllegalArgumentException.class);
        aufladen(s, cc, 5000);
        abbuchen(s, cc, 5000);
        zeit("2026-12-31T23:00:00Z");
        assertThat(guthaben.stand(qr(cc), kasse(s)).aufladbarCents()).isEqualTo(24900);
        aufladen(s, cc, 24900);
        stimmt(cc, 25000);
    }

    /** Im Sommer liegt die Grenze eine Stunde frueher (UTC+2). */
    @Test
    void monatsgrenze_sommerzeit() {
        assertThat(GuthabenRegeln.monatsanfang(Instant.parse("2026-06-30T21:59:59Z")))
                .isEqualTo(Instant.parse("2026-05-31T22:00:00Z"));
        assertThat(GuthabenRegeln.monatsanfang(Instant.parse("2026-06-30T22:00:00Z")))
                .isEqualTo(Instant.parse("2026-06-30T22:00:00Z"));
    }

    @Test
    void gutscheinUndZurueckgenommeneAufladung_zaehlenNichtInDenMonat() {
        Shop s = laden("Monat frei");
        karte(s);
        CustomerCard cc = kunde(s, 5000);
        abbuchen(s, cc, 5000);
        var auf = aufladen(s, cc, 25000);
        assertThat(auf.aufladbarCents()).isZero();
        assertThat(guthaben.storno(qr(cc), auf.letzteBuchung().id(), key(), kasse(s)).aufladbarCents()).isEqualTo(25000);
        aufladen(s, cc, 25000);
        stimmt(cc, 25000);
    }

    // ── Gueltigkeit ─────────────────────────────────────────────────────

    @Test
    void abgelaufen_keinAbbuchen_aberNichtsIstWeg() {
        Shop s = laden("Alt");
        karte(s);
        zeit("2026-12-15T10:00:00Z");
        CustomerCard cc = kunde(s, 3000);
        assertThat(guthaben.stand(qr(cc), kasse(s)).gueltigBis()).isEqualTo(LocalDate.of(2029, 12, 31));
        zeit("2029-12-31T22:59:59Z");
        abbuchen(s, cc, 1000);
        zeit("2029-12-31T23:00:00Z");
        assertThatThrownBy(() -> abbuchen(s, cc, 100)).hasMessageContaining("31.12.2029");
        assertThat(guthaben.stand(qr(cc), kasse(s)).abgelaufen()).isTrue();
        stimmt(cc, 2000);
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(2000);
        // Aufladen verlaengert, das alte Geld gilt wieder.
        var auf = aufladen(s, cc, 100);
        assertThat(auf.gueltigBis()).isEqualTo(LocalDate.of(2033, 12, 31));
        // Absicht, zugunsten des Kunden: auch zurueckgenommen bleibt das alte Guthaben wieder gueltig.
        var danach = guthaben.storno(qr(cc), auf.letzteBuchung().id(), key(), kasse(s));
        assertThat(danach.abgelaufen()).isFalse();
        assertThat(danach.gueltigBis()).isEqualTo(LocalDate.of(2033, 12, 31));
        aufladen(s, cc, 100);
        abbuchen(s, cc, 2100);
        stimmt(cc, 0);
    }

    // ── Zuruecknehmen ───────────────────────────────────────────────────

    @Test
    void storno_nurDieLetzte_nurEinmal_hoechstens24Stunden() {
        Shop s = laden("Storno");
        karte(s);
        zeit("2026-12-15T10:00:00Z");
        CustomerCard cc = kunde(s, 5000);
        String gutschein = guthaben.stand(qr(cc), kasse(s)).letzteBuchung().id();
        assertThat(guthaben.stand(qr(cc), kasse(s)).letzteBuchung().stornierbar()).isFalse();
        assertThatThrownBy(() -> guthaben.storno(qr(cc), gutschein, key(), kasse(s)))
                .isInstanceOf(IllegalArgumentException.class);

        String eins = abbuchen(s, cc, 100).letzteBuchung().id();
        String zwei = abbuchen(s, cc, 200).letzteBuchung().id();
        assertThatThrownBy(() -> guthaben.storno(qr(cc), eins, key(), kasse(s)))
                .isInstanceOf(IllegalArgumentException.class);
        guthaben.storno(qr(cc), zwei, key(), kasse(s));
        assertThatThrownBy(() -> guthaben.storno(qr(cc), zwei, key(), kasse(s)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> guthaben.storno(qr(cc), "GB-GIBTSNICHT", key(), kasse(s)))
                .isInstanceOf(NoSuchElementException.class);
        zeit("2026-12-16T10:00:01Z");
        assertThatThrownBy(() -> guthaben.storno(qr(cc), eins, key(), kasse(s))).hasMessageContaining("24 Stunden");
        stimmt(cc, 4900);
    }

    @Test
    void storno_aufladungNurWennDerStandReicht_abbuchungAuchBeiSchalterAus() {
        Shop s = laden("Storno 2");
        karte(s);
        CustomerCard cc = kunde(s, 100);
        String auf = aufladen(s, cc, 24900).letzteBuchung().id();
        String ab = abbuchen(s, cc, 200).letzteBuchung().id();
        s.setGuthabenAktiv(false);
        shops.save(s);
        assertThat(guthaben.storno(qr(cc), ab, key(), kasse(s)).standCents()).isEqualTo(25000);
        abbuchen(s, cc, 25000);
        assertThatThrownBy(() -> guthaben.storno(qr(cc), auf, key(), kasse(s))).isInstanceOf(IllegalArgumentException.class);
        stimmt(cc, 0);
    }

    @Test
    void storno_gleichzeitigMitVerschiedenenSchluesseln_nurEinmal() throws Exception {
        Shop s = laden("Storno Wettlauf");
        karte(s);
        CustomerCard cc = kunde(s, 1000);
        String ab = abbuchen(s, cc, 400).letzteBuchung().id();
        List<Object> e = gleichzeitig(Collections.nCopies(4, () -> guthaben.storno(qr(cc), ab, key(), kasse(s))));
        assertThat(fehler(e)).isEqualTo(3);
        stimmt(cc, 1000);
    }

    // ── Wer darf, wann ──────────────────────────────────────────────────

    @Test
    void aushilfe_siehtStandUndBuchtAb_sonstNichts() {
        Shop s = laden("Aushilfe");
        karte(s);
        CustomerCard cc = kunde(s, 1000);
        var offen = gutscheine.ausstellen(500, "Kim Muster", key(), kasse(s));
        assertThat(guthaben.stand(qr(cc), aushilfe(s)).darfAufladen()).isFalse();
        assertThat(guthaben.stand(qr(cc), kasse(s)).darfAufladen()).isTrue();
        var ab = guthaben.abbuchen(qr(cc), 100, key(), aushilfe(s));
        assertThat(ab.letzteBuchung().stornierbar()).isFalse();
        assertThat(guthaben.info(aushilfe(s)).rechte())
                .isEqualTo(new GuthabenService.Rechte(true, false, false, false, false, false));
        assertThat(guthaben.info(kasse(s)).rechte())
                .isEqualTo(new GuthabenService.Rechte(true, true, true, true, true, true));
        for (Runnable r : List.<Runnable>of(
                () -> guthaben.aufladen(qr(cc), 100, key(), aushilfe(s)),
                () -> gutscheine.ausstellen(500, "Kim Muster", key(), aushilfe(s)),
                () -> gutscheine.neuerCode(offen.id(), aushilfe(s)),
                () -> gutscheine.stornieren(offen.id(), aushilfe(s)),
                () -> guthaben.storno(qr(cc), ab.letzteBuchung().id(), key(), aushilfe(s)),
                () -> guthaben.kartenlink(qr(cc), aushilfe(s)))) {
            // Der Text nennt, was die Aushilfe beim Guthaben darf, nicht "nur stempeln".
            assertThatThrownBy(r::run).isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                assertThat(e.getStatusCode().value()).isEqualTo(403);
                assertThat(e.getReason()).isEqualTo(GuthabenRegeln.NUR_ABBUCHEN_TEXT).contains("abbuchen");
            });
        }
        stimmt(cc, 900);
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(1400);
    }

    @Test
    void schalterAusUndTestphaseVorbei_keinNeuesGeld_aberAbbuchenUndStorno() {
        Shop s = laden("Gesperrt");
        karte(s);
        CustomerCard cc = kunde(s, 5000);
        s.setTestBis(Instant.now().minus(Duration.ofDays(Shop.SCHONFRIST_TAGE + 1)));
        shops.save(s);
        assertThat(guthaben.stand(qr(cc), kasse(s)).darfAufladen()).isFalse();
        assertThatThrownBy(() -> aufladen(s, cc, 100)).isInstanceOf(TarifPruefung.TestVorbei.class);
        assertThatThrownBy(() -> gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s))).isInstanceOf(TarifPruefung.TestVorbei.class);
        s.setGuthabenAktiv(false);
        shops.save(s);
        assertThatThrownBy(() -> aufladen(s, cc, 100)).isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s))).isInstanceOf(NoSuchElementException.class);
        var ab = abbuchen(s, cc, 700);
        stimmt(cc, 4300);
        guthaben.storno(qr(cc), ab.letzteBuchung().id(), key(), kasse(s));
        stimmt(cc, 5000);
    }

    @Test
    void andererLaden_siehtUndBuchtNichts() {
        Shop a = laden("A"), b = laden("B");
        karte(a);
        karte(b);
        CustomerCard cc = kunde(a, 5000);
        String buchung = abbuchen(a, cc, 100).letzteBuchung().id();
        CustomerCard eigene = kunde(b, 100);
        for (Runnable r : List.<Runnable>of(
                () -> guthaben.stand(qr(cc), kasse(b)),
                () -> aufladen(b, cc, 100),
                () -> abbuchen(b, cc, 100),
                () -> guthaben.storno(qr(cc), buchung, key(), kasse(b)),
                () -> guthaben.kartenlink(qr(cc), kasse(b)),
                // fremde Buchung ueber die eigene Karte
                () -> guthaben.storno(qr(eigene), buchung, key(), kasse(b)))) {
            assertThatThrownBy(r::run).isInstanceOfAny(IllegalArgumentException.class, NoSuchElementException.class);
        }
        stimmt(cc, 4900);
        assertThat(guthaben.buchungen(b, 0).items()).allMatch(z -> z.customerCardId().equals(eigene.getId()));
        assertThat(guthaben.uebersicht(b).offenCents()).isEqualTo(100);
    }

    /** Derselbe Schluessel in zwei Laeden sind zwei Vorgaenge. */
    @Test
    void schluesselGiltJeLaden() {
        Shop a = laden("A2"), b = laden("B2");
        karte(a);
        karte(b);
        CustomerCard ka = kunde(a, 1000), kb = kunde(b, 1000);
        String k = key();
        guthaben.abbuchen(qr(ka), 100, k, kasse(a));
        guthaben.abbuchen(qr(kb), 300, k, kasse(b));
        stimmt(ka, 900);
        stimmt(kb, 700);
    }

    /**
     * Im selben Laden gilt der Schluessel fuer alle Geraete: ein zweites Geraet
     * mit demselben Schluessel bucht nicht noch einmal. Wichtig fuer einen
     * Browser, der von Kasse auf Aushilfe umgestellt wurde und den offenen
     * Vorgang der Kasse noch einmal sendet.
     */
    @Test
    void schluesselGiltJeLaden_nichtJeGeraet() {
        Shop s = laden("Ein Schluessel");
        karte(s);
        CustomerCard cc = kunde(s, 2000);
        Kasse zweite = new Kasse(s, "Kasse 2", null, null, false, "GERAET-KASSE2");
        String ab = key(), auf = key();
        var erste = guthaben.abbuchen(qr(cc), 700, ab, kasse(s));
        for (Kasse wer : List.of(zweite, aushilfe(s))) {
            var nochmal = guthaben.abbuchen(qr(cc), 700, ab, wer);
            assertThat(nochmal.letzteBuchung().id()).isEqualTo(erste.letzteBuchung().id());
            assertThat(nochmal.standCents()).isEqualTo(1300);
            assertThatThrownBy(() -> guthaben.abbuchen(qr(cc), 701, ab, wer)).isInstanceOfSatisfying(
                    ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        }
        guthaben.aufladen(qr(cc), 500, auf, kasse(s));
        assertThat(guthaben.aufladen(qr(cc), 500, auf, zweite).standCents()).isEqualTo(1800);
        // Die Aushilfe darf nicht aufladen: 403, bevor der Schluessel nachgeschlagen wird.
        assertThatThrownBy(() -> guthaben.aufladen(qr(cc), 500, auf, aushilfe(s))).isInstanceOfSatisfying(
                ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(403));
        assertThat(buchungen.findAll().stream().filter(b -> b.getCustomerCardId().equals(cc.getId())
                && (ab.equals(b.getIdempotenzKey()) || auf.equals(b.getIdempotenzKey())))).hasSize(2);
        stimmt(cc, 1800);
    }

    // ── Drumherum ───────────────────────────────────────────────────────

    @Test
    void kaputterPush_brichtDieBuchungNichtAb() {
        Shop s = laden("Push");
        karte(s);
        CustomerCard cc = kunde(s, 1000);
        mitschrift.kaputt = true;
        assertThat(abbuchen(s, cc, 100).standCents()).isEqualTo(900);
        stimmt(cc, 900);
        assertThat(mitschrift.fuer(cc.getId())).last().satisfies(a -> {
            assertThat(a.deltaCents()).isEqualTo(-100);
            assertThat(a.standCents()).isEqualTo(900);
        });
    }

    @Test
    void abbuchenIstEinBesuch_aufladenNicht() {
        Shop s = laden("Besuch");
        Card card = karte(s);
        CustomerCard cc = kunde(s, 1000);
        aufladen(s, cc, 100);
        assertThat(scanLogs.countByCardId(card.getId())).isZero();
        Instant vorher = Instant.now().minusSeconds(1);
        abbuchen(s, cc, 100);
        assertThat(scanLogs.countByCardId(card.getId())).isEqualTo(1);
        CustomerCard danach = customerCards.findById(cc.getId()).orElseThrow();
        assertThat(danach.getLastVisitAt()).isAfter(vorher);
        assertThat(danach.getStamps()).isZero();
    }

    @Test
    void hoechstensEineAktiveKarte_undNurMitSchalter() throws Exception {
        Shop s = laden("Karten");
        List<Object> e = gleichzeitig(Collections.nCopies(3, () -> karte(s)));
        assertThat(fehler(e)).isEqualTo(2);
        Shop aus = laden("Aus");
        aus.setGuthabenAktiv(false);
        shops.save(aus);
        assertThatThrownBy(() -> karte(aus)).isInstanceOf(NoSuchElementException.class);
    }

    private void monat(Shop s, long verkauft, long aufgeladen) {
        var u = guthaben.uebersicht(s);
        assertThat(u.verkauftMonatCents()).as("verkauft").isEqualTo(verkauft);
        assertThat(u.aufgeladenMonatCents()).as("aufgeladen").isEqualTo(aufgeladen);
    }

    /** Verkauft = kassiert: Aufladungen und Gutscheine, jeder einmal, Storniertes nicht. */
    @Test
    void uebersicht_verkauftImMonat_gutscheineUndAufladungen() {
        Shop s = laden("Verkauft"), fremd = laden("Fremd");
        karte(s);
        karte(fremd);
        // 23:30 Uhr am 30.11. in Berlin.
        zeit("2026-11-30T22:30:00Z");
        kunde(fremd, 9900);
        var alt = gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s));
        monat(s, 1000, 0);

        // 00:30 Uhr am 1.12. in Berlin, in UTC noch November: der Verkauf von eben zaehlt nicht mehr.
        zeit("2026-11-30T23:30:00Z");
        monat(s, 0, 0);
        gutscheine.fuerMich(token(alt.url()), "de");
        monat(s, 0, 0);

        var g = gutscheine.ausstellen(2500, "Kim Muster", key(), kasse(s));
        monat(s, 2500, 0);
        var v = gutscheine.verschenken(token(g.url()), null, null);
        gutscheine.einloesen(token(v.geschenkUrl()), "de");
        monat(s, 2500, 0);

        CustomerCard cc = karteVon(g.id());
        aufladen(s, cc, 2000);
        monat(s, 4500, 2000);
        abbuchen(s, cc, 700);
        monat(s, 4500, 2000);

        var falsch = aufladen(s, cc, 300);
        var versehen = gutscheine.ausstellen(800, "Kim Muster", key(), kasse(s));
        monat(s, 5600, 2300);
        guthaben.storno(qr(cc), falsch.letzteBuchung().id(), key(), kasse(s));
        monat(s, 5300, 2000);
        gutscheine.stornieren(versehen.id(), kasse(s));
        monat(s, 4500, 2000);

        zeit("2026-12-31T23:00:00Z");
        monat(s, 0, 0);
    }

    @Test
    void uebersicht_zaehltKartenUndNichtAbgeholteGutscheine() {
        Shop s = laden("Uebersicht");
        karte(s);
        CustomerCard cc = kunde(s, 5000);
        aufladen(s, cc, 2000);
        var falsch = aufladen(s, cc, 1000);
        guthaben.storno(qr(cc), falsch.letzteBuchung().id(), key(), kasse(s));
        abbuchen(s, cc, 1500);
        gutscheine.ausstellen(3000, "Kim Muster", key(), kasse(s));
        var u = guthaben.uebersicht(s);
        assertThat(u.aktiv()).isTrue();
        assertThat(u.offenCents()).isEqualTo(5500 + 3000);
        assertThat(u.karten()).isEqualTo(1);
        assertThat(u.aufgeladenMonatCents()).isEqualTo(2000);
        assertThat(u.abgebuchtMonatCents()).isEqualTo(1500);
        assertThat(u.gutscheineOffenCents()).isEqualTo(3000);
        assertThat(u.gutscheineOffen()).isEqualTo(1);
        assertThat(guthaben.offenJeLaden()).containsEntry(s.getId(), 8500L);
        var seite = guthaben.buchungen(s, 0);
        assertThat(seite.totalItems()).isEqualTo(5);
        assertThat(seite.items().get(0).art()).hasToString("ABBUCHUNG");
        assertThat(guthaben.buchungen(s, 1).items()).isEmpty();
    }

    @Test
    void ansichtFuerDieKartenseite() {
        Shop s = laden("Ansicht");
        karte(s);
        CustomerCard cc = kunde(s, 5000);
        abbuchen(s, cc, 100);
        var a = guthaben.ansicht(cc.getId(), 1).orElseThrow();
        assertThat(a.standCents()).isEqualTo(4900);
        assertThat(a.buchungen()).singleElement().satisfies(b -> assertThat(b.art()).hasToString("ABBUCHUNG"));
        assertThat(guthaben.ansicht(cc.getId(), 0).orElseThrow().buchungen()).isEmpty();
        assertThat(guthaben.ansicht("CC-GIBTSNICHT", 5)).isEmpty();
    }
}
