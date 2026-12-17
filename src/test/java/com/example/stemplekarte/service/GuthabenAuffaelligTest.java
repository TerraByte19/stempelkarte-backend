package com.example.stemplekarte.service;

import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.GuthabenAuffaellig.Geraet;
import com.example.stemplekarte.service.GuthabenService.Kasse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Was dem Inhaber auffallen soll. Haelt fest: Ruecknahmen, neue Codes und
 * Kartenlinks stehen je Geraet in der Uebersicht und als Kennzeichen an Buchung
 * und Gutschein; die Mail kommt einmal am Tag, nur wenn etwas war, und holt
 * nach, was gestern nicht rausging.
 *
 * Der Lauf nimmt alle Laeden der gemeinsamen Datenbank mit: geprueft wird
 * deshalb immer nur die Mail an den eigenen Laden.
 */
class GuthabenAuffaelligTest extends GuthabenTestBasis {

    @Autowired private GuthabenAuffaellig auffaellig;
    @MockitoBean private EmailService mail;

    private static Kasse an(Shop s, String name) { return new Kasse(s, name, null, null, false, name); }

    private void antwortet(boolean raus) {
        when(mail.sendGuthabenAuffaelligMail(any(), any(), any(), any(), any())).thenReturn(raus);
    }

    private void mails(Shop s, int n) {
        verify(mail, times(n)).sendGuthabenAuffaelligMail(eq(s.getEmail()), any(), any(), any(), any());
    }

    /** Je eine Ruecknahme von Aufladung, Abbuchung und Gutschein, ein neuer Code, ein Kartenlink. */
    private CustomerCard vorgaenge(Shop s) {
        CustomerCard cc = kunde(s, 5000);
        var auf = guthaben.aufladen(qr(cc), 1000, key(), an(s, "Theke"));
        guthaben.storno(qr(cc), auf.letzteBuchung().id(), key(), an(s, "Theke"));
        var ab = guthaben.abbuchen(qr(cc), 300, key(), an(s, "Theke"));
        guthaben.storno(qr(cc), ab.letzteBuchung().id(), key(), an(s, "Theke"));
        gutscheine.stornierenLaden(gutscheine.ausstellen(700, "Kim Muster", key(), an(s, "Theke")).id(), s);
        var g = gutscheine.ausstellen(2000, "Kim Muster", key(), an(s, "Theke"));
        // Neuer Code nur am verkaufenden Geraet: dasselbe Geraet (Zaehlnummer), inzwischen "Bar" genannt.
        gutscheine.fuerMich(token(gutscheine.neuerCode(g.id(), new Kasse(s, "Bar", null, null, false, "Theke")).url()), null);
        guthaben.kartenlink(qr(cc), an(s, "Bar"));
        return cc;
    }

    @Test
    void uebersichtJeGeraet_sechsTageZurueck_undKennzeichenInDenListen() {
        Shop s = laden("Uebersicht");
        karte(s);
        zeit("2028-03-01T10:00:00Z");
        vorgaenge(s);
        zeit("2028-03-07T10:00:00Z");
        var u = guthaben.uebersicht(s);
        assertThat(u.auffaelligAb()).isEqualTo(LocalDate.of(2028, 3, 1));
        assertThat(u.auffaellig()).containsExactly(new Geraet("Bar", 0, 0, 1, 2000, 1, 0, 0, 0),
                new Geraet("Theke", 2, 1300, 0, 0, 0, 0, 0, 0), new Geraet("Dashboard", 1, 700, 0, 0, 0, 0, 0, 0));
        zeit("2028-03-08T10:00:00Z");
        assertThat(guthaben.uebersicht(s).auffaellig()).isEmpty();

        var b = guthaben.buchungen(s, 0).items();
        assertThat(b).filteredOn(z -> z.art().equals("STORNO")).hasSize(2).allSatisfy(z -> {
            assertThat(z.auffaellig()).containsExactly("RUECKNAHME");
            assertThat(z.staffLabel()).isEqualTo("Theke");
        });
        assertThat(b).filteredOn(z -> z.auffaellig().contains("NEUER_CODE")).singleElement().satisfies(z -> {
            assertThat(z.art()).isEqualTo("GUTSCHEIN");
            assertThat(z.deltaCents()).isEqualTo(2000);
            assertThat(z.neuerCodeVon()).isEqualTo("Bar");
        });
        assertThat(b).filteredOn(z -> z.auffaellig().isEmpty()).hasSize(3);
        assertThat(gutscheine.liste(s, 0).items()).extracting(g -> g.betragCents() + " " + g.auffaellig())
                .containsExactlyInAnyOrder("5000 []", "700 [RUECKNAHME]", "2000 [NEUER_CODE]");
    }

