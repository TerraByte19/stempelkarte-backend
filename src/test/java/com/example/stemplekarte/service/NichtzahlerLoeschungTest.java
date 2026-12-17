package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Gutschein;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopPayment;
import com.example.stemplekarte.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Laeden, die nach dem Gratis-Monat oder einer geplatzten Lastschrift nicht
 * zahlen, gehen drei Monate nach der Sperre. Wichtiger als das Loeschen ist
 * hier, wer NIE geloescht wird - und dass nie einer ohne Mail verschwindet.
 *
 * Laeuft gegen H2 mit echten Transaktionen. Mail, Stripe und Hinweise sind
 * Attrappen.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:nichtzahlertest;DB_CLOSE_DELAY=-1")
@ExtendWith(OutputCaptureExtension.class)
class NichtzahlerLoeschungTest {

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    /** Gesperrt seit 10.12.2026, 14:00 Uhr Berlin: Mail am 4.3., Loeschung am 11.3.2027. */
    private static final Instant SPERRE = um("2026-12-10T14:00");
    private static final LocalDate MAIL_TAG = LocalDate.of(2027, 3, 4);
    private static final LocalDate LOESCH_TAG = LocalDate.of(2027, 3, 11);

    @Autowired private ShopRepository shops;
    @Autowired private ShopPaymentRepository zahlungen;
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;
    @Autowired private CustomerCardRepository customerCards;
    @Autowired private StaffTokenRepository staffTokens;
    @Autowired private com.example.stemplekarte.repository.GutscheinRepository gutscheine;
    @Autowired private LadenLoeschung loeschung;
    @Autowired private LadenLoeschService ladenLoeschService;
    @Autowired private NichtzahlerLoeschung ausgeliefert;
    @Autowired private TransactionTemplate tx;

    private EmailService mail;
    private ZahlungService stripe;
    private BetreiberHinweisService hinweise;
    private Function<Shop, String> schutz;

    private static Instant um(String berlin) {
        return LocalDateTime.parse(berlin).atZone(BERLIN).toInstant();
    }

    /** Der taegliche Lauf, 10:15 Uhr Berlin. */
    private static Instant lauf(LocalDate tag) {
        return tag.atTime(10, 15).atZone(BERLIN).toInstant();
    }

    @BeforeEach
    void aufbau() {
        gutscheine.deleteAll();
        customerCards.deleteAll();
        cards.deleteAll();
        customers.deleteAll();
        zahlungen.deleteAll();
        // Der Start legt einen Demo-Laden mit Personal-Zugang an.
        staffTokens.deleteAll();
        shops.deleteAll();
        mail = mock(EmailService.class);
        when(mail.sendNichtzahlerMail(any(), anyString(), anyString(), anyString(), anyBoolean())).thenReturn(true);
        stripe = mock(ZahlungService.class);
        when(stripe.aboSofortKuendigen(any())).thenReturn(true);
        hinweise = mock(BetreiberHinweisService.class);
        schutz = ladenLoeschService::festerSchutz;
    }

    private NichtzahlerLoeschung dienst(boolean aktiv, int max) {
        NichtzahlerLoeschung d = new NichtzahlerLoeschung(shops, zahlungen, loeschung, stripe, mail, hinweise,
                aktiv, max, true, "https://app.test.invalid/, https://zwei.test.invalid");
        d.tx(tx);
        return d;
    }

    private NichtzahlerLoeschung dienst() { return dienst(true, 3); }

    private Shop neu() {
        return Shop.create(UUID.randomUUID() + "@test.invalid", "hash", "Café Geheim", 3);
    }

    /** Gratis-Monat vorbei, nie gezahlt (kein "bezahlt bis"): gesperrt ist nach 7 Tagen Schonfrist. */
    private String nachGratisMonat() {
        Shop s = neu();
        s.setGratisMonat(true);
        s.setTestBis(SPERRE.minus(Duration.ofDays(Shop.SCHONFRIST_TAGE)));
        return shops.saveAndFlush(s).getId();
    }

    /** Lastschrift geplatzt, Stripe versucht es nicht mehr. */
    private String nachAusfall() {
        Shop s = neu();
        s.setPaidUntil(LocalDate.of(2026, 11, 30));
        s.setStripeAbo("sub_1", "unpaid", "MONAT", SPERRE, false);
        s.setZahlungGesperrtAb(SPERRE, Shop.SPERRE_AUSFALL);
        return shops.saveAndFlush(s).getId();
    }

    private void aendern(String id, Consumer<Shop> was) {
        tx.executeWithoutResult(st -> {
            Shop s = shops.ladeMitSperre(id).orElseThrow();
            was.accept(s);
            shops.save(s);
        });
    }

