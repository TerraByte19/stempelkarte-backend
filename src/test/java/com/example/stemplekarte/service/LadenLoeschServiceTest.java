package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopPaymentRepository;
import com.example.stemplekarte.repository.ShopRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Loeschung 30 Tage nach Vertragsende: Trockenlauf, Mail vorher, Loeschung
 * danach, und alle Sicherungen.
 */
class LadenLoeschServiceTest {

    /** Vertragsende: 01.02.2027, 0 Uhr Berlin. */
    private static final Instant ENDE = Instant.parse("2027-01-31T23:00:00Z");
    private static final LocalDate BEZAHLT_BIS = LocalDate.of(2027, 1, 31);
    /** Tag 23 nach dem Ende: Mail faellig (Loeschung an Tag 30). */
    private static final Instant MAIL_TAG = ENDE.plus(Duration.ofDays(23)).plus(Duration.ofHours(11));
    private static final Instant LOESCH_TAG = ENDE.plus(Duration.ofDays(30)).plus(Duration.ofHours(11));

    private ShopRepository shops;
    private ShopPaymentRepository zahlungen;
    private LadenLoeschung loeschung;
    private EmailService mail;
    private BetreiberHinweisService hinweise;
    private List<Shop> liste;

    @BeforeEach
    void aufbau() {
        shops = mock(ShopRepository.class);
        zahlungen = mock(ShopPaymentRepository.class);
        loeschung = mock(LadenLoeschung.class);
        mail = mock(EmailService.class);
        hinweise = mock(BetreiberHinweisService.class);
        liste = new ArrayList<>();
        when(shops.findByStripeStatusIn(any())).thenReturn(liste);
        when(shops.save(any())).thenAnswer(i -> i.getArgument(0));
        when(shops.ladeMitSperre(anyString())).thenAnswer(i -> liste.stream()
                .filter(s -> s.getId().equals(i.getArgument(0))).findFirst());
        when(mail.sendLoeschHinweisMail(any(), anyString(), anyString(), anyInt(), anyString(), anyString(), anyBoolean()))
                .thenReturn(true);
        // Wie die Datenbank: Vermerk nur, wenn das Vertragsende noch stimmt.
        when(shops.loeschMailVermerken(anyString(), any(), any())).thenAnswer(i -> {
            Shop s = liste.stream().filter(x -> x.getId().equals(i.getArgument(0))).findFirst().orElse(null);
            if (s == null || s.getLoeschMailAm() != null || !i.getArgument(1).equals(s.getVertragEndeAm())) return 0;
            s.setLoeschMailAm(i.getArgument(2));
            return 1;
        });
        when(loeschung.kundenkarten(any())).thenReturn(42);
        when(loeschung.loesche(any(Shop.class))).thenAnswer(i -> {
            Shop s = i.getArgument(0);
            return new LadenLoeschung.Ergebnis(s.getId(), s.getName(), 1, 42, 40, 300, List.of());
        });
    }

    private LadenLoeschService dienst(boolean aktiv) {
        return dienst(aktiv, 3, "");
    }

    private LadenLoeschService dienst(boolean aktiv, int max, String geschuetzt) {
        return new LadenLoeschService(shops, zahlungen, loeschung, mail, hinweise, aktiv, 30, max, geschuetzt,
                false, "https://app.test.invalid/, https://zwei.test.invalid");
    }

    /** Laden mit gekuendigtem Abo, bezahlt bis 31.01.2027. */
    private Shop gekuendigt() {
        Shop s = Shop.create("l-" + liste.size() + "@test.invalid", "hash", "Laden", 3);
        s.setPaidUntil(BEZAHLT_BIS);
        s.setStripeAbo("sub_" + liste.size(), "canceled", "MONAT", ENDE, false);
        s.setZahlungGesperrtAb(ENDE, Shop.SPERRE_ENDE);
        liste.add(s);
        return s;
    }

    // ── Trockenlauf ─────────────────────────────────────────────────────

