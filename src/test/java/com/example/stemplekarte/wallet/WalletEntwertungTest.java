package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.AppleDeviceRegistration;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.WalletGrabstein;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.WalletGrabsteinRepository;
import com.example.stemplekarte.service.LadenLoeschung;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Geloeschte Karten gegen eine echte Datenbank: Laden loeschen schreibt
 * Grabsteine fuer Karten mit iPhone und laesst deren Registrierungen stehen,
 * damit das iPhone den ungueltigen Pass noch abholen kann. Das Aufraeumen
 * nimmt nach der Frist beides weg.
 *
 * Vorher loeschte LadenLoeschung die Registrierungen sofort mit der Karte:
 * kein iPhone erfuhr je davon, der Pass blieb gueltig aussehend liegen.
 *
 * DSGVO-Loeschung (Inhaber-Entscheidung 07.12.): Grabstein und Registrierung
 * nur 30 statt 90 Tage.
 */
@DataJpaTest
@Import({LadenLoeschung.class, WalletEntwertung.class})
class WalletEntwertungTest {

    @Autowired private LadenLoeschung loeschung;
    @Autowired private WalletEntwertung entwertung;
    @Autowired private TestEntityManager em;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;
    @Autowired private CustomerCardRepository customerCards;
    @Autowired private AppleDeviceRepository appleDevices;
    @Autowired private WalletGrabsteinRepository grabsteine;
    @Autowired private org.springframework.transaction.PlatformTransactionManager tx;

    @Test
    void ladenLoeschen_grabsteinNurMitIphone_registrierungBleibt() {
        Shop shop = shops.save(Shop.create("weg@laden.test", "hash", "Café Weg", 3));
        Card karte = cards.save(Card.create(shop, "Kaffeekarte", "10 Stempel", 10, "Kaffee"));
        Customer mitIphone = Customer.create("Ayşe", "ayse@kunde.test");
        mitIphone.setLanguage("tr");
        customers.save(mitIphone);
        Customer ohne = customers.save(Customer.create("Ohne", "ohne@kunde.test"));
        CustomerCard cc1 = customerCards.save(CustomerCard.create(mitIphone, karte));
        CustomerCard cc2 = customerCards.save(CustomerCard.create(ohne, karte));
        appleDevices.save(AppleDeviceRegistration.of("geraet-1", cc1.getId(), "push-1"));
        appleDevices.save(AppleDeviceRegistration.of("geraet-2", cc1.getId(), "push-2"));
        String token = cc1.getAuthToken();
        em.flush();
        em.clear();

        loeschung.loesche(shop.getId());
        em.flush();
        em.clear();

        assertThat(customerCards.findById(cc1.getId())).isEmpty();
        WalletGrabstein g = grabsteine.findById(cc1.getId()).orElseThrow();
        assertThat(g.getSprache()).isEqualTo("tr");
        assertThat(g.getLadenName()).isEqualTo("Café Weg");
        assertThat(g.getKartenName()).isEqualTo("Kaffeekarte");
        assertThat(g.tokenPasst(token)).isTrue();
        assertThat(g.tokenPasst("falsch")).isFalse();
        // Beide Geraete bleiben registriert, sonst laeuft der Push ins Leere.
        assertThat(appleDevices.findBySerialNumber(cc1.getId())).hasSize(2);
        // Karte ohne iPhone: kein Grabstein, nichts bleibt liegen.
        assertThat(grabsteine.findById(cc2.getId())).isEmpty();
    }