    private Shop stand(String id) { return shops.findById(id).orElseThrow(); }

    private void keineMail() {
        verify(mail, never()).sendNichtzahlerMail(any(), any(), any(), any(), anyBoolean());
    }

    // ── Grenztage ───────────────────────────────────────────────────────

    @ParameterizedTest
    @CsvSource({
            "2026-12-10T14:00, 2027-03-11",   // drei volle Monate, nicht schon am Morgen des 10.3.
            "2026-12-10T00:00, 2027-03-10",   // Sperre genau um Mitternacht
            "2026-12-10T00:30, 2027-03-11",   // in UTC noch der 9.12.
            "2026-12-10T23:59, 2027-03-11",
            "2026-11-30T12:00, 2027-03-01",   // den 30.2. gibt es nicht
            "2027-11-30T12:00, 2028-03-01",   // Schaltjahr: bis 29.2.
            "2027-01-15T00:00, 2027-04-15",   // ueber die Umstellung auf Sommerzeit
            "2027-08-15T00:00, 2027-11-15"    // und zurueck auf Winterzeit
    })
    void loeschTag_ganzeBerlinerTage(String sperre, String loeschTag) {
        assertThat(NichtzahlerLoeschung.loeschTag(um(sperre))).isEqualTo(LocalDate.parse(loeschTag));
        assertThat(NichtzahlerLoeschung.mailTag(um(sperre))).isEqualTo(LocalDate.parse(loeschTag).minusDays(7));
    }

    @Test
    void gratisMonat_mailEineWocheVorher_dannLoeschung_kundenMit() {
        String id = nachGratisMonat();
        Card karte = cards.save(Card.create(stand(id), "Karte", "x", 10, "Kaffee"));
        Customer kunde = customers.save(Customer.create("Ana", "ana@test.invalid"));
        customerCards.save(CustomerCard.create(kunde, karte));

        assertThat(dienst().lauf(lauf(MAIL_TAG.minusDays(1)), schutz).mails()).isZero();
        keineMail();

        assertThat(dienst().lauf(lauf(MAIL_TAG), schutz).mails()).isEqualTo(1);
        verify(mail).sendNichtzahlerMail(argThat(s -> s.getId().equals(id)), eq("10.12.2026"), eq("11.03.2027"),
                eq("https://app.test.invalid/profil"), eq(true));
        assertThat(stand(id).getNichtzahlerMailAm()).isEqualTo(lauf(MAIL_TAG));

        // Jeden Tag ein Lauf: keine zweite Mail, und vor dem 11.3. ist der Laden da.
        for (LocalDate t = MAIL_TAG.plusDays(1); t.isBefore(LOESCH_TAG); t = t.plusDays(1)) {
            assertThat(dienst().lauf(lauf(t), schutz).geloescht()).isZero();
        }
        verify(mail, times(1)).sendNichtzahlerMail(any(), any(), any(), any(), anyBoolean());

        assertThat(dienst().lauf(lauf(LOESCH_TAG), schutz).geloescht()).isEqualTo(1);
        assertThat(shops.existsById(id)).isFalse();
        assertThat(customers.existsById(kunde.getId())).isFalse();
        verify(hinweise).melden(eq("LOESCHUNG"), eq(id), isNull(), eq("Laden-Daten gelöscht"),
                argThat(t -> !t.contains("Geheim") && t.contains("3 Monate nach der Sperre")));
    }

    @Test
    void ausfall_aboWirdVorherBeendet_zahlungenBleiben() {
        String id = nachAusfall();
        zahlungen.saveAndFlush(zahlungAm(id, SPERRE.minus(Duration.ofDays(40))));
        dienst().lauf(lauf(MAIL_TAG), schutz);
        verify(stripe, never()).aboSofortKuendigen(any());

        assertThat(dienst().lauf(lauf(LOESCH_TAG), schutz).geloescht()).isEqualTo(1);
        verify(stripe).aboSofortKuendigen(argThat(s -> s.getId().equals(id)));
        assertThat(shops.existsById(id)).isFalse();
        // Aufbewahrungspflicht.
        assertThat(zahlungen.count()).isEqualTo(1);
    }

    @Test
    void ausfall_aboLaesstSichNichtBeenden_ladenBleibt() {
        String id = nachAusfall();
        dienst().lauf(lauf(MAIL_TAG), schutz);
        when(stripe.aboSofortKuendigen(any())).thenReturn(false);
        assertThat(dienst().lauf(lauf(LOESCH_TAG), schutz).geloescht()).isZero();
        assertThat(shops.existsById(id)).isTrue();
        verify(hinweise).melden(eq("LOESCHUNG"), eq(id), isNull(), eq("Löschung verschoben, Abo läuft noch"), anyString());
    }