    @Test
    void trockenlauf_loggtNur_keineMail_keineLoeschung() {
        Shop s = gekuendigt();
        LadenLoeschService d = dienst(false);

        LadenLoeschService.Bericht vorMail = d.lauf(ENDE.plus(Duration.ofDays(10)));
        assertThat(vorMail.wuerdeMail()).isEmpty();
        assertThat(vorMail.wuerdeLoeschen()).isEmpty();

        LadenLoeschService.Bericht b = d.lauf(LOESCH_TAG);
        assertThat(b.aktiv()).isFalse();
        // Ohne Mail wird nie geloescht: nur unter "wuerde Mail".
        assertThat(b.wuerdeMail()).containsExactly(s.getId());
        assertThat(b.wuerdeLoeschen()).isEmpty();
        assertThat(b.geloescht()).isEmpty();
        verify(mail, never()).sendLoeschHinweisMail(any(), any(), any(), anyInt(), any(), any(), anyBoolean());
        verify(loeschung, never()).loesche(any(Shop.class));
        verify(loeschung, never()).loesche(anyString());
        assertThat(s.getLoeschMailAm()).isNull();
        verify(shops, never()).save(any());
        verify(shops, never()).loeschMailVermerken(anyString(), any(), any());

        // Mit Vermerk (aus einer frueheren aktiven Zeit): dann "wuerde loeschen".
        s.setLoeschMailAm(MAIL_TAG);
        LadenLoeschService.Bericht mitMail = d.lauf(LOESCH_TAG);
        assertThat(mitMail.wuerdeMail()).isEmpty();
        assertThat(mitMail.wuerdeLoeschen()).containsExactly(s.getId());
        verify(loeschung, never()).loesche(any(Shop.class));
    }

    @Test
    void trockenlauf_altesVertragsende_wirdNichtGeschrieben() {
        Shop s = gekuendigt();
        // Stand aus der Datenbank von vor dem Feld: Vertragsende noch leer.
        org.springframework.test.util.ReflectionTestUtils.setField(s, "vertragEndeAm", null);
        dienst(false).lauf(LOESCH_TAG);
        verify(shops, never()).save(any());
        verify(shops, never()).ladeMitSperre(anyString());
    }

    // ── Wettlauf mit Stripe: nie einen veralteten Stand speichern ──────

    @Test
    void abgleich_speichertDenFrischenStand_nieDenGelesenen() {
        Shop alt = gekuendigt();
        org.springframework.test.util.ReflectionTestUtils.setField(alt, "vertragEndeAm", null);
        // Inzwischen kam ein neues Abo: der frische Stand laeuft wieder.
        Shop frisch = Shop.create("frisch@test.invalid", "hash", "Laden", 3);
        org.springframework.test.util.ReflectionTestUtils.setField(frisch, "id", alt.getId());
        frisch.setStripeAbo("sub_neu", "active", "MONAT", ENDE.plus(Duration.ofDays(30)), false);
        when(shops.ladeMitSperre(alt.getId())).thenReturn(Optional.of(frisch));

        LadenLoeschService.Bericht b = dienst(true).lauf(LOESCH_TAG);
        verify(shops, never()).save(alt);
        assertThat(b.mails()).isEmpty();
        verify(mail, never()).sendLoeschHinweisMail(any(), any(), any(), anyInt(), any(), any(), anyBoolean());
        verify(loeschung, never()).loesche(any(Shop.class));
    }

    @Test
    void neuesAboVorDerMail_keineMail() {
        Shop alt = gekuendigt();
        Shop frisch = Shop.create("frisch@test.invalid", "hash", "Laden", 3);
        org.springframework.test.util.ReflectionTestUtils.setField(frisch, "id", alt.getId());
        frisch.setStripeAbo("sub_neu", "active", "MONAT", ENDE.plus(Duration.ofDays(30)), false);
        when(shops.ladeMitSperre(alt.getId())).thenReturn(Optional.of(frisch));
        assertThat(dienst(true).lauf(MAIL_TAG).mails()).isEmpty();
        verify(mail, never()).sendLoeschHinweisMail(any(), any(), any(), anyInt(), any(), any(), anyBoolean());
        verify(shops, never()).save(any());
    }

