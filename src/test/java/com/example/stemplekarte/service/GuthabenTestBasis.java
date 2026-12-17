package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.GuthabenBuchung;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.GuthabenBuchungRepository;
import com.example.stemplekarte.repository.GuthabenKontoRepository;
import com.example.stemplekarte.repository.GutscheinRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.service.GuthabenService.GuthabenAntwort;
import com.example.stemplekarte.service.GuthabenService.KartenDesign;
import com.example.stemplekarte.service.GuthabenService.Kasse;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Gemeinsamer Aufbau der Guthaben-Tests: ganzer Spring-Kontext, weil es um
 * echte Transaktionen, Sperren und Unique-Regeln geht. Mit Mocks liefe jeder
 * Wettlauf gruen, ohne dass einer stattfindet.
 *
 * Normal auf H2 im Speicher. Live laeuft Postgres: mit GUTHABEN_TEST_URL,
 * _DRIVER, _USER und _PASSWORT gehen dieselben Tests gegen eine (leere!)
 * Postgres-Datenbank. Dort macht eine verletzte Unique-Regel die ganze
 * Transaktion unbrauchbar, was H2 nicht nachstellt.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=${GUTHABEN_TEST_URL:jdbc:h2:mem:guthaben;DB_CLOSE_DELAY=-1}",
        "spring.datasource.driver-class-name=${GUTHABEN_TEST_DRIVER:org.h2.Driver}",
        "spring.datasource.username=${GUTHABEN_TEST_USER:sa}",
        "spring.datasource.password=${GUTHABEN_TEST_PASSWORT:}",
        "stempelkarte.guthaben.aktiv=true"})
@AutoConfigureMockMvc
@Import(GuthabenTestBasis.Meldungen.class)
public abstract class GuthabenTestBasis {

    /** Schreibt mit, was nach dem Commit gemeldet wird. kaputt = der Push wirft. */
    public static class Mitschrift implements GuthabenMeldung {
        public final List<Aenderung> alle = new CopyOnWriteArrayList<>();
        public volatile boolean kaputt;

        @Override
        public void nachGuthabenAenderung(Aenderung a) {
            alle.add(a);
            if (kaputt) throw new IllegalStateException("Push kaputt");
        }

        public List<Aenderung> fuer(String customerCardId) {
            return alle.stream().filter(a -> a.customerCardId().equals(customerCardId)).toList();
        }
    }

    @TestConfiguration
    public static class Meldungen {
        @Bean
        public Mitschrift mitschrift() { return new Mitschrift(); }
    }

    @Autowired protected GuthabenService guthaben;
    @Autowired protected GutscheinService gutscheine;
    @Autowired protected Mitschrift mitschrift;
    @Autowired protected ShopRepository shops;
    @Autowired protected CardRepository cards;
    @Autowired protected CustomerRepository customers;
    @Autowired protected CustomerCardRepository customerCards;
    @Autowired protected GuthabenKontoRepository konten;
    @Autowired protected GuthabenBuchungRepository buchungen;
    @Autowired protected GutscheinRepository gutscheinRepo;
    @Autowired protected JdbcTemplate jdbc;

    @AfterEach
    void aufraeumen() {
        guthaben.uhr(Clock.systemUTC());
        mitschrift.kaputt = false;
    }

    protected void zeit(String instant) { guthaben.uhr(Clock.fixed(Instant.parse(instant), ZoneOffset.UTC)); }

    protected static String key() { return UUID.randomUUID().toString(); }

    /** Laden mit eingeschaltetem Guthaben, ohne Standort-Zwang. */
    protected Shop laden(String name) {
        Shop s = Shop.create("guthaben-" + UUID.randomUUID() + "@test.invalid", "hash", name, 3);
        s.setGuthabenAktiv(true);
        s.setGeoBefreit(true);
        // Hoch, damit nur der Test der Tagesgrenze an sie stoesst (GuthabenTagesgrenzeTest).
        s.setGuthabenTagesgrenzeCents(GuthabenTagesgrenze.MAX_CENTS);
        s.setGuthabenLadengrenzeCents(GuthabenTagesgrenze.MAX_LADEN_CENTS);
        return shops.save(s);
    }

    protected Card karte(Shop s) {
        return guthaben.karteAnlegen(s, "Guthaben", "Guthabenkarte", new KartenDesign(null, null, null, null, null));
    }