    // ── Schalter ────────────────────────────────────────────────────────

    @Test
    void abWerkAus_keineMail_keineLoeschung_nichtsGeschrieben_jederLadenMitGrundImLog(CapturedOutput log) {
        String a = nachGratisMonat();
        String b = nachAusfall();
        aendern(b, s -> s.setNichtzahlerMail(lauf(LOESCH_TAG.minusDays(7)), SPERRE));
        int vorher = log.getAll().length();

        assertThat(ReflectionTestUtils.getField(ausgeliefert, "aktiv")).isEqualTo(false);
        NichtzahlerLoeschung.Bericht ergebnis = dienst(false, 3).lauf(lauf(LOESCH_TAG), schutz);

        assertThat(ergebnis).isEqualTo(new NichtzahlerLoeschung.Bericht(false, 1, 1, 0, false));
        keineMail();
        verify(stripe, never()).aboSofortKuendigen(any());
        verify(hinweise, never()).melden(any(), any(), any(), any(), any());
        assertThat(shops.count()).isEqualTo(2);
        assertThat(stand(a).getNichtzahlerMailAm()).isNull();
        assertThat(log.getAll().substring(vorher))
                .contains("Trockenlauf: 1 Mail(s) und 1 Loeschung(en) waeren faellig")
                .contains("Trockenlauf: Laden " + a + ": bekaeme Mail, Loeschung am 18.03.2027. "
                        + "Grund: nach dem Gratis-Monat nicht gezahlt, gesperrt seit 10.12.2026")
                .contains("Trockenlauf: Laden " + b + ": wuerde geloescht. "
                        + "Grund: Abbuchung geplatzt oder zurueckgeholt, gesperrt seit 10.12.2026")
                // Weder Name noch Adresse.
                .doesNotContain("Geheim", "@test.invalid");
    }

    /** Vor dem Einschalten muss der Betreiber seine Altlaeden unter "ungeklaert" finden, gesperrt oder nicht. */
    @Test
    void trockenlauf_nenntJedenAltladenMitVereinbartemPreis(CapturedOutput log) {
        String gesperrt = nachGratisMonat();
        aendern(gesperrt, s -> s.setFesterPreisCent(2500));
        String ohneSperre = shops.saveAndFlush(neu()).getId();
        aendern(ohneSperre, s -> s.setFesterPreisCent(3900));
        String pausiert = nachGratisMonat();
        aendern(pausiert, s -> { s.setFesterPreisCent(3900); s.setActive(false); });
        String kostenlos = shops.saveAndFlush(neu()).getId();
        aendern(kostenlos, s -> s.setFesterPreisCent(0));
        int vorher = log.getAll().length();

        // Kurz nach der Sperre, lange bevor jemand faellig waere.
        NichtzahlerLoeschung.Bericht b = dienst(false, 3).lauf(lauf(LocalDate.of(2026, 12, 12)), schutz);

        assertThat(b).isEqualTo(new NichtzahlerLoeschung.Bericht(false, 0, 0, 0, false));
        String neu = log.getAll().substring(vorher);
        assertThat(neu)
                .containsOnlyOnce("Laden " + gesperrt + ": ungeklaert, wird nicht geloescht. "
                        + "Grund: vereinbarter Preis ohne Bezahlt-Datum, gesperrt seit 10.12.2026")
                .containsOnlyOnce("Laden " + ohneSperre + ": ungeklaert, wird nicht geloescht. "
                        + "Grund: vereinbarter Preis ohne Bezahlt-Datum (nicht wegen fehlender Zahlung gesperrt), "
                        + "gesperrt seit - (nicht gesperrt)")
                .containsOnlyOnce("Laden " + pausiert + ": ungeklaert, wird nicht geloescht. "
                        + "Grund: vereinbarter Preis ohne Bezahlt-Datum (vom Admin pausiert), gesperrt seit 10.12.2026")
                .doesNotContain(kostenlos, "Geheim", "@test.invalid");
    }

    // ── Niemals loeschen ────────────────────────────────────────────────