    // ── Aktiv: erst Mail, dann loeschen ────────────────────────────────

    @Test
    void aktiv_mailAmTag23_loeschungAmTag30_hinweisOhneName() {
        Shop s = gekuendigt();
        LadenLoeschService d = dienst(true);

        assertThat(d.lauf(MAIL_TAG.minus(Duration.ofDays(1))).mails()).isEmpty();

        LadenLoeschService.Bericht b = d.lauf(MAIL_TAG);
        assertThat(b.mails()).containsExactly(s.getId());
        verify(mail).sendLoeschHinweisMail(eq(s), eq("01.02.2027"), eq("03.03.2027"), eq(30),
                eq("https://app.test.invalid/dashboard"), eq("https://app.test.invalid/profil"), eq(false));
        assertThat(s.getLoeschMailAm()).isEqualTo(MAIL_TAG);

        // Kein zweites Mal, und vor Tag 30 keine Loeschung.
        assertThat(d.lauf(MAIL_TAG.plus(Duration.ofDays(3))).mails()).isEmpty();
        verify(loeschung, never()).loesche(any(Shop.class));

        LadenLoeschService.Bericht weg = d.lauf(LOESCH_TAG);
        assertThat(weg.geloescht()).containsExactly(s.getId());
        verify(loeschung).loesche(s);
        verify(loeschung).bilderLoeschen(any());
        verify(hinweise).melden(eq("LOESCHUNG"), eq(s.getId()), isNull(), anyString(), anyString());
    }

    @Test
    void ersteEinschaltung_fristLaengstVorbei_erstMail_dannSiebenTageWarten() {
        Shop s = gekuendigt();
        LadenLoeschService d = dienst(true);
        Instant spaet = ENDE.plus(Duration.ofDays(90));

        assertThat(d.lauf(spaet).geloescht()).isEmpty();
        verify(mail).sendLoeschHinweisMail(eq(s), anyString(), eq("09.05.2027"), anyInt(), anyString(), anyString(), anyBoolean());
        assertThat(d.lauf(spaet.plus(Duration.ofDays(6))).geloescht()).isEmpty();
        assertThat(d.lauf(spaet.plus(Duration.ofDays(7))).geloescht()).containsExactly(s.getId());
    }

    @Test
    void mailNichtRaus_keinVermerk_keineLoeschung() {
        Shop s = gekuendigt();
        when(mail.sendLoeschHinweisMail(any(), anyString(), anyString(), anyInt(), anyString(), anyString(), anyBoolean()))
                .thenReturn(false);
        LadenLoeschService d = dienst(true);
        d.lauf(LOESCH_TAG);
        d.lauf(LOESCH_TAG.plus(Duration.ofDays(20)));
        assertThat(s.getLoeschMailAm()).isNull();
        verify(loeschung, never()).loesche(any(Shop.class));
    }

    // ── Sicherungen ────────────────────────────────────────────────────

    private void nieGeloescht(Shop s, LadenLoeschService d) {
        s.setLoeschMailAm(MAIL_TAG);
        LadenLoeschService.Bericht b = d.lauf(LOESCH_TAG.plus(Duration.ofDays(60)));
        assertThat(b.geloescht()).isEmpty();
        verify(loeschung, never()).loesche(any(Shop.class));
    }

    @Test
    void demoLaden_nie() {
        Shop s = gekuendigt();
        s.setDemo(true);
        nieGeloescht(s, dienst(true));
    }

    @Test
    void geschuetzterLaden_nie() {
        Shop s = gekuendigt();
        nieGeloescht(s, dienst(true, 3, " ANDERER , " + s.getId()));
    }

