package com.example.stemplekarte.model;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Vertragsende (Grundlage der Loeschung nach 30 Tagen): nur ein gekuendigtes
 * Abo mit Sperre "ENDE" zaehlt. Alles Unklare ergibt kein Vertragsende.
 */
class VertragsendeTest {

    private static final Instant ENDE = Instant.parse("2027-01-31T23:00:00Z");

    private Shop gekuendigt() {
        Shop s = Shop.create("v@test.invalid", "hash", "Laden", 3);
        s.setStripeAbo("sub_1", "canceled", "MONAT", ENDE, false);
        s.setZahlungGesperrtAb(ENDE, Shop.SPERRE_ENDE);
        return s;
    }

    @Test
    void gekuendigtesAbo_mitSperreEnde_setztVertragsende() {
        Shop s = gekuendigt();
        assertThat(s.getVertragEndeAm()).isEqualTo(ENDE);
        s.setStripeAbo("sub_1", "incomplete_expired", "MONAT", ENDE, false);
        assertThat(s.getVertragEndeAm()).isEqualTo(ENDE);
    }

    @Test
    void laufendesOderOffenesAbo_keinVertragsende() {
        for (String status : new String[]{"active", "trialing", "past_due", "unpaid", "incomplete"}) {
            Shop s = gekuendigt();
            s.setStripeAbo("sub_2", status, "MONAT", ENDE, false);
            assertThat(s.getVertragEndeAm()).as(status).isNull();
        }
    }

    @Test
    void ausfall_keinVertragsende() {
        Shop s = gekuendigt();
        s.setZahlungGesperrtAb(ENDE, Shop.SPERRE_AUSFALL);
        assertThat(s.getVertragEndeAm()).isNull();
    }

    @Test
    void sperreOhneGrund_alterStand_keinVertragsende() {
        Shop s = Shop.create("v@test.invalid", "hash", "Laden", 3);
        s.setStripeAbo("sub_1", "canceled", "MONAT", ENDE, false);
        s.setZahlungGesperrtAb(ENDE);
        assertThat(s.getZahlungSperrGrund()).isNull();
        assertThat(s.getVertragEndeAm()).isNull();
    }

    @Test
    void gratismonat_gesetzt_keinVertragsende() {
        Shop s = gekuendigt();
        s.setTestBis(ENDE.minus(Duration.ofDays(3)));
        assertThat(s.getVertragEndeAm()).isNull();
    }

    @Test
    void ohneStripe_nieVertragsende_auchNichtBeiAdminSperre() {
        Shop s = Shop.create("v@test.invalid", "hash", "Laden", 3);
        s.setActive(false);
        s.setZahlungGesperrtAb(ENDE, Shop.SPERRE_ENDE);
        assertThat(s.getVertragEndeAm()).isNull();
    }

    @Test
    void adminHebtSperreAuf_vertragsendeUndMailVermerkWeg() {
        Shop s = gekuendigt();
        s.setLoeschMailAm(ENDE.plus(Duration.ofDays(23)));
        s.setZahlungGesperrtAb(null);
        assertThat(s.getVertragEndeAm()).isNull();
        assertThat(s.getLoeschMailAm()).isNull();
    }

    @Test
    void neuesDatum_mailVermerkWeg_gleichesDatum_bleibt() {
        Shop s = gekuendigt();
        Instant mail = ENDE.plus(Duration.ofDays(23));
        s.setLoeschMailAm(mail);
        s.setZahlungGesperrtAb(ENDE, Shop.SPERRE_ENDE);
        assertThat(s.getLoeschMailAm()).isEqualTo(mail);
        s.setZahlungGesperrtAb(ENDE.plus(Duration.ofDays(31)), Shop.SPERRE_ENDE);
        assertThat(s.getVertragEndeAm()).isEqualTo(ENDE.plus(Duration.ofDays(31)));
        assertThat(s.getLoeschMailAm()).isNull();
    }

    /** Demo und Ordner "Intern" aendern das Vertragsende nicht, schuetzen aber: danach zaehlt die alte Mail nicht. */
    @Test
    void kurzGeschuetzt_mailVermerkWeg_vertragsendeBleibt() {
        java.util.List<java.util.function.Consumer<Shop>> schutz = java.util.List.of(
                s -> { s.setDemo(true); s.setDemo(false); },
                s -> { s.setAdminOrdner("Intern"); s.setAdminOrdner(""); },
                s -> { s.loeschungBeantragen(ENDE.plus(Duration.ofDays(24))); s.loeschungZuruecknehmen(); });
        for (var kurz : schutz) {
            Shop s = gekuendigt();
            s.setLoeschMailAm(ENDE.plus(Duration.ofDays(23)));
            kurz.accept(s);
            assertThat(s.getVertragEndeAm()).isEqualTo(ENDE);
            assertThat(s.getLoeschMailAm()).isNull();
        }
    }

    @Test
    void sonderpreisNull_keinVertragsende_zurueckAufPreis_wiederDa() {
        Shop s = gekuendigt();
        s.setFesterPreisCent(0);
        assertThat(s.getVertragEndeAm()).isNull();
        s.setFesterPreisCent(4900);
        assertThat(s.getVertragEndeAm()).isEqualTo(ENDE);
    }
}
