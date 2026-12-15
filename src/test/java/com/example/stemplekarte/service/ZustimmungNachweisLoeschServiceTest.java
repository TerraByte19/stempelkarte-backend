package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ZustimmungNachweis;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.ZustimmungNachweisRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Nachweis der Zustimmung: bleibt, solange der Laden besteht, und geht mit
 * Ablauf des dritten Kalenderjahres nach dessen Loeschung (§§ 195, 199 BGB).
 * Zeilen ohne Laden bekommen beim Lauf den Vermerk "jetzt".
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:nachweisloeschtest;DB_CLOSE_DELAY=-1")
@ExtendWith(OutputCaptureExtension.class)
class ZustimmungNachweisLoeschServiceTest {

    // 15.12.2026, 4:20 Uhr Berlin. Laden geloescht 2022 = faellig (ab 1.1.2026),
    // geloescht 2023 erst ab 1.1.2027. Grenze = 1.1.2023 0:00 Berlin = 31.12.2022 23:00 UTC.
    private static final Instant JETZT = Instant.parse("2026-12-15T03:20:00Z");
    private static final Instant GRENZE = Instant.parse("2022-12-31T23:00:00Z");

    @Autowired private ZustimmungNachweisRepository repo;
    @Autowired private ShopRepository shops;
    @Autowired private ZustimmungNachweisLoeschService ausgeliefert;

    private final BetreiberHinweisService melder = mock(BetreiberHinweisService.class);

    @BeforeEach
    void leeren() { repo.deleteAll(); }

    private ZustimmungNachweisLoeschService dienst(boolean aktiv, int max) {
        return new ZustimmungNachweisLoeschService(repo, melder, aktiv, max);
    }

    private static Shop ohneSpeichern() {
        return Shop.create("geheim@laden.test", "hash", "Laden Geheim", 3);
    }

    private String nachweis(Shop shop) {
        return repo.saveAndFlush(ZustimmungNachweis.neu(shop, ZustimmungNachweis.Art.ANMELDUNG, "2026-12-15",
                "2026-12-15", true, "geheim@laden.test", "de", "Ich stimme zu.",
                Instant.parse("2023-01-10T10:00:00Z"))).getId();
    }

    /** Nachweis eines Ladens, den es nicht gibt, mit Vermerk "geloescht am". */
    private String geloeschtAm(Instant am) {
        // Erst alle bisherigen Verwaisten festschreiben, dann nur die neue markieren.
        repo.markiereVerwaiste(Instant.parse("2099-01-01T00:00:00Z"));
        String id = nachweis(ohneSpeichern());
        repo.markiereVerwaiste(am);
        return id;
    }

    private Instant vermerk(String id) {
        return repo.findById(id).orElseThrow().getLadenGeloeschtAm();
    }

    @Test
    void ladenBestehtNoch_bleibtOhneVermerk() {
        Shop laden = shops.save(Shop.create("da@laden.test", "hash", "Da", 3));
        String id = nachweis(laden);

        assertThat(dienst(true, 500).lauf(JETZT)).isZero();

        assertThat(repo.existsById(id)).isTrue();
        assertThat(vermerk(id)).isNull();
    }

    @Test
    void verwaist_bekommtVermerkJetzt_undBleibt() {
        String id = nachweis(ohneSpeichern());

        assertThat(dienst(true, 500).lauf(JETZT)).isZero();

        assertThat(repo.existsById(id)).isTrue();
        assertThat(vermerk(id)).isEqualTo(JETZT);
        // Ein spaeterer Lauf verschiebt den Vermerk nicht.
        dienst(true, 500).lauf(JETZT.plusSeconds(86400));
        assertThat(vermerk(id)).isEqualTo(JETZT);
    }

    @Test
    void verwaist_auchImTrockenlaufMarkiert() {
        String id = nachweis(ohneSpeichern());

        assertThat(dienst(false, 500).lauf(JETZT)).isZero();

        assertThat(vermerk(id)).isEqualTo(JETZT);
    }

    @Test
    void genauAnDerGrenze() {
        // 31.12.2022 23:59:59 Berlin: Jahr 2022, faellig. 1.1.2023 0:00 Berlin: Jahr 2023, noch nicht.
        String alt = geloeschtAm(GRENZE.minusMillis(1));
        String bleibt = geloeschtAm(GRENZE);
        String dezember2023 = geloeschtAm(Instant.parse("2023-12-15T10:00:00Z"));
        String juenger = geloeschtAm(Instant.parse("2025-06-01T10:00:00Z"));

        assertThat(dienst(true, 500).lauf(JETZT)).isEqualTo(1);

        assertThat(repo.existsById(alt)).isFalse();
        assertThat(repo.existsById(bleibt)).isTrue();
        assertThat(repo.existsById(dezember2023)).isTrue();
        assertThat(repo.existsById(juenger)).isTrue();
        // Silvester 23:59 Berlin: noch nichts.
        assertThat(dienst(true, 500).lauf(Instant.parse("2026-12-31T22:59:00Z"))).isZero();
        // 1.1.2027 0:00 Berlin: das ganze Jahr 2023 ist dran, 2025 nicht.
        assertThat(dienst(true, 500).lauf(Instant.parse("2026-12-31T23:00:00Z"))).isEqualTo(2);
        assertThat(repo.existsById(bleibt)).isFalse();
        assertThat(repo.existsById(dezember2023)).isFalse();
        assertThat(repo.existsById(juenger)).isTrue();
    }

    @Test
    void schalterAus_nichtsGeloescht_nurAnzahlImLog(CapturedOutput log) {
        String alt1 = geloeschtAm(Instant.parse("2022-06-01T12:00:00Z"));
        String alt2 = geloeschtAm(Instant.parse("2021-05-01T12:00:00Z"));

        assertThat(dienst(false, 500).lauf(JETZT)).isZero();
        assertThat(ausgeliefert.lauf(JETZT)).isZero();

        assertThat(repo.existsById(alt1)).isTrue();
        assertThat(repo.existsById(alt2)).isTrue();
        assertThat(log.getAll()).contains("[NACHWEIS] Trockenlauf: wuerde 2 Nachweise der Zustimmung loeschen")
                .doesNotContain("Geheim").doesNotContain("geheim@");
        verifyNoInteractions(melder);
    }

    @Test
    void abWerkAus_startLogSagtAus(CapturedOutput log) {
        dienst(false, 500);
        assertThat(log.getAll()).contains("[NACHWEIS] Loeschung mit Ablauf des 3. Kalenderjahres nach Loeschung des Ladens: AUS");
        dienst(true, 500);
        assertThat(log.getAll()).contains("[NACHWEIS] Loeschung mit Ablauf des 3. Kalenderjahres nach Loeschung des Ladens: AKTIV");
    }

    @Test
    void notbremse_zuVieleAufEinmal() {
        for (int i = 0; i < 3; i++) geloeschtAm(GRENZE.minusSeconds(60));

        assertThat(dienst(true, 2).lauf(JETZT)).isZero();
        assertThat(repo.count()).isEqualTo(3);
        verify(melder).melden(eq("LOESCHUNG"), isNull(), isNull(),
                eq("Löschung angehalten (Nachweis der Zustimmung)"),
                contains("ZUSTIMMUNG_NACHWEIS_LOESCHUNG_MAX_PRO_LAUF"));

        assertThat(dienst(true, 3).lauf(JETZT)).isEqualTo(3);
        assertThat(repo.count()).isZero();
    }
}
