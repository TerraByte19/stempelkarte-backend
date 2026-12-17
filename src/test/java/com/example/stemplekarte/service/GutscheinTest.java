package com.example.stemplekarte.service;

import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Gutschein;
import com.example.stemplekarte.model.GutscheinStatus;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.GutscheinService.Grund;
import com.example.stemplekarte.service.GutscheinService.Vorbei;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Geschenk-Gutschein. Haelt fest: ansehen aendert nie etwas (WhatsApp laedt
 * Links vorab); jeder Gutschein wird genau einmal zu einer Karte, auch bei
 * gleichzeitigen Versuchen; ersetzte Links sind tot; sperren, verlieren und
 * ablaufen kostet nie Geld; Schluessel stehen weder im Log noch in der
 * Datenbank; kein Laden kommt an Gutscheine eines anderen.
 */
@ExtendWith(OutputCaptureExtension.class)
class GutscheinTest extends GuthabenTestBasis {

    private Shop s;

    private GutscheinService.Ausgestellt verkauft(String laden, long cents) {
        s = laden(laden);
        karte(s);
        return gutscheine.ausstellen(cents, "Kim Muster", key(), kasse(s));
    }

    private Gutschein zeile(String id) { return gutscheinRepo.findById(id).orElseThrow(); }

    private static void vorbei(Runnable r, Grund grund) {
        assertThatThrownBy(r::run).isInstanceOfSatisfying(Vorbei.class, v -> assertThat(v.getGrund()).isEqualTo(grund));
    }

    private static void tot(Runnable r) { assertThatThrownBy(r::run).isInstanceOf(NoSuchElementException.class); }

    @Test
    void fuerMich_machtEineKarteMitDemBetrag() {
        var g = verkauft("Fuer mich", 5000);
        var e = gutscheine.fuerMich(token(g.url()), "tr");
        CustomerCard cc = karteVon(g.id());
        stimmt(cc, 5000);
        assertThat(e.url()).isEqualTo(kartenseite(cc)).startsWith("/g/karte/");
        assertThat(customers.findById(cc.getCustomer().getId()).orElseThrow().getLanguage()).isEqualTo("tr");
        assertThat(zeile(g.id()).getStatus()).isEqualTo(GutscheinStatus.EINGELOEST);
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(5000);
        vorbei(() -> gutscheine.fuerMich(token(g.url()), "de"), Grund.VERWENDET);
        stimmt(cc, 5000);
    }

    @Test
    void verschenken_einloesen_mitNachricht() {
        var g = verkauft("Schenken", 2500);
        var v = gutscheine.verschenken(token(g.url()), " Oma‮ ", "Alles Gute!\r\nDeine \u0000Oma");
        vorbei(() -> gutscheine.fuerMich(token(g.url()), "de"), Grund.VERWENDET);
        vorbei(() -> gutscheine.verschenken(token(g.url()), null, null), Grund.VERWENDET);
        var ansicht = gutscheine.ansehenGeschenk(token(v.geschenkUrl()));
        assertThat(ansicht.grund()).isNull();
        assertThat(ansicht.betragCents()).isEqualTo(2500);
        assertThat(ansicht.vonName()).isEqualTo("Oma");
        assertThat(ansicht.nachricht()).startsWith("Alles Gute!\nDeine").doesNotContain("\u0000");

        gutscheine.einloesen(token(v.geschenkUrl()), null);
        CustomerCard cc = karteVon(g.id());
        stimmt(cc, 2500);
        assertThat(guthaben.ansicht(cc.getId(), 5).orElseThrow().nachrichtVon()).isEqualTo("Oma");
        vorbei(() -> gutscheine.einloesen(token(v.geschenkUrl()), null), Grund.VERWENDET);
        assertThat(gutscheine.ansehenGeschenk(token(v.geschenkUrl())).nachricht()).isNull();
        assertThat(gutscheine.ansehenVerwaltung(token(v.verwaltungsUrl())).status()).isEqualTo(GutscheinStatus.EINGELOEST);
        String verwalten = token(v.verwaltungsUrl());
        vorbei(() -> gutscheine.sperren(verwalten), Grund.VERWENDET);
        vorbei(() -> gutscheine.neuerLink(verwalten), Grund.VERWENDET);
        vorbei(() -> gutscheine.verwaltungFuerMich(verwalten, null), Grund.VERWENDET);
    }