    protected static Kasse kasse(Shop s) { return new Kasse(s, "Kasse 1", null, null, false, "GERAET-KASSE1"); }

    protected static Kasse aushilfe(Shop s) { return new Kasse(s, "Aushilfe", null, null, true, "GERAET-HILFE"); }

    /** Inhalt des QR-Codes auf der Guthabenkarte, frisch aus der Datenbank. Geloescht: ein Code, den es nie gab. */
    protected String qr(CustomerCard cc) { return qr(cc.getId()); }

    protected String qr(String customerCardId) {
        return konten.findById(customerCardId).map(k -> QrPayload.fuerGuthaben(k.getZahlCode()))
                .orElse(QrPayload.GUTHABEN + "A".repeat(43));
    }

    /** Die beiden Formen, die jede andere Karte traegt: Kartennummer und Kennungen. */
    protected static List<String> alteFormen(CustomerCard cc) {
        return List.of(QrPayload.KURZ + cc.getId(),
                "{\"cid\":\"" + cc.getCustomer().getId() + "\",\"cardId\":\"" + cc.getCard().getId() + "\"}");
    }

    /** Pfad der Kartenseite. */
    protected String kartenseite(CustomerCard cc) {
        return com.example.stemplekarte.config.KundenLink.GUTHABEN_PFAD
                + konten.findById(cc.getId()).orElseThrow().getSeitenCode();
    }

    /** Das Token steht nur in der Adresse. */
    protected static String token(String url) { return url.substring(url.lastIndexOf('/') + 1); }

    /** Ein Kunde mit diesem Guthaben, auf dem echten Weg: Gutschein kaufen, "Fuer mich". */
    protected CustomerCard kunde(Shop s, long cents) {
        var g = gutscheine.ausstellen(cents, "Kim Muster", key(), kasse(s));
        gutscheine.fuerMich(token(g.url()), "de");
        return karteVon(g.id());
    }

    protected CustomerCard karteVon(String gutscheinId) {
        return customerCards.findById(gutscheinRepo.findById(gutscheinId).orElseThrow().getCustomerCardId()).orElseThrow();
    }

    protected long stand(CustomerCard cc) { return konten.findById(cc.getId()).orElseThrow().getStandCents(); }

    protected GuthabenAntwort aufladen(Shop s, CustomerCard cc, long cents) {
        return guthaben.aufladen(qr(cc), cents, key(), kasse(s));
    }

    protected GuthabenAntwort abbuchen(Shop s, CustomerCard cc, long cents) {
        return guthaben.abbuchen(qr(cc), cents, key(), kasse(s));
    }

    protected List<GuthabenBuchung> buchungenVon(CustomerCard cc) {
        return buchungen.findAll().stream().filter(b -> cc.getId().equals(b.getCustomerCardId())).toList();
    }

    /** Die Invariante: der Stand ist immer die Summe der Buchungen. */
    protected void stimmt(CustomerCard cc, long erwartet) {
        assertThat(stand(cc)).isEqualTo(erwartet);
        assertThat(buchungenVon(cc).stream().mapToLong(GuthabenBuchung::getDeltaCents).sum()).isEqualTo(erwartet);
    }

    /** Kunde mit einer normalen Stempelkarte. */
    protected CustomerCard stempelkunde(Shop s) {
        Card c = cards.save(Card.create(s, "Kaffee", "x", 10, "Kaffee"));
        return customerCards.save(CustomerCard.create(
                customers.save(Customer.create("Stempel", "s-" + UUID.randomUUID() + "@test.de")), c));
    }

    /** Alle Aufgaben starten im selben Moment. Ergebnis je Aufgabe: Wert oder die Ausnahme. */
    protected static List<Object> gleichzeitig(List<? extends Callable<?>> aufgaben) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(aufgaben.size());
        try {
            CyclicBarrier start = new CyclicBarrier(aufgaben.size());
            List<Future<Object>> laufend = new ArrayList<>();
            for (Callable<?> a : aufgaben) {
                laufend.add(pool.submit(() -> {
                    start.await();
                    try {
                        return a.call();
                    } catch (Exception e) {
                        return e;
                    }
                }));
            }
            List<Object> out = new ArrayList<>();
            for (Future<Object> f : laufend) out.add(f.get(30, TimeUnit.SECONDS));
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    protected static long fehler(List<Object> ergebnisse) {
        return ergebnisse.stream().filter(Exception.class::isInstance).count();
    }
}