    enum Nie {
        SONDERPREIS_0(s -> s.setFesterPreisCent(0)),
        PAUSIERT(s -> s.setActive(false)),
        ALTLADEN_VEREINBARTER_PREIS(s -> { s.setFesterPreisCent(2500); s.setPaidUntil(null); }),
        BEZAHLT_BIS_HEUTE(s -> s.setPaidUntil(LOESCH_TAG)),
        BEZAHLT_IN_ZUKUNFT(s -> s.setPaidUntil(LOESCH_TAG.plusMonths(6))),
        DEMO(s -> s.setDemo(true)),
        INTERN(s -> s.setAdminOrdner(" Intern ")),
        ABO_AKTIV(s -> s.setStripeAbo("sub_2", "active", "MONAT", SPERRE, false)),
        ABO_STARTET(s -> s.setStripeAbo("sub_2", "trialing", "MONAT", SPERRE, false)),
        ABO_ERSTE_ZAHLUNG_OFFEN(s -> s.setStripeAbo("sub_2", "incomplete", "MONAT", SPERRE, false)),
        KONTO_LOESCHEN_BEANTRAGT(s -> s.loeschungBeantragen(SPERRE.plusSeconds(60))),
        GEKUENDIGT(s -> { s.setTestBis(null); s.setZahlungGesperrtAb(SPERRE, Shop.SPERRE_ENDE); }),
        PREIS_ANGEHOBEN(s -> { s.setTestBis(null); s.setZahlungGesperrtAb(SPERRE, Shop.SPERRE_PREIS); }),
        SPERRE_OHNE_GRUND(s -> { s.setTestBis(null); s.setZahlungGesperrtAb(null); s.setZahlungGesperrtAb(SPERRE); }),
        // Bestandsladen: kein Gratis-Monat, keine Frist, kein Datum. Das leere Datum allein macht nichts.
        NIE_GESPERRT_OHNE_DATUM(s -> { s.setTestBis(null); s.setZahlungGesperrtAb(null); s.setPaidUntil(null); }),
        NICHT_GESPERRT(s -> { s.setTestBis(null); s.setZahlungGesperrtAb(null); });

        final Consumer<Shop> was;
        Nie(Consumer<Shop> was) { this.was = was; }
    }

    /** Weder Mail noch Loeschung, auch nicht, wenn schon eine Mail raus ist und lange nach der Frist. */
    @ParameterizedTest
    @EnumSource(Nie.class)
    void niemals(Nie fall) {
        for (String id : new String[]{nachGratisMonat(), nachAusfall()}) {
            aendern(id, fall.was);
        }
        dienst().lauf(lauf(LOESCH_TAG), schutz);
        keineMail();

        shops.findAll().forEach(s -> aendern(s.getId(), x -> x.setNichtzahlerMail(lauf(LOESCH_TAG.minusDays(7)), SPERRE)));
        NichtzahlerLoeschung.Bericht b = dienst().lauf(lauf(LOESCH_TAG), schutz);
        assertThat(b.geloescht()).isZero();
        assertThat(shops.count()).isEqualTo(2);
        verify(stripe, never()).aboSofortKuendigen(any());
        // Die alte Mail zaehlt nicht mehr: faellt der Schutz spaeter weg, kommt erst eine neue.
        assertThat(shops.findAll()).allMatch(s -> s.getNichtzahlerMailAm() == null);
    }

    @Test
    void geschuetzterLaden_nie() {
        String id = nachGratisMonat();
        LadenLoeschService mitSchutz = new LadenLoeschService(shops, zahlungen, loeschung, mail, hinweise,
                false, 30, 3, " ANDERER , " + id, true, "https://app.test.invalid");
        dienst().lauf(lauf(LOESCH_TAG), mitSchutz::festerSchutz);
        dienst().lauf(lauf(LOESCH_TAG.plusDays(7)), mitSchutz::festerSchutz);
        keineMail();
        assertThat(shops.existsById(id)).isTrue();
    }

    @Test
    void zahlungNachDerSperre_nie() {
        String id = nachGratisMonat();
        zahlungen.saveAndFlush(zahlungAm(id, SPERRE.plusSeconds(1)));
        dienst().lauf(lauf(LOESCH_TAG), schutz);
        keineMail();
    }

    /** Von aussen gleich: Altladen, der bar zahlt, und neuer Laden mit vereinbartem Preis. Beide bleiben. */
    @Test
    void nichtEindeutig_wirdNurGezaehlt(CapturedOutput log) {
        aendern(nachGratisMonat(), s -> s.setFesterPreisCent(2500));
        aendern(nachGratisMonat(), s -> s.setGratisMonat(false));
        assertThat(dienst().lauf(lauf(MAIL_TAG.minusDays(1)), schutz).ungeklaert()).isZero();
        assertThat(dienst(false, 3).lauf(lauf(MAIL_TAG), schutz).ungeklaert()).isEqualTo(2);
        assertThat(dienst().lauf(lauf(LOESCH_TAG.plusYears(1)), schutz))
                .isEqualTo(new NichtzahlerLoeschung.Bericht(true, 0, 0, 2, false));
        keineMail();
        assertThat(log.getAll()).contains("2 Laden/Laeden lange gesperrt, aber nicht eindeutig");
    }