    @Test
    void zuLangerText_verbrauchtDenCodeNicht() {
        var g = verkauft("Lang", 2500);
        assertThatThrownBy(() -> gutscheine.verschenken(token(g.url()), "x".repeat(41), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> gutscheine.verschenken(token(g.url()), null, "x".repeat(301)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(gutscheine.verschenken(token(g.url()), "x".repeat(40), "x".repeat(300)).geschenkUrl()).isNotBlank();
    }

    @Test
    void ansehen_aendertNichts() {
        var g = verkauft("Vorschau", 2500);
        var vorher = jdbc.queryForList("select * from gutscheine where id = ?", g.id());
        for (int i = 0; i < 3; i++) assertThat(gutscheine.ansehenKasse(token(g.url())).grund()).isNull();
        assertThat(jdbc.queryForList("select * from gutscheine where id = ?", g.id())).isEqualTo(vorher);

        var v = gutscheine.verschenken(token(g.url()), "A", "B");
        vorher = jdbc.queryForList("select * from gutscheine where id = ?", g.id());
        long kunden = customers.count();
        for (int i = 0; i < 3; i++) {
            gutscheine.ansehenKasse(token(g.url()));
            gutscheine.ansehenGeschenk(token(v.geschenkUrl()));
            gutscheine.ansehenVerwaltung(token(v.verwaltungsUrl()));
        }
        assertThat(jdbc.queryForList("select * from gutscheine where id = ?", g.id())).isEqualTo(vorher);
        assertThat(customers.count()).isEqualTo(kunden);
    }

    // ── Gleichzeitig ────────────────────────────────────────────────────

    @Test
    void zweiEinloesungenGleichzeitig_eineKarte() throws Exception {
        for (int runde = 0; runde < 5; runde++) {
            var g = verkauft("Wettlauf " + runde, 2500);
            var v = gutscheine.verschenken(token(g.url()), null, null);
            List<Object> e = gleichzeitig(Collections.nCopies(4,
                    () -> gutscheine.einloesen(token(v.geschenkUrl()), null)));
            assertThat(fehler(e)).isEqualTo(3);
            assertThat(e).filteredOn(Exception.class::isInstance).allSatisfy(x ->
                    assertThat(x).isInstanceOfSatisfying(Vorbei.class, w -> assertThat(w.getGrund()).isEqualTo(Grund.VERWENDET)));
            stimmt(karteVon(g.id()), 2500);
            assertThat(guthaben.uebersicht(s).karten()).isEqualTo(1);
            assertThat(guthaben.offenCents(s.getId())).isEqualTo(2500);
        }
    }

    @Test
    void fuerMichUndVerschenkenGleichzeitig_nurEinesGilt() throws Exception {
        for (int runde = 0; runde < 5; runde++) {
            var g = verkauft("Beides " + runde, 2500);
            List<Callable<?>> auf = List.of(() -> gutscheine.fuerMich(token(g.url()), null),
                    () -> gutscheine.verschenken(token(g.url()), null, null));
            assertThat(fehler(gleichzeitig(auf))).isEqualTo(1);
            assertThat(guthaben.offenCents(s.getId())).isEqualTo(2500);
        }
    }

    @Test
    void einloesenUndSperrenGleichzeitig_geldBleibtGenauEinmalDa() throws Exception {
        for (int runde = 0; runde < 5; runde++) {
            var g = verkauft("Sperre " + runde, 2500);
            var v = gutscheine.verschenken(token(g.url()), null, null);
            List<Callable<?>> auf = List.of(() -> gutscheine.einloesen(token(v.geschenkUrl()), null),
                    () -> gutscheine.sperren(token(v.verwaltungsUrl())),
                    () -> gutscheine.verwaltungFuerMich(token(v.verwaltungsUrl()), null));
            assertThat(gleichzeitig(auf)).filteredOn(Exception.class::isInstance)
                    .allSatisfy(x -> assertThat(x).isInstanceOf(Vorbei.class));
            assertThat(guthaben.offenCents(s.getId())).isEqualTo(2500);
            assertThat(guthaben.uebersicht(s).karten()).isEqualTo(1);
        }
    }

    @Test
    void ausstellenDoppelt_einGutschein_derAlteCodeIstTot() throws Exception {
        s = laden("Doppelt");
        karte(s);
        String k = key();
        var eins = gutscheine.ausstellen(2500, "Kim Muster", k, kasse(s));
        var zwei = gutscheine.ausstellen(2500, "Kim Muster", k, kasse(s));
        assertThat(zwei.id()).isEqualTo(eins.id());
        tot(() -> gutscheine.ansehenKasse(token(eins.url())));
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(2500);
        assertThatThrownBy(() -> gutscheine.ausstellen(2501, "Kim Muster", k, kasse(s))).isInstanceOf(ResponseStatusException.class);
        gutscheine.fuerMich(token(zwei.url()), null);
        assertThatThrownBy(() -> gutscheine.ausstellen(2500, "Kim Muster", k, kasse(s))).isInstanceOfSatisfying(
                ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));

        String k2 = key();
        List<Object> e = gleichzeitig(Collections.nCopies(5, () -> gutscheine.ausstellen(1000, "Kim Muster", k2, kasse(s)).id()));
        assertThat(fehler(e)).isZero();
        assertThat(e).containsOnly(e.get(0));
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(3500);
    }

    // ── Neue Codes und Links ────────────────────────────────────────────

    @Test
    void neuerCode_alleAltenLinksSindTot_geldBleibt() {
        var g = verkauft("Neu", 2500);
        var neu = gutscheine.neuerCode(g.id(), kasse(s));
        tot(() -> gutscheine.fuerMich(token(g.url()), null));
        var v = gutscheine.verschenken(token(neu.url()), "Oma", "Hallo");

        // Verschenkt: am Geraet fuer niemanden mehr, er koennte sonst das Geschenk an sich nehmen.
        assertThatThrownBy(() -> gutscheine.neuerCode(g.id(), kasse(s))).isInstanceOf(NurInhaber.class);
        var ersatz = gutscheine.neuerCodeLaden(g.id(), s);
        assertThat(zeile(g.id()).getStatus()).isEqualTo(GutscheinStatus.OFFEN);
        tot(() -> gutscheine.einloesen(token(v.geschenkUrl()), null));
        tot(() -> gutscheine.verwaltungFuerMich(token(v.verwaltungsUrl()), null));
        tot(() -> gutscheine.fuerMich(token(neu.url()), null));
        gutscheine.fuerMich(token(ersatz.url()), null);
        stimmt(karteVon(g.id()), 2500);
        assertThatThrownBy(() -> gutscheine.neuerCodeLaden(g.id(), s)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sperren_toetetNurDenLink_neuerLinkGeht() {
        var g = verkauft("Sperren", 2500);
        var v = gutscheine.verschenken(token(g.url()), null, null);
        String verwalten = token(v.verwaltungsUrl());
        gutscheine.sperren(verwalten);
        assertThat(gutscheine.sperren(verwalten).status()).isEqualTo(GutscheinStatus.GESPERRT);
        vorbei(() -> gutscheine.einloesen(token(v.geschenkUrl()), null), Grund.GESPERRT);
        assertThat(gutscheine.ansehenGeschenk(token(v.geschenkUrl())).grund()).isEqualTo(Grund.GESPERRT);
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(2500);

        var neu = gutscheine.neuerLink(verwalten);
        tot(() -> gutscheine.einloesen(token(v.geschenkUrl()), null));
        gutscheine.einloesen(token(neu.geschenkUrl()), null);
        stimmt(karteVon(g.id()), 2500);
    }

    @Test
    void gesperrt_kaeuferNimmtEsSelbst() {
        var g = verkauft("Selbst", 2500);
        var v = gutscheine.verschenken(token(g.url()), "Oma", "Fuer Lena");
        gutscheine.sperren(token(v.verwaltungsUrl()));
        gutscheine.verwaltungFuerMich(token(v.verwaltungsUrl()), null);
        stimmt(karteVon(g.id()), 2500);
        assertThat(guthaben.ansicht(karteVon(g.id()).getId(), 1).orElseThrow().nachricht()).isNull();
    }

    // ── Stornieren ──────────────────────────────────────────────────────

    private static void nichtStornierbar(Runnable r, GutscheinStatus status) {
        assertThatThrownBy(r::run).isInstanceOfSatisfying(GutscheinService.NichtStornierbar.class,
                e -> assertThat(e.getStatus()).isEqualTo(status));
    }

    @Test
    void stornieren_codeTot_zaehltNichtMehr_zweimalDasselbe() {
        s = laden("Storno");
        karte(s);
        String k = key();
        var g = gutscheine.ausstellen(2500, "Kim Muster", k, kasse(s));
        // Es kommt kein neues Geld dazu: geht auch ohne Schalter.
        s.setGuthabenAktiv(false);
        shops.save(s);
        var st = gutscheine.stornieren(g.id(), kasse(s));
        assertThat(st).isEqualTo(new GutscheinService.Storniert(g.id(), "STORNIERT", 2500));
        assertThat(gutscheine.stornieren(g.id(), kasse(s))).isEqualTo(st);
        assertThat(gutscheine.stornierenLaden(g.id(), s)).isEqualTo(st);

        tot(() -> gutscheine.ansehenKasse(token(g.url())));
        tot(() -> gutscheine.fuerMich(token(g.url()), null));
        tot(() -> gutscheine.verschenken(token(g.url()), null, null));
        Gutschein z = zeile(g.id());
        assertThat(z.getStorniertVon()).isEqualTo("Kasse 1");
        assertThat(z.getStorniertAm()).isNotNull();
        assertThat(z.getKassenHash()).isNull();

        assertThat(guthaben.offenCents(s.getId())).isZero();
        assertThat(guthaben.offenJeLaden()).doesNotContainKey(s.getId());
        assertThat(guthaben.uebersicht(s).gutscheineOffen()).isZero();
        assertThat(gutscheine.liste(s, 0).items()).singleElement().satisfies(x -> {
            assertThat(x.status()).isEqualTo("STORNIERT");
            assertThat(x.storniertVon()).isEqualTo("Kasse 1");
        });
        // Kein Weg zurueck: nicht neu ausstellen, auch nicht ueber den alten Vorgangs-Schluessel.
        assertThatThrownBy(() -> gutscheine.neuerCodeLaden(g.id(), s)).hasMessageContaining("storniert");
        assertThatThrownBy(() -> gutscheine.ausstellen(2500, "Kim Muster", k, kasse(s))).isInstanceOfSatisfying(
                ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThat(guthaben.offenCents(s.getId())).isZero();
    }

    @Test
    void stornieren_nurSolangeNiemandIhnHat() {
        var g = verkauft("Storno spaet", 2500);
        var v = gutscheine.verschenken(token(g.url()), null, null);
        nichtStornierbar(() -> gutscheine.stornieren(g.id(), kasse(s)), GutscheinStatus.VERSCHENKT);
        gutscheine.sperren(token(v.verwaltungsUrl()));
        nichtStornierbar(() -> gutscheine.stornierenLaden(g.id(), s), GutscheinStatus.GESPERRT);
        gutscheine.verwaltungFuerMich(token(v.verwaltungsUrl()), null);
        nichtStornierbar(() -> gutscheine.stornierenLaden(g.id(), s), GutscheinStatus.EINGELOEST);
        stimmt(karteVon(g.id()), 2500);
    }

    @Test
    void stornieren_scanner24Stunden_inhaberImmer() {
        s = laden("Storno Frist");
        karte(s);
        zeit("2026-12-15T10:00:00Z");
        var a = gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s));
        var b = gutscheine.ausstellen(2000, "Kim Muster", key(), kasse(s));
        assertThatThrownBy(() -> gutscheine.stornieren(a.id(), aushilfe(s))).isInstanceOfSatisfying(
                ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(403));
        zeit("2026-12-16T10:00:00Z");
        gutscheine.stornieren(a.id(), kasse(s));
        zeit("2026-12-16T10:00:01Z");
        assertThat(gutscheine.stornieren(a.id(), kasse(s)).status()).isEqualTo("STORNIERT");
        assertThatThrownBy(() -> gutscheine.stornieren(b.id(), kasse(s)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("24 Stunden");
        // Nie abgeholt und laengst abgelaufen: der Inhaber wird ihn trotzdem los.
        zeit("2030-06-01T10:00:00Z");
        gutscheine.stornierenLaden(b.id(), s);
        assertThat(zeile(b.id()).getStorniertVon()).isEqualTo("Dashboard");
        assertThat(guthaben.offenCents(s.getId())).isZero();
    }

    /** Genau einer gewinnt: entweder hat der Kunde sein Geld, oder der Verkauf ist rueckgaengig. */
    @Test
    void stornierenGegenFuerMichUndVerschenken_genauEinerGewinnt() throws Exception {
        for (int runde = 0; runde < 20; runde++) {
            var g = verkauft("Storno Wettlauf " + runde, 2500);
            boolean schenken = runde % 2 == 0;
            List<Callable<?>> auf = List.of(() -> gutscheine.stornieren(g.id(), kasse(s)),
                    () -> schenken ? gutscheine.verschenken(token(g.url()), null, null)
                            : gutscheine.fuerMich(token(g.url()), null));
            List<Object> e = gleichzeitig(auf);
            assertThat(fehler(e)).isEqualTo(1);
            if (e.get(0) instanceof GutscheinService.Storniert) {
                assertThat(e.get(1)).isInstanceOfAny(NoSuchElementException.class, Vorbei.class);
                assertThat(zeile(g.id()).getStatus()).isEqualTo(GutscheinStatus.STORNIERT);
                assertThat(guthaben.offenCents(s.getId())).isZero();
                assertThat(guthaben.uebersicht(s).karten()).isZero();
            } else {
                assertThat(e.get(0)).isInstanceOf(GutscheinService.NichtStornierbar.class);
                assertThat(zeile(g.id()).getStatus())
                        .isEqualTo(schenken ? GutscheinStatus.VERSCHENKT : GutscheinStatus.EINGELOEST);
                assertThat(guthaben.offenCents(s.getId())).isEqualTo(2500);
            }
        }
    }

    /**
     * Hibernate legt zu @Enumerated eine Werteliste an, die spaeter nie
     * waechst (siehe KartenTypSpalte). Diese beiden Spalten haben keine.
     */
    @Test
    void statusUndArt_ohneWertelisteInDerDatenbank() {
        assertThat(jdbc.queryForList("select cc.check_clause from information_schema.check_constraints cc "
                + "join information_schema.constraint_column_usage u "
                + "on u.constraint_schema = cc.constraint_schema and u.constraint_name = cc.constraint_name "
                + "where (lower(u.table_name) = 'gutscheine' and lower(u.column_name) = 'status') "
                + "or (lower(u.table_name) = 'guthaben_buchungen' and lower(u.column_name) = 'art')")).isEmpty();
        assertThat(jdbc.queryForList("select lower(table_name) from information_schema.columns where "
                + "lower(table_name) in ('gutscheine', 'guthaben_buchungen') and lower(column_name) in ('status', 'art') "
                + "and lower(data_type) like 'character varying%'", String.class))
                .containsExactlyInAnyOrder("gutscheine", "guthaben_buchungen");
    }

    // ── Ablauf ──────────────────────────────────────────────────────────

    @Test
    void kassenCodeLaeuftAb_neuerCodeHilft() {
        s = laden("Code alt");
        karte(s);
        Instant start = Instant.parse("2026-12-15T10:00:00Z");
        zeit(start.toString());
        var g = gutscheine.ausstellen(2500, "Kim Muster", key(), kasse(s));
        assertThat(g.codeBis()).isEqualTo(start.plus(GuthabenRegeln.KASSEN_CODE_FRIST));
        zeit(g.codeBis().plus(Duration.ofSeconds(1)).toString());
        vorbei(() -> gutscheine.fuerMich(token(g.url()), null), Grund.ABGELAUFEN);
        vorbei(() -> gutscheine.verschenken(token(g.url()), null, null), Grund.ABGELAUFEN);
        gutscheine.fuerMich(token(gutscheine.neuerCodeLaden(g.id(), s).url()), null);
        stimmt(karteVon(g.id()), 2500);
    }

    @Test
    void gutscheinAbgelaufen_zaehltWeiterAlsOffen_undBehaeltSeineFrist() {
        s = laden("Alt");
        karte(s);
        zeit("2026-12-15T10:00:00Z");
        var g = gutscheine.ausstellen(2500, "Kim Muster", key(), kasse(s));
        var v = gutscheine.verschenken(token(g.url()), null, null);
        var g2 = gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s));
        var v2 = gutscheine.verschenken(token(g2.url()), null, null);
        // Einloesen verlaengert nicht: es gilt die Frist ab Verkauf.
        zeit("2029-06-01T10:00:00Z");
        gutscheine.einloesen(token(v2.geschenkUrl()), null);
        assertThat(guthaben.stand(qr(karteVon(g2.id())), kasse(s)).gueltigBis()).hasToString("2029-12-31");
        zeit("2029-12-31T23:00:00Z");
        vorbei(() -> gutscheine.einloesen(token(v.geschenkUrl()), null), Grund.ABGELAUFEN);
        vorbei(() -> gutscheine.verwaltungFuerMich(token(v.verwaltungsUrl()), null), Grund.ABGELAUFEN);
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(3500);
    }

    // ── Wer darf ────────────────────────────────────────────────────────

    @Test
    void grenzenBeimVerkauf() {
        s = laden("Grenzen");
        assertThatThrownBy(() -> gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s))).hasMessageContaining("Guthabenkarte");
        karte(s);
        for (long falsch : new long[]{-1, 0, 99, 25001, Long.MAX_VALUE}) {
            assertThatThrownBy(() -> gutscheine.ausstellen(falsch, "Kim Muster", key(), kasse(s)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        gutscheine.ausstellen(100, "Kim Muster", key(), kasse(s));
        gutscheine.ausstellen(25000, "Kim Muster", key(), kasse(s));
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(25100);
    }

    @Test
    void schalterAus_bezahlteGutscheineGeltenWeiter() {
        var g = verkauft("Aus", 2500);
        var v = gutscheine.verschenken(token(g.url()), null, null);
        s.setGuthabenAktiv(false);
        s.setTestBis(Instant.now().minus(Duration.ofDays(Shop.SCHONFRIST_TAGE + 1)));
        shops.save(s);
        gutscheine.sperren(token(v.verwaltungsUrl()));
        var neu = gutscheine.neuerLink(token(v.verwaltungsUrl()));
        gutscheine.einloesen(token(neu.geschenkUrl()), null);
        stimmt(karteVon(g.id()), 2500);
    }

    @Test
    void andererLaden_siehtUndAendertNichts() {
        var g = verkauft("Meiner", 2500);
        Shop fremd = laden("Fremd");
        karte(fremd);
        tot(() -> gutscheine.status(g.id(), fremd));
        tot(() -> gutscheine.neuerCode(g.id(), kasse(fremd)));
        tot(() -> gutscheine.neuerCodeLaden(g.id(), fremd));
        tot(() -> gutscheine.stornieren(g.id(), kasse(fremd)));
        tot(() -> gutscheine.stornierenLaden(g.id(), fremd));
        tot(() -> gutscheine.kartenlink(g.id(), fremd));
        assertThat(gutscheine.liste(fremd, 0).items()).isEmpty();
        gutscheine.fuerMich(token(g.url()), null);
        assertThat(gutscheine.status(g.id(), s).status()).isEqualTo("EINGELOEST");
        assertThat(gutscheine.kartenlink(g.id(), s)).endsWith(kartenseite(karteVon(g.id())));
    }

    @Test
    void falscheSchluessel_404() {
        for (String t : new String[]{"", "x", "a".repeat(43), "../../etc", "a".repeat(5000)}) {
            tot(() -> gutscheine.ansehenKasse(t));
            tot(() -> gutscheine.ansehenGeschenk(t));
            tot(() -> gutscheine.ansehenVerwaltung(t));
            tot(() -> gutscheine.einloesen(t, null));
        }
    }

    /** Wer Log oder Datenbank sieht, darf damit kein Geld holen koennen. */
    @Test
    void schluesselStehenWederImLogNochInDerDatenbank(CapturedOutput log) {
        var g = verkauft("Geheim", 2500);
        List<String> tokens = new ArrayList<>(List.of(token(g.url())));
        var neu = gutscheine.neuerCode(g.id(), kasse(s));
        tokens.add(token(neu.url()));
        var v = gutscheine.verschenken(token(neu.url()), "Oma", "Streng privat");
        tokens.add(token(v.geschenkUrl()));
        tokens.add(token(v.verwaltungsUrl()));
        var link = gutscheine.neuerLink(token(v.verwaltungsUrl()));
        tokens.add(token(link.geschenkUrl()));
        String vorher = jdbc.queryForList("select * from gutscheine where id = ?", g.id()).toString();
        gutscheine.einloesen(token(link.geschenkUrl()), null);
        String db = vorher + jdbc.queryForList("select * from gutscheine where id = ?", g.id())
                + jdbc.queryForList("select * from guthaben_buchungen where shop_id = ?", s.getId());
        assertThat(tokens).hasSize(5).doesNotHaveDuplicates().allSatisfy(t -> {
            assertThat(t).hasSizeGreaterThanOrEqualTo(43);
            assertThat(db).doesNotContain(t);
            assertThat(log.getAll()).doesNotContain(t);
        });
        assertThat(log.getAll()).contains("[GUTSCHEIN] eingeloest id=" + g.id()).doesNotContain("Streng privat");
    }
}