    @Test
    void ordnerIntern_nie() {
        Shop s = gekuendigt();
        s.setAdminOrdner(" Intern ");
        nieGeloescht(s, dienst(true));
    }

    /** Kunden haben dort noch Guthaben: nie automatisch, der Betreiber erfaehrt es einmal je Lauf. */
    @Test
    void offenesGuthaben_nie_keineMail_einHinweis() {
        Shop s = gekuendigt(), zwei = gekuendigt();
        GuthabenService guthaben = mock(GuthabenService.class);
        when(guthaben.offenCents(anyString())).thenReturn(1350L);
        LadenLoeschService d = dienst(true);
        d.guthaben(guthaben);

        assertThat(d.lauf(MAIL_TAG).mails()).isEmpty();
        verify(hinweise, never()).melden(anyString(), any(), any(), anyString(), anyString());
        nieGeloescht(s, d);
        verify(hinweise).melden(eq("LOESCHUNG"), isNull(), isNull(),
                eq("Löschung nicht möglich: Kunden haben noch Guthaben"),
                org.mockito.ArgumentMatchers.argThat(t -> t.contains(s.getId()) && t.contains(zwei.getId())));

        // Alles ausgegeben: ab jetzt wie jeder andere.
        when(guthaben.offenCents(anyString())).thenReturn(0L);
        zwei.setLoeschMailAm(MAIL_TAG);
        assertThat(d.lauf(LOESCH_TAG.plus(Duration.ofDays(60))).geloescht()).contains(s.getId());
    }

    /** Gilt fuer alle automatischen Dienste; von Hand fragt stattdessen der Dialog nach dem Betrag. */
    @Test
    void automatikSchutz_kenntGuthaben_festerSchutzNicht() {
        Shop normal = Shop.create("n@test.invalid", "hash", "Normal", 3);
        GuthabenService guthaben = mock(GuthabenService.class);
        LadenLoeschService d = dienst(true);
        d.guthaben(guthaben);
        assertThat(d.automatikSchutz(normal)).isNull();
        when(guthaben.offenCents(normal.getId())).thenReturn(1L);
        assertThat(d.automatikSchutz(normal)).isEqualTo("offenes Guthaben 0,01 €");
        assertThat(d.festerSchutz(normal)).isNull();
    }

    /**
     * Die festen Sicherungen gelten auch fuer "Konto loeschen"
     * (LoeschAufraeumer, KontoController): Demo, LOESCHUNG_GESCHUETZT,
     * Ordner "Intern". Der Stand des Abos zaehlt dort nicht.
     */
    @Test
    void festerSchutz_demoGeschuetztIntern_sonstNull() {
        LadenLoeschService d = dienst(true, 3, "SHOP-SCHUTZ1");
        Shop normal = Shop.create("n@test.invalid", "hash", "Normal", 3);
        normal.setStripeAbo("sub_n", "active", "MONAT", ENDE, false);
        assertThat(d.festerSchutz(normal)).isNull();

        Shop demo = Shop.create("d@test.invalid", "hash", "Demo", 3);
        demo.setDemo(true);
        assertThat(d.festerSchutz(demo)).isEqualTo("Demo-Laden");

        Shop intern = Shop.create("i@test.invalid", "hash", "Intern", 3);
        intern.setAdminOrdner(" intern ");
        assertThat(d.festerSchutz(intern)).isEqualTo("Ordner Intern");

        Shop geschuetzt = Shop.create("g@test.invalid", "hash", "Schutz", 3);
        org.springframework.test.util.ReflectionTestUtils.setField(geschuetzt, "id", "SHOP-SCHUTZ1");
        assertThat(d.festerSchutz(geschuetzt)).startsWith("geschuetzt");
        assertThat(d.getMaxProLauf()).isEqualTo(3);
    }

    @Test
    void sonderpreisNull_nie() {
        Shop s = gekuendigt();
        s.setFesterPreisCent(0);
        nieGeloescht(s, dienst(true));
    }