    /** Mit vereinbartem Preis UND Bezahlt-Datum ist klar, dass er hier gezahlt hat und jetzt nicht mehr. */
    @Test
    void vereinbarterPreisMitBezahltDatum_istFaellig() {
        aendern(nachAusfall(), s -> s.setFesterPreisCent(2500));
        assertThat(dienst().lauf(lauf(MAIL_TAG), schutz).mails()).isEqualTo(1);
        assertThat(dienst().lauf(lauf(LOESCH_TAG), schutz).geloescht()).isEqualTo(1);
    }

    /** Verlaengert der Admin den Gratis-Monat, ist die Sperre unterbrochen: die drei Monate zaehlen neu. */
    @Test
    void gratisMonatVerlaengert_sperreBeginntNeu() {
        String id = nachGratisMonat();
        dienst().lauf(lauf(MAIL_TAG), schutz);
        aendern(id, s -> s.setTestBis(um("2027-03-20T12:00")));
        assertThat(dienst().lauf(lauf(LOESCH_TAG), schutz).geloescht()).isZero();
        assertThat(dienst().lauf(lauf(LocalDate.of(2027, 6, 20)), schutz).mails()).isZero();
        assertThat(dienst().lauf(lauf(LocalDate.of(2027, 6, 21)), schutz).mails()).isEqualTo(1);
    }

    /** Ordentlich gekuendigt, lange gesperrt, dann kommt die letzte Lastschrift zurueck: ab da drei Monate. */
    @Test
    void ausfallNachKuendigung_zaehltAbDemAusfall_weitereAusfaelleVerlaengernNicht() {
        Instant ausfall = um("2027-05-10T14:00");
        Shop s = neu();
        s.setPaidUntil(LocalDate.of(2026, 12, 9));
        s.setStripeAbo("sub_1", "canceled", "MONAT", null, false);
        s.setZahlungGesperrtAb(SPERRE, Shop.SPERRE_ENDE);
        s.ausfall(SPERRE, ausfall);
        String id = shops.saveAndFlush(s).getId();
        // Die Sperre selbst ist unveraendert.
        assertThat(stand(id).getZahlungGesperrtAb()).isEqualTo(SPERRE);
        assertThat(TarifPruefung.testVorbei(stand(id), SPERRE)).isTrue();

        assertThat(dienst().lauf(lauf(LocalDate.of(2027, 5, 11)), schutz).mails()).isZero();
        // Die naechste Lastschrift derselben Sperre platzt auch.
        aendern(id, x -> x.ausfall(x.getZahlungsFrist(), um("2027-07-20T09:00")));
        assertThat(stand(id).getAusfallSeit()).isEqualTo(ausfall);

        assertThat(dienst().lauf(lauf(LocalDate.of(2027, 8, 3)), schutz).mails()).isZero();
        assertThat(dienst().lauf(lauf(LocalDate.of(2027, 8, 4)), schutz).mails()).isEqualTo(1);
        verify(mail).sendNichtzahlerMail(any(), eq("10.05.2027"), eq("11.08.2027"), any(), anyBoolean());
        assertThat(dienst().lauf(lauf(LocalDate.of(2027, 8, 10)), schutz).geloescht()).isZero();
        assertThat(dienst().lauf(lauf(LocalDate.of(2027, 8, 11)), schutz).geloescht()).isEqualTo(1);
        assertThat(shops.existsById(id)).isFalse();
    }

    private static ShopPayment zahlungAm(String shopId, Instant am) {
        ShopPayment z = ShopPayment.create(shopId, "in_" + UUID.randomUUID(), new BigDecimal("49.00"), 1,
                null, LocalDate.of(2026, 10, 31), ShopPayment.QUELLE_STRIPE);
        ReflectionTestUtils.setField(z, "createdAt", am);
        return z;
    }

    // ── Nie ohne wirklich verschickte Mail ──────────────────────────────

    @Test
    void mailGehtNichtRaus_keinVermerk_keineLoeschung() {
        String id = nachGratisMonat();
        when(mail.sendNichtzahlerMail(any(), any(), any(), any(), anyBoolean())).thenReturn(false);
        for (int i = 0; i < 30; i++) dienst().lauf(lauf(MAIL_TAG.plusDays(i)), schutz);
        assertThat(stand(id).getNichtzahlerMailAm()).isNull();
        assertThat(shops.existsById(id)).isTrue();
    }

