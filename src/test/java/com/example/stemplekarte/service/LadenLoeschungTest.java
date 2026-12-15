package com.example.stemplekarte.service;

import com.example.stemplekarte.model.*;
import com.example.stemplekarte.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * "Laden loeschen" gegen eine echte Datenbank: alles vom Laden ist weg,
 * der andere Laden und seine Kunden bleiben, Zahlungen bleiben.
 */
@DataJpaTest
@Import({LadenLoeschung.class, LadenLoeschungTest.Konfig.class})
class LadenLoeschungTest {

    static final String GEHEIM = "geheim-nur-fuer-diesen-test";

    /** Der echte ShopService mit Merker und HMAC-Schluessel; Passwort und JWT braucht das Loeschen nicht. */
    @TestConfiguration
    static class Konfig {
        @Bean
        ShopService shopService(ShopRepository shops, StaffTokenRepository staff, GratisMonatRepository gratis) {
            return new ShopService(shops, staff,
                    org.mockito.Mockito.mock(org.springframework.security.crypto.password.PasswordEncoder.class),
                    org.mockito.Mockito.mock(com.example.stemplekarte.security.JwtService.class), gratis, GEHEIM);
        }
    }

    @Autowired private LadenLoeschung loeschung;
    @Autowired private TestEntityManager em;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;
    @Autowired private CustomerCardRepository customerCards;
    @Autowired private AppleDeviceRepository appleDevices;
    @Autowired private RewardRepository rewards;
    @Autowired private StaffTokenRepository staffTokens;
    @Autowired private ScanLogRepository scanLogs;
    @Autowired private PointsBookingRepository punkte;
    @Autowired private GeoVorfallRepository geo;
    @Autowired private StimmeRepository stimmen;
    @Autowired private ShopPaymentRepository zahlungen;
    @Autowired private LadenMitteilungRepository mitteilungen;
    @Autowired private StripeGebuehrRepository gebuehren;
    @Autowired private GratisMonatRepository gratisMonate;
    @Autowired private ZustimmungNachweisRepository nachweise;

    @Test
    void loeschtAllesVomLaden_andererLadenUndGemeinsameKundenBleiben() {
        Shop weg = shops.save(Shop.create("weg@laden.test", "hash", "Weg", 3));
        Shop bleibt = shops.save(Shop.create("bleibt@laden.test", "hash", "Bleibt", 3));
        Card karte = cards.save(Card.create(weg, "Kaffee", "10 Stempel", 10, "Kaffee"));
        Card fremdeKarte = cards.save(Card.create(bleibt, "Tee", "5 Stempel", 5, "Tee"));

        Customer nurHier = customers.save(Customer.create("Nur Hier", "nur@kunde.test"));
        Customer beide = customers.save(Customer.create("Beide", "beide@kunde.test"));
        CustomerCard cc1 = customerCards.save(CustomerCard.create(nurHier, karte));
        CustomerCard cc2 = customerCards.save(CustomerCard.create(beide, karte));
        CustomerCard fremd = customerCards.save(CustomerCard.create(beide, fremdeKarte));
        appleDevices.save(AppleDeviceRegistration.of("geraet-1", cc1.getId(), "push-1"));
        appleDevices.save(AppleDeviceRegistration.of("geraet-2", fremd.getId(), "push-2"));
        rewards.save(Reward.create(karte, "Kuchen", 500, 0));
        staffTokens.save(StaffToken.create(weg, "Theke"));
        scanLogs.save(ScanLog.create(weg.getId(), karte.getId(), nurHier.getId(), 1, 0));
        scanLogs.save(ScanLog.create(weg.getId(), karte.getId(), beide.getId(), 1, 0));
        scanLogs.save(ScanLog.create(bleibt.getId(), fremdeKarte.getId(), beide.getId(), 1, 0));
        punkte.save(PointsBooking.earn(cc1, weg.getId(), 100, 100, 100, "Theke"));
        geo.save(GeoVorfall.create(weg.getId(), karte.getId(), nurHier.getId(), "Theke",
                GeoVorfall.Art.WEIT_WEG, 52.5, 13.4, 500L));
        stimmen.save(Stimme.create(weg, "Tolle Sache mit den Karten!", "Ayşe", "Berlin", Instant.now()));
        zahlungen.save(ShopPayment.create(weg.getId(), "STRIPE-in_1", new BigDecimal("49.00"), 1,
                null, LocalDate.of(2027, 1, 31), ShopPayment.QUELLE_STRIPE));
        // Neue Tabellen von main: Mitteilungen, Gebuehren.
        Instant jetzt = Instant.now();
        LadenMitteilung anWeg = mitteilungen.save(LadenMitteilung.create(LadenMitteilung.Art.INFO,
                "Nur fuer den Laden, der geht", jetzt, jetzt.plusSeconds(3600), weg.getId(), "Weg"));
        LadenMitteilung anAlle = mitteilungen.save(LadenMitteilung.create(LadenMitteilung.Art.WARTUNG,
                "Wartung fuer alle", jetzt, jetzt.plusSeconds(3600), null, null));
        LadenMitteilung anBleibt = mitteilungen.save(LadenMitteilung.create(LadenMitteilung.Art.INFO,
                "Nur fuer den anderen", jetzt, jetzt.plusSeconds(3600), bleibt.getId(), "Bleibt"));
        gebuehren.save(StripeGebuehr.create("RUECK-du_1", weg.getId(), StripeGebuehr.ART_RUECKHOLUNG, 1500, "ii_1"));
        em.flush();
        em.clear();

        LadenLoeschung.Ergebnis e = loeschung.loesche(weg.getId());
        em.flush();
        em.clear();

        assertThat(e.karten()).isEqualTo(1);
        assertThat(e.kundenkarten()).isEqualTo(2);
        assertThat(e.kunden()).isEqualTo(1);
        assertThat(e.scans()).isEqualTo(2);

        assertThat(shops.findById(weg.getId())).isEmpty();
        assertThat(cards.findById(karte.getId())).isEmpty();
        assertThat(customerCards.findById(cc1.getId())).isEmpty();
        assertThat(customerCards.findById(cc2.getId())).isEmpty();
        assertThat(customers.findById(nurHier.getId())).isEmpty();
        assertThat(appleDevices.findBySerialNumber(cc1.getId())).isEmpty();
        assertThat(rewards.findAll()).isEmpty();
        assertThat(staffTokens.findAll()).isEmpty();
        assertThat(scanLogs.findByShopIdOrderByScannedAtDesc(weg.getId())).isEmpty();
        assertThat(punkte.findAll()).isEmpty();
        assertThat(geo.findAll()).isEmpty();
        assertThat(stimmen.findAll()).isEmpty();

        // Der andere Laden, seine Karte, der gemeinsame Kunde und seine Daten bleiben.
        assertThat(shops.findById(bleibt.getId())).isPresent();
        assertThat(cards.findById(fremdeKarte.getId())).isPresent();
        assertThat(customers.findById(beide.getId())).isPresent();
        assertThat(customerCards.findById(fremd.getId())).isPresent();
        assertThat(appleDevices.findBySerialNumber(fremd.getId())).hasSize(1);
        assertThat(scanLogs.findByShopIdOrderByScannedAtDesc(bleibt.getId())).hasSize(1);
        // Buchungsbelege bleiben (Aufbewahrungspflicht).
        assertThat(zahlungen.findByReference("STRIPE-in_1")).isPresent();
        assertThat(gebuehren.findById("RUECK-du_1")).isPresent();
        // Mitteilungen: nur die an diesen Laden sind weg.
        assertThat(mitteilungen.findById(anWeg.getId())).isEmpty();
        assertThat(mitteilungen.findById(anAlle.getId())).isPresent();
        assertThat(mitteilungen.findById(anBleibt.getId())).isPresent();
        // Gratis-Monat-Merker: HMAC der E-Mail, ueber den Weg aus ShopService.
        assertThat(gratisMonate.existsById(ShopService.gratisMonatSchluessel("weg@laden.test", GEHEIM))).isTrue();
        assertThat(gratisMonate.findAll()).hasSize(1);
    }