    @Test
    void grabstein_merktWalletNamenDerKarte() {
        // Der ungueltige Pass zeigt denselben Namen wie zuletzt der lebende
        // (Card#walletNameOderLaden), nicht ploetzlich den Ladennamen.
        Shop shop = shops.save(Shop.create("wn@laden.test", "hash", "Café Weg GmbH", 3));
        Card karte = Card.create(shop, "Kaffeekarte", "10 Stempel", 10, "Kaffee");
        karte.updateWalletName("Café Weg");
        cards.save(karte);
        CustomerCard cc = customerCards.save(CustomerCard.create(
                customers.save(Customer.create("Kunde", "wn@kunde.test")), karte));
        appleDevices.save(AppleDeviceRegistration.of("geraet-wn", cc.getId(), "push-wn"));
        em.flush();
        em.clear();

        loeschung.loesche(shop.getId());
        em.flush();
        em.clear();

        assertThat(grabsteine.findById(cc.getId()).orElseThrow().getLadenName()).isEqualTo("Café Weg");
    }

    @Test
    void grabstein_enthaeltKeinePersonendaten() {
        Shop shop = shops.save(Shop.create("p@laden.test", "hash", "Laden", 3));
        Card karte = cards.save(Card.create(shop, "Karte", "x", 10, "Kaffee"));
        Customer k = customers.save(Customer.create("Max Mustermann", "max@kunde.test"));
        CustomerCard cc = customerCards.save(CustomerCard.create(k, karte));
        appleDevices.save(AppleDeviceRegistration.of("geraet-p", cc.getId(), "push-p"));
        em.flush();

        entwertung.vorLoeschen(List.of(cc));
        em.flush();

        Object[] zeile = (Object[]) em.getEntityManager().createNativeQuery(
                "select * from wallet_grabsteine where serial_number = :s")
                .setParameter("s", cc.getId()).getSingleResult();
        String alles = java.util.Arrays.toString(zeile);
        assertThat(alles).doesNotContain("Max").doesNotContain("max@kunde.test")
                .doesNotContain(k.getId()).doesNotContain(cc.getAuthToken());
    }

    @Test
    void aufraeumen_nachFrist_grabsteinUndRegistrierungenWeg() {
        Instant jetzt = Instant.now();
        grabsteine.save(WalletGrabstein.create("CC-ALT", "token-alt-1234567890", "de", "Laden", "Karte",
                jetzt.minus(Duration.ofDays(entwertung.tage() + 1))));
        grabsteine.save(WalletGrabstein.create("CC-NEU", "token-neu-1234567890", "de", "Laden", "Karte",
                jetzt.minus(Duration.ofDays(entwertung.tage() - 1))));
        appleDevices.save(AppleDeviceRegistration.of("geraet-a", "CC-ALT", "push-a"));
        appleDevices.save(AppleDeviceRegistration.of("geraet-n", "CC-NEU", "push-n"));
        appleDevices.save(AppleDeviceRegistration.of("geraet-x", "CC-LEBT", "push-x"));
        em.flush();

        int weg = entwertung.aufraeumen(jetzt);
        em.flush();
        em.clear();

        assertThat(weg).isEqualTo(1);
        assertThat(grabsteine.findById("CC-ALT")).isEmpty();
        assertThat(appleDevices.findBySerialNumber("CC-ALT")).isEmpty();
        assertThat(grabsteine.findById("CC-NEU")).isPresent();
        assertThat(appleDevices.findBySerialNumber("CC-NEU")).hasSize(1);
        // Registrierungen lebender Karten fasst das Aufraeumen nicht an.
        assertThat(appleDevices.findBySerialNumber("CC-LEBT")).hasSize(1);
    }