    @Test
    void fristLaengstVorbei_erstMail_dannSiebenTage() {
        String id = nachGratisMonat();
        LocalDate spaet = LOESCH_TAG.plusDays(100);
        dienst().lauf(lauf(spaet), schutz);
        verify(mail).sendNichtzahlerMail(any(), any(), eq("26.06.2027"), any(), anyBoolean());
        assertThat(dienst().lauf(lauf(spaet.plusDays(6)), schutz).geloescht()).isZero();
        assertThat(dienst().lauf(lauf(spaet.plusDays(7)), schutz).geloescht()).isEqualTo(1);
        assertThat(shops.existsById(id)).isFalse();
    }

    @Test
    void mailAelterAlsDreiWochen_zaehltNicht_erstNeueMail() {
        String id = nachGratisMonat();
        dienst().lauf(lauf(MAIL_TAG), schutz);
        // Danach stand der Schalter lange aus.
        LocalDate spaeter = MAIL_TAG.plusDays(NichtzahlerLoeschung.MAIL_GUELTIG_TAGE + 1);
        assertThat(dienst().lauf(lauf(spaeter), schutz).geloescht()).isZero();
        verify(mail, times(2)).sendNichtzahlerMail(any(), any(), any(), any(), anyBoolean());
        assertThat(dienst().lauf(lauf(spaeter.plusDays(7)), schutz).geloescht()).isEqualTo(1);
        assertThat(shops.existsById(id)).isFalse();
    }

    // ── Zahlt zwischendurch: alles von vorn ─────────────────────────────

    @Test
    void zahltNachDerMail_spaeterWiederGesperrt_beginntVonVorn() {
        String id = nachAusfall();
        dienst().lauf(lauf(MAIL_TAG), schutz);
        aendern(id, s -> {
            s.setStripeAbo("sub_1", "active", "MONAT", SPERRE, false);
            s.setZahlungGesperrtAb(null);
            s.setPaidUntil(LocalDate.of(2027, 3, 31));
        });
        assertThat(dienst().lauf(lauf(LOESCH_TAG), schutz).geloescht()).isZero();
        assertThat(stand(id).getNichtzahlerMailAm()).isNull();

        // Im April platzt die naechste Abbuchung, gesperrt ab 10.4.
        Instant neueSperre = um("2027-04-10T09:00");
        aendern(id, s -> {
            s.setStripeAbo("sub_1", "unpaid", "MONAT", SPERRE, false);
            s.setZahlungGesperrtAb(neueSperre, Shop.SPERRE_AUSFALL);
        });
        assertThat(dienst().lauf(lauf(LocalDate.of(2027, 7, 3)), schutz).mails()).isZero();
        assertThat(dienst().lauf(lauf(LocalDate.of(2027, 7, 4)), schutz).mails()).isEqualTo(1);
        assertThat(dienst().lauf(lauf(LocalDate.of(2027, 7, 10)), schutz).geloescht()).isZero();
        assertThat(dienst().lauf(lauf(LocalDate.of(2027, 7, 11)), schutz).geloescht()).isEqualTo(1);
    }

    enum KurzGeschuetzt {
        LOESCHANTRAG(s -> s.loeschungBeantragen(um("2027-03-08T12:00")), Shop::loeschungZuruecknehmen),
        PAUSIERT(s -> s.setActive(false), s -> s.setActive(true)),
        SONDERPREIS_0(s -> s.setFesterPreisCent(0), s -> s.setFesterPreisCent(null)),
        VEREINBARTER_PREIS(s -> s.setFesterPreisCent(2500), s -> s.setFesterPreisCent(null)),
        DEMO(s -> s.setDemo(true), s -> s.setDemo(false)),
        INTERN(s -> s.setAdminOrdner("Intern"), s -> s.setAdminOrdner(null)),
        BEZAHLT(s -> s.setPaidUntil(LocalDate.of(2027, 12, 31)), s -> s.setPaidUntil(LocalDate.of(2026, 11, 30))),
        ABO(s -> s.setStripeAbo("sub_2", "trialing", "MONAT", SPERRE, false),
                s -> s.setStripeAbo("sub_2", "canceled", "MONAT", SPERRE, false));

        final Consumer<Shop> an, aus;
        KurzGeschuetzt(Consumer<Shop> an, Consumer<Shop> aus) { this.an = an; this.aus = aus; }
    }