    /**
     * Nachweis der Zustimmung: bleibt beim Loeschen stehen und bekommt den
     * Zeitpunkt, ab dem die drei Jahre laufen. Der andere Laden bleibt ohne
     * Vermerk.
     */
    @Test
    void nachweisBleibt_bekommtLadenGeloeschtAm() {
        Shop weg = shops.save(Shop.create("nachweis-weg@laden.test", "hash", "Weg", 3));
        Shop bleibt = shops.save(Shop.create("nachweis-bleibt@laden.test", "hash", "Bleibt", 3));
        Instant damals = Instant.parse("2026-12-01T10:00:00Z");
        ZustimmungNachweis n1 = nachweise.save(ZustimmungNachweis.neu(weg, ZustimmungNachweis.Art.ANMELDUNG,
                "2026-12-15", "2026-12-15", true, "nachweis-weg@laden.test", "de", "Ich stimme zu.", damals));
        ZustimmungNachweis n2 = nachweise.save(ZustimmungNachweis.neu(weg, ZustimmungNachweis.Art.LOGIN_DIALOG,
                "2027-01-15", "2027-01-15", null, "nachweis-weg@laden.test", "de", "Ich stimme zu.", damals));
        ZustimmungNachweis fremd = nachweise.save(ZustimmungNachweis.neu(bleibt, ZustimmungNachweis.Art.ANMELDUNG,
                "2026-12-15", "2026-12-15", true, "nachweis-bleibt@laden.test", "de", "Ich stimme zu.", damals));
        em.flush();
        em.clear();

        Instant vorher = Instant.now();
        loeschung.loesche(weg.getId());
        em.flush();
        em.clear();

        assertThat(shops.findById(weg.getId())).isEmpty();
        ZustimmungNachweis a = nachweise.findById(n1.getId()).orElseThrow();
        ZustimmungNachweis b = nachweise.findById(n2.getId()).orElseThrow();
        assertThat(a.getLadenGeloeschtAm()).isNotNull().isAfterOrEqualTo(vorher.minusSeconds(1));
        assertThat(b.getLadenGeloeschtAm()).isEqualTo(a.getLadenGeloeschtAm());
        // Inhalt unveraendert.
        assertThat(a.getEmail()).isEqualTo("nachweis-weg@laden.test");
        assertThat(a.getHakenText()).isEqualTo("Ich stimme zu.");
        assertThat(nachweise.findById(fremd.getId()).orElseThrow().getLadenGeloeschtAm()).isNull();
    }