    @Test
    void mailFuerGestern_einmalAmTag_nurWennEtwasWar() {
        antwortet(true);
        Shop s = laden("Tagesmail"), still = laden("Nichts los");
        karte(s);
        karte(still);
        zeit("2028-04-03T10:00:00Z");
        kunde(still, 1000);
        vorgaenge(s);
        // Am selben Tag noch nicht, am naechsten Morgen genau einmal.
        auffaellig.lauf(Instant.parse("2028-04-03T20:00:00Z"));
        mails(s, 0);
        for (int i = 0; i < 2; i++) auffaellig.lauf(Instant.parse("2028-04-04T05:10:00Z"));
        verify(mail, times(1)).sendGuthabenAuffaelligMail(s.getEmail(), "Tagesmail", LocalDate.of(2028, 4, 3),
                LocalDate.of(2028, 4, 3), List.of(new Geraet("Bar", 0, 0, 1, 2000, 1, 0, 0, 0),
                        new Geraet("Theke", 2, 1300, 0, 0, 0, 0, 0, 0), new Geraet("Dashboard", 1, 700, 0, 0, 0, 0, 0, 0)));
        mails(still, 0);
        auffaellig.lauf(Instant.parse("2028-04-05T05:10:00Z"));
        mails(s, 1);
        // Kurz vor und kurz nach Mitternacht in Berlin: jeder Vorgang genau einmal.
        CustomerCard cc = kunde(s, 1000);
        zeit("2028-04-05T21:59:00Z");
        guthaben.kartenlink(qr(cc), an(s, "Spaet"));
        zeit("2028-04-05T22:01:00Z");
        guthaben.kartenlink(qr(cc), an(s, "Frueh"));
        auffaellig.lauf(Instant.parse("2028-04-06T05:10:00Z"));
        auffaellig.lauf(Instant.parse("2028-04-07T05:10:00Z"));
        verify(mail).sendGuthabenAuffaelligMail(s.getEmail(), "Tagesmail", LocalDate.of(2028, 4, 5),
                LocalDate.of(2028, 4, 5), List.of(new Geraet("Spaet", 0, 0, 0, 0, 1, 0, 0, 0)));
        verify(mail).sendGuthabenAuffaelligMail(s.getEmail(), "Tagesmail", LocalDate.of(2028, 4, 6),
                LocalDate.of(2028, 4, 6), List.of(new Geraet("Frueh", 0, 0, 0, 0, 1, 0, 0, 0)));
    }

    @Autowired private GuthabenErsatz ersatz;
    @Autowired private TeamService team;
    @Autowired private GuthabenVerlauf verlauf;
    @Autowired private com.example.stemplekarte.repository.StaffTokenRepository staff;

    /** TeamService nimmt die echte Uhr, deshalb laeuft die Mail hier "morgen". */
    @Test
    void alleGeraeteAbgemeldet_inUebersichtUndMail() {
        antwortet(true);
        Shop s = laden("Abgemeldet");
        staff.save(com.example.stemplekarte.model.StaffToken.create(s, "Theke"));
        team.alleAbmelden(s, "Dashboard");
        List<Geraet> erwartet = List.of(new Geraet("Dashboard", 0, 0, 0, 0, 0, 0, 0, 1));
        assertThat(guthaben.uebersicht(s).auffaellig()).isEqualTo(erwartet);
        auffaellig.lauf(Instant.now().plus(java.time.Duration.ofDays(1)));
        verify(mail, times(1)).sendGuthabenAuffaelligMail(eq(s.getEmail()), any(), any(), any(), eq(erwartet));
    }

    /** Auch das eigene Login des Inhabers: war er es nicht selbst, muss er es merken. */
    @Test
    void ersetzteKarte_inUebersichtUndMail_wiederholungZaehltNicht() {
        antwortet(true);
        Shop s = laden("Ersetzt");
        karte(s);
        zeit("2028-06-01T10:00:00Z");
        CustomerCard a = kunde(s, 3000), b = kunde(s, 500);
        String k = key();
        ersatz.ersetzen(s, a.getId(), k);
        ersatz.ersetzen(s, a.getId(), k);
        ersatz.ersetzen(s, b.getId(), key());
        List<Geraet> erwartet = List.of(new Geraet("Dashboard", 0, 0, 0, 0, 0, 2, 3500, 0));
        assertThat(guthaben.uebersicht(s).auffaellig()).isEqualTo(erwartet);
        auffaellig.lauf(Instant.parse("2028-06-02T05:10:00Z"));
        verify(mail).sendGuthabenAuffaelligMail(s.getEmail(), "Ersetzt", LocalDate.of(2028, 6, 1),
                LocalDate.of(2028, 6, 1), erwartet);
    }