    @Test
    void bezahlterZeitraumNachDemEnde_nie() {
        Shop s = gekuendigt();
        s.setPaidUntil(LocalDate.of(2027, 6, 30));
        nieGeloescht(s, dienst(true));
    }

    @Test
    void zahlungNachVertragsende_nie() {
        Shop s = gekuendigt();
        when(zahlungen.existsByShopIdAndCreatedAtAfter(s.getId(), ENDE)).thenReturn(true);
        nieGeloescht(s, dienst(true));
    }

    @Test
    void laufendesAbo_ausfall_gratismonat_ergebenKeinVertragsende_nie() {
        Shop laeuft = gekuendigt();
        laeuft.setStripeAbo("sub_neu", "active", "MONAT", ENDE.plus(Duration.ofDays(30)), false);
        Shop ausfall = gekuendigt();
        ausfall.setZahlungGesperrtAb(ENDE, Shop.SPERRE_AUSFALL);
        Shop test = gekuendigt();
        test.setTestBis(ENDE.minus(Duration.ofDays(10)));
        LadenLoeschService d = dienst(true);
        for (Shop s : liste) s.setLoeschMailAm(MAIL_TAG);
        assertThat(d.lauf(LOESCH_TAG.plus(Duration.ofDays(60))).geloescht()).isEmpty();
        verify(loeschung, never()).loesche(any(Shop.class));
        assertThat(laeuft.getVertragEndeAm()).isNull();
        assertThat(ausfall.getVertragEndeAm()).isNull();
        assertThat(test.getVertragEndeAm()).isNull();
    }

    @Test
    void schutz_greiftAuchWennVertragsendeGesetztIst() {
        // Doppelte Sicherung: selbst mit Vertragsende kein Loeschen bei laufendem Abo.
        Shop s = gekuendigt();
        LadenLoeschService d = dienst(true);
        assertThat(d.schutzGrund(s, LOESCH_TAG)).isNull();
        s.setDemo(true);
        assertThat(d.schutzGrund(s, LOESCH_TAG)).isEqualTo("Demo-Laden");
    }

    @Test
    void zahltWiederKurzVorDemLoeschen_zweitePruefungMitSperreHaeltAn() {
        Shop s = gekuendigt();
        s.setLoeschMailAm(MAIL_TAG);
        LadenLoeschService d = dienst(true);
        // Zwischen Auswahl und Sperre kommt ein neues Abo herein.
        when(shops.ladeMitSperre(s.getId())).thenAnswer(i -> {
            s.setStripeAbo("sub_neu", "active", "MONAT", ENDE.plus(Duration.ofDays(60)), false);
            return Optional.of(s);
        });
        assertThat(d.lauf(LOESCH_TAG).geloescht()).isEmpty();
        verify(loeschung, never()).loesche(any(Shop.class));
    }

    @Test
    void notbremse_zuVieleFaellig_nichtsGeloescht_hinweisAnBetreiber() {
        for (int i = 0; i < 3; i++) gekuendigt().setLoeschMailAm(MAIL_TAG);
        LadenLoeschService d = dienst(true, 2, "");
        LadenLoeschService.Bericht b = d.lauf(LOESCH_TAG);
        assertThat(b.angehalten()).isTrue();
        assertThat(b.geloescht()).isEmpty();
        verify(loeschung, never()).loesche(any(Shop.class));
        verify(hinweise).melden(eq("LOESCHUNG"), isNull(), isNull(), eq("Löschung angehalten"), anyString());
    }

    @Test
    void fristZuKlein_wirdAufMindestwertGesetzt() {
        LadenLoeschService d = new LadenLoeschService(shops, zahlungen, loeschung, mail, hinweise, true, 0, 3, "",
                false, "https://app.test.invalid");
        assertThat(d.getFristTage()).isEqualTo(LadenLoeschService.FRIST_MIN_TAGE);
    }
}