    @Test
    void bilder_nurEigeneMitLadenOderKartenId() {
        Shop s = Shop.create("bild@laden.test", "hash", "Bild", 3);
        String eigen = "https://res.cloudinary.com/x/image/upload/v1/stampit/heroes/hero-" + s.getId() + ".png";
        String fremd = "https://res.cloudinary.com/x/image/upload/v1/stampit/heroes/hero-SHOP-ANDERER.png";
        s.setHeroImageUrl(eigen);
        s.setLogoOriginalUrl(fremd);
        assertThat(LadenLoeschung.bilderVon(s, List.of())).containsExactly(eigen);
    }

    /**
     * Konto loeschen, Aufraeumer-Rennen: der Admin nimmt die Loeschung
     * zurueck, waehrend der Lauf um 03:30 seine Liste schon geladen hat.
     * Die Loesch-Transaktion prueft den frischen Stand.
     */
    @Test
    void wennFaellig_loeschtNurBeiStehendemAntragVorDerGrenze() {
        Instant jetzt = Instant.parse("2026-12-01T10:00:00Z");
        Instant grenze = jetzt.minus(Duration.ofDays(Shop.LOESCH_FRIST_TAGE));

        Shop faellig = shops.save(Shop.create("faellig@laden.test", "hash", "Faellig", 3));
        faellig.loeschungBeantragen(jetzt.minus(Duration.ofDays(31)));
        shops.save(faellig);

        Shop zurueck = shops.save(Shop.create("zurueck@laden.test", "hash", "Zurueck", 3));
        zurueck.loeschungBeantragen(jetzt.minus(Duration.ofDays(31)));
        shops.save(zurueck);
        zurueck.loeschungZuruecknehmen();
        shops.save(zurueck);

        Shop jung = shops.save(Shop.create("jung@laden.test", "hash", "Jung", 3));
        jung.loeschungBeantragen(jetzt.minus(Duration.ofDays(29)));
        shops.save(jung);

        assertThat(loeschung.loeschenWennFaellig(faellig.getId(), grenze, OHNE_SCHUTZ)).isNotNull();
        assertThat(loeschung.loeschenWennFaellig(zurueck.getId(), grenze, OHNE_SCHUTZ)).isNull();
        assertThat(loeschung.loeschenWennFaellig(jung.getId(), grenze, OHNE_SCHUTZ)).isNull();
        assertThat(loeschung.loeschenWennFaellig("gibt-es-nicht", grenze, OHNE_SCHUTZ)).isNull();

        assertThat(shops.findById(faellig.getId())).isEmpty();
        assertThat(shops.findById(zurueck.getId())).isPresent();
        assertThat(shops.findById(jung.getId())).isPresent();
    }

    private static final java.util.function.Function<Shop, String> OHNE_SCHUTZ = s -> null;

    /**
     * Die Sicherung (Demo, LOESCHUNG_GESCHUETZT, Ordner "Intern") wird mit
     * Zeilensperre auf dem frischen Stand geprueft: ein Grund = nicht loeschen.
     */
    @Test
    void wennFaellig_geschuetzt_bleibt() {
        Instant jetzt = Instant.parse("2026-12-01T10:00:00Z");
        Instant grenze = jetzt.minus(Duration.ofDays(Shop.LOESCH_FRIST_TAGE));
        Shop intern = shops.save(Shop.create("intern@laden.test", "hash", "Intern", 3));
        intern.loeschungBeantragen(jetzt.minus(Duration.ofDays(31)));
        intern.setAdminOrdner("Intern");
        shops.save(intern);

        assertThat(loeschung.loeschenWennFaellig(intern.getId(), grenze,
                s -> "intern".equalsIgnoreCase(s.getAdminOrdner()) ? "Ordner Intern" : null)).isNull();
        assertThat(shops.findById(intern.getId())).isPresent();
    }

    @Test
    void abfrageFuerAufraeumer_nimmtNurAntraegeVorDerGrenze() {
        Instant jetzt = Instant.parse("2026-12-01T10:00:00Z");
        Shop alt = shops.save(Shop.create("alt@laden.test", "hash", "Alt", 3));
        alt.loeschungBeantragen(jetzt.minus(Duration.ofDays(31)));
        shops.save(alt);
        Shop jung = shops.save(Shop.create("jung2@laden.test", "hash", "Jung", 3));
        jung.loeschungBeantragen(jetzt.minus(Duration.ofDays(29)));
        shops.save(jung);

        assertThat(shops.findByLoeschungBeantragtAmBefore(jetzt.minus(Duration.ofDays(30))))
                .extracting(Shop::getId)
                .contains(alt.getId())
                .doesNotContain(jung.getId());
    }
}