    private Shop abschalten(Shop s) {
        s.setGuthabenAktiv(false);
        return shops.save(s);
    }

    /**
     * Den Knopf "Alle Geraete abmelden" und die Adresse der Grenzen hat jeder
     * Laden. Wer Guthaben nie genutzt hat, bekommt darueber keine Mail, im
     * Verlauf steht es trotzdem. Nach dem Abschalten kommt sie weiter, solange
     * noch Geld auf Karten oder in Gutscheinen liegt.
     */
    @Test
    void mailNurWennDerLadenGuthabenNutzt() {
        antwortet(true);
        Shop nie = abschalten(laden("Nie Guthaben")), an = laden("Freigeschaltet");
        Shop rest = laden("Aus, Karte offen"), gutschein = laden("Aus, Gutschein offen");
        karte(rest);
        karte(gutschein);
        kunde(rest, 1000);
        gutscheine.ausstellen(1000, "Kim Muster", key(), an(gutschein, "Theke"));
        rest = abschalten(rest);
        gutschein = abschalten(gutschein);
        for (Shop s : List.of(nie, an, rest, gutschein)) {
            staff.save(com.example.stemplekarte.model.StaffToken.create(s, "Theke"));
            team.alleAbmelden(s, "Dashboard");
            guthaben.tagesgrenzeSetzen(s, null, GuthabenTagesgrenze.MIN_CENTS);
            guthaben.tagesgrenzeSetzen(s, null, 200_000L);
            assertThat(verlauf.seite(s, 0).items()).extracting(z -> z.art())
                    .containsExactlyInAnyOrder("GERAETE_ABGEMELDET", "GRENZE_LADEN", "GRENZE_LADEN");
        }
        auffaellig.lauf(Instant.now().plus(java.time.Duration.ofDays(1)));
        for (Shop s : List.of(nie, an, rest, gutschein)) {
            int erwartet = s == nie ? 0 : 1;
            mails(s, erwartet);
            verify(mail, times(erwartet)).sendGrenzeErhoehtMail(eq(s.getEmail()), any(), eq(true),
                    eq(GuthabenTagesgrenze.MIN_CENTS), eq(200_000L));
        }
        verify(mail, never()).sendTagesgrenzeMail(eq(nie.getEmail()), any(), any(), anyLong(), anyLong());
        verify(mail, never()).sendLadengrenzeMail(eq(nie.getEmail()), any(), anyLong(), anyLong());
    }

    /** Kontingent leer oder Mailserver weg: nichts geht verloren, aber es wird auch nicht gehaemmert. */
    @Test
    void mailNichtAngenommen_kommtAmNaechstenMorgenMit() {
        antwortet(false);
        Shop s = laden("Nachholen");
        karte(s);
        zeit("2028-05-01T10:00:00Z");
        CustomerCard cc = kunde(s, 1000);
        guthaben.kartenlink(qr(cc), an(s, "Theke"));
        auffaellig.lauf(Instant.parse("2028-05-02T05:10:00Z"));
        mails(s, 1);
        when(mail.sendGuthabenAuffaelligMail(any(), any(), any(), any(), any())).thenThrow(new IllegalStateException("weg"));
        auffaellig.lauf(Instant.parse("2028-05-03T05:10:00Z"));
        mails(s, 2);
        org.mockito.Mockito.reset(mail);
        antwortet(true);
        auffaellig.lauf(Instant.parse("2028-05-04T05:10:00Z"));
        auffaellig.lauf(Instant.parse("2028-05-05T05:10:00Z"));
        verify(mail, times(1)).sendGuthabenAuffaelligMail(eq(s.getEmail()), any(), eq(LocalDate.of(2028, 5, 1)), eq(LocalDate.of(2028, 5, 3)),
                eq(List.of(new Geraet("Theke", 0, 0, 0, 0, 1, 0, 0, 0))));
        verify(mail, never()).sendGuthabenAuffaelligMail(eq(s.getEmail()), any(), any(), eq(LocalDate.of(2028, 5, 4)), any());
    }
}