    /** Der Schutz kommt und geht zwischen zwei Laeufen, kein Lauf sieht ihn: trotzdem erst neue Mail, dann 7 Tage. */
    @ParameterizedTest
    @EnumSource(KurzGeschuetzt.class)
    void schutzKamUndGing_zwischenZweiLaeufen_erstNeueMail(KurzGeschuetzt fall) {
        for (java.util.function.Supplier<String> laden
                : java.util.List.<java.util.function.Supplier<String>>of(this::nachGratisMonat, this::nachAusfall)) {
            String id = laden.get();
            assertThat(dienst().lauf(lauf(MAIL_TAG), schutz).mails()).isEqualTo(1);
            Instant ausfall = stand(id).getAusfallSeit();
            aendern(id, fall.an);
            aendern(id, fall.aus);
            assertThat(stand(id).getAusfallSeit()).isEqualTo(ausfall);

            assertThat(dienst().lauf(lauf(LOESCH_TAG), schutz)).isEqualTo(
                    new NichtzahlerLoeschung.Bericht(true, 1, 0, 0, false));
            assertThat(dienst().lauf(lauf(LOESCH_TAG.plusDays(6)), schutz).geloescht()).isZero();
            assertThat(dienst().lauf(lauf(LOESCH_TAG.plusDays(7)), schutz).geloescht()).isEqualTo(1);
            assertThat(shops.existsById(id)).isFalse();
        }
    }

    /** Ohne Schutz dazwischen bleibt die Mail gueltig: Stripe beendet das offene Abo, der Admin aendert Farben. */
    @Test
    void andereAenderungen_mailBleibtGueltig() {
        String id = nachAusfall();
        dienst().lauf(lauf(MAIL_TAG), schutz);
        aendern(id, s -> {
            s.setStripeAbo("sub_1", "canceled", "MONAT", SPERRE, false);
            s.setActive(true);
            s.setDemo(false);
            s.setAdminOrdner(" ");
            s.setMaxOrte(2);
            s.setPaidUntil(LocalDate.of(2026, 11, 30));
        });
        assertThat(dienst().lauf(lauf(LOESCH_TAG), schutz).geloescht()).isEqualTo(1);
    }

    /** Ausfall waehrend eines Loeschantrags: gemerkt bleibt er auch nach dem Zuruecknehmen. */
    @Test
    void ausfallWaehrendDesLoeschantrags_zaehltDanach() {
        String id = nachGratisMonat();
        Instant ausfall = um("2027-02-01T12:00");
        aendern(id, s -> {
            s.setTestBis(null);
            s.setZahlungGesperrtAb(SPERRE, Shop.SPERRE_ENDE);
            s.loeschungBeantragen(um("2027-01-20T12:00"));
            s.ausfall(s.getZahlungsFrist(), ausfall);
            s.loeschungZuruecknehmen();
        });
        assertThat(stand(id).getZahlungGesperrtAb()).isEqualTo(SPERRE);
        assertThat(NichtzahlerLoeschung.sperreSeit(stand(id), um("2027-03-01T12:00"))).isEqualTo(ausfall);
    }

    /** Auch ohne Lauf dazwischen: die Mail gehoert zur alten Sperre und zaehlt fuer die neue nicht. */
    @Test
    void neueSperre_alteMailZaehltNicht() {
        String id = nachGratisMonat();
        aendern(id, s -> s.setNichtzahlerMail(lauf(LOESCH_TAG.minusDays(7)), SPERRE.minus(Duration.ofDays(1))));
        assertThat(dienst().lauf(lauf(LOESCH_TAG), schutz).geloescht()).isZero();
        verify(mail).sendNichtzahlerMail(any(), any(), any(), any(), anyBoolean());
    }

    @Test
    void zahltWaehrendDerMailversandLaeuft_keinVermerk() {
        String id = nachGratisMonat();
        when(mail.sendNichtzahlerMail(any(), any(), any(), any(), anyBoolean())).thenAnswer(i -> {
            aendern(id, s -> { s.setTestBis(null); s.setPaidUntil(LocalDate.of(2027, 3, 31)); });
            return true;
        });
        assertThat(dienst().lauf(lauf(MAIL_TAG), schutz).mails()).isZero();
        assertThat(stand(id).getNichtzahlerMailAm()).isNull();
        assertThat(stand(id).getPaidUntil()).isEqualTo(LocalDate.of(2027, 3, 31));
    }

    /** Geld kommt zwischen der ersten Pruefung und dem Loeschen herein. */
    @Test
    void zahltInLetzterSekunde_zweitePruefungHaeltAn() {
        String id = nachAusfall();
        dienst().lauf(lauf(MAIL_TAG), schutz);
        when(stripe.aboSofortKuendigen(any())).thenAnswer(i -> {
            aendern(id, s -> { s.setZahlungGesperrtAb(null); s.setPaidUntil(LocalDate.of(2027, 3, 31)); });
            return true;
        });
        assertThat(dienst().lauf(lauf(LOESCH_TAG), schutz).geloescht()).isZero();
        assertThat(shops.existsById(id)).isTrue();
    }