    @Test
    void dsgvoGrabstein_nach30TagenWeg_ladenGrabsteinBleibt90() {
        assertThat(entwertung.tageDsgvo()).isEqualTo(30);
        Shop shop = shops.save(Shop.create("dsgvo@laden.test", "hash", "Laden", 3));
        Card karte = cards.save(Card.create(shop, "Karte", "x", 10, "Kaffee"));
        Customer k = customers.save(Customer.create("D", "d@kunde.test"));
        CustomerCard cc = customerCards.save(CustomerCard.create(k, karte));
        appleDevices.save(AppleDeviceRegistration.of("geraet-d", cc.getId(), "push-d"));
        em.flush();
        entwertung.vorLoeschenDsgvo(List.of(cc));
        em.flush();
        em.clear();
        assertThat(grabsteine.findById(cc.getId()).orElseThrow().isDsgvo()).isTrue();

        Instant jetzt = Instant.now();
        grabsteine.save(WalletGrabstein.create("CC-LADEN-31", "token-laden-1234567890", "de", "L", "K",
                jetzt.minus(Duration.ofDays(31))));
        appleDevices.save(AppleDeviceRegistration.of("geraet-l", "CC-LADEN-31", "push-l"));
        em.flush();

        // 31 Tage spaeter: der DSGVO-Grabstein samt Registrierung ist weg, der
        // eines geloeschten Ladens (gleich alt) bleibt bis 90 Tage.
        int weg = entwertung.aufraeumen(jetzt.plus(Duration.ofDays(31)));
        em.flush();
        em.clear();
        assertThat(weg).isEqualTo(1);
        assertThat(grabsteine.findById(cc.getId())).isEmpty();
        assertThat(appleDevices.findBySerialNumber(cc.getId())).isEmpty();
        assertThat(grabsteine.findById("CC-LADEN-31")).isPresent();
        assertThat(appleDevices.findBySerialNumber("CC-LADEN-31")).hasSize(1);
    }

    /**
     * Loeschzeit nach dem Commit (Review 07.12.): vorher galt die Zeit mitten
     * in der Loeschung. Bekam ein iPhone vor dem Commit einen Stand danach
     * (andere Karte geaendert), meldete die Poll-Liste den Grabstein nie.
     * Hier dauert die Loeschung kuenstlich - die Loeschzeit muss danach liegen.
     */
    @Test
    @org.springframework.transaction.annotation.Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void loeschzeit_liegtNachDemCommit() {
        var tt = new org.springframework.transaction.support.TransactionTemplate(tx);
        String suffix = java.util.UUID.randomUUID().toString().substring(0, 8);
        CustomerCard cc = tt.execute(s -> {
            Shop shop = shops.save(Shop.create("commit-" + suffix + "@laden.test", "hash", "Laden", 3));
            Card karte = cards.save(Card.create(shop, "Karte", "x", 10, "Kaffee"));
            Customer k = customers.save(Customer.create("C", "c-" + suffix + "@kunde.test"));
            CustomerCard c = customerCards.save(CustomerCard.create(k, karte));
            appleDevices.save(AppleDeviceRegistration.of("geraet-" + suffix, c.getId(), "push-" + suffix));
            return c;
        });
        Instant[] mittendrin = new Instant[1];
        tt.executeWithoutResult(s -> {
            entwertung.vorLoeschen(List.of(customerCards.findById(cc.getId()).orElseThrow()));
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            mittendrin[0] = Instant.now();
        });
        // Die Datenbank speichert nur Mikrosekunden: liegt der Commit in derselben
        // Mikrosekunde wie "mittendrin", war der Vergleich mit Nanosekunden rot.
        assertThat(grabsteine.findById(cc.getId()).orElseThrow().getGeloeschtAm())
                .isAfterOrEqualTo(mittendrin[0].truncatedTo(java.time.temporal.ChronoUnit.MICROS));
    }

    @Test
    void karteDeaktiviert_hebtUpdatedAtAn() throws Exception {
        Shop shop = shops.save(Shop.create("d@laden.test", "hash", "Laden", 3));
        Card karte = cards.save(Card.create(shop, "Karte", "x", 10, "Kaffee"));
        Customer k = customers.save(Customer.create("K", "k@kunde.test"));
        CustomerCard cc = customerCards.save(CustomerCard.create(k, karte));
        Instant vorher = cc.getUpdatedAt();
        em.flush();
        em.clear();
        Thread.sleep(5);

        entwertung.karteDeaktiviert(karte);
        em.flush();
        em.clear();

        // Sonst meldete die Poll-Liste (passesUpdatedSince) die Karte nicht,
        // und das iPhone holte den ungueltigen Pass nie.
        assertThat(customerCards.findById(cc.getId()).orElseThrow().getUpdatedAt()).isAfter(vorher);
    }
}