    // ── Notbremse ───────────────────────────────────────────────────────

    @Test
    void notbremse_zuVieleFaellig_nichtsGeloescht() {
        for (int i = 0; i < 3; i++) {
            aendern(nachGratisMonat(), s -> s.setNichtzahlerMail(lauf(LOESCH_TAG.minusDays(7)), SPERRE));
        }
        NichtzahlerLoeschung.Bericht b = dienst(true, 2).lauf(lauf(LOESCH_TAG), schutz);
        assertThat(b.angehalten()).isTrue();
        assertThat(shops.count()).isEqualTo(3);
        verify(hinweise).melden(eq("LOESCHUNG"), isNull(), isNull(), eq("Löschung angehalten (ohne Zahlung)"),
                contains("NICHTZAHLER_LOESCHUNG_MAX_PRO_LAUF"));

        assertThat(dienst(true, 3).lauf(lauf(LOESCH_TAG), schutz).geloescht()).isEqualTo(3);
    }

    /** Rueckstand beim ersten Einschalten: Mails verteilt, laengste Sperre zuerst, Notbremse bleibt still. */
    @Test
    void rueckstand_wirdUeberMehrereTageVerteilt() {
        for (int i = 0; i < 4; i++) nachGratisMonat();
        String laengste = nachAusfall();
        aendern(laengste, s -> s.setZahlungGesperrtAb(SPERRE.minus(Duration.ofDays(30)), Shop.SPERRE_AUSFALL));

        NichtzahlerLoeschung d = dienst(true, 2);
        LocalDate start = LOESCH_TAG.plusDays(50);
        assertThat(d.lauf(lauf(start), schutz).mails()).isEqualTo(2);
        assertThat(stand(laengste).getNichtzahlerMailAm()).isNotNull();
        for (int i = 1; i < 10; i++) {
            assertThat(d.lauf(lauf(start.plusDays(i)), schutz).angehalten()).isFalse();
        }
        assertThat(shops.count()).isZero();
        verify(mail, times(5)).sendNichtzahlerMail(any(), any(), any(), any(), anyBoolean());
    }

    // ── Haengt am vorhandenen Lauf ──────────────────────────────────────

    @Test
    void loeschlaufUm1015_ruftDieNichtzahlerAuf() {
        assertThat(ReflectionTestUtils.getField(ladenLoeschService, "nichtzahler")).isSameAs(ausgeliefert);
        LadenLoeschService lauf = new LadenLoeschService(shops, zahlungen, loeschung, mail, hinweise,
                false, 30, 3, "", true, "https://app.test.invalid");
        NichtzahlerLoeschung n = mock(NichtzahlerLoeschung.class);
        lauf.nichtzahler(n);
        lauf.lauf();
        verify(n).lauf(any(), any());
    }

    /**
     * Ein bezahlter, nicht abgeholter Gutschein genuegt: keine Mail, keine
     * Loeschung, Stripe unberuehrt. Erst wenn kein Geld mehr offen ist, beginnt
     * der normale Weg - mit der Mail, nicht gleich mit dem Loeschen.
     */
    @Test
    void offenesGuthaben_nie_betreiberBekommtHinweis() {
        String id = nachAusfall();
        Card karte = cards.save(Card.createBalance(stand(id), "Guthaben", "x"));
        Gutschein g = gutscheine.save(Gutschein.ausstellen(karte, 2500, null, LocalDate.of(2029, 12, 31), "Kasse", null, null,
                UUID.randomUUID().toString(), SPERRE));
        schutz = ladenLoeschService::automatikSchutz;

        assertThat(dienst().lauf(lauf(MAIL_TAG), schutz).mails()).isZero();
        keineMail();
        assertThat(dienst().lauf(lauf(LOESCH_TAG), schutz).geloescht()).isZero();
        verify(stripe, never()).aboSofortKuendigen(any());
        verify(hinweise).melden(eq("LOESCHUNG"), isNull(), isNull(),
                eq("Löschung nicht möglich: Kunden haben noch Guthaben"), argThat(t -> t.contains(id)));
        assertThat(shops.existsById(id)).isTrue();

        gutscheine.deleteById(g.getId());
        NichtzahlerLoeschung.Bericht b = dienst().lauf(lauf(LOESCH_TAG), schutz);
        assertThat(b.mails()).isEqualTo(1);
        assertThat(b.geloescht()).isZero();
        assertThat(shops.existsById(id)).isTrue();
    }
}
