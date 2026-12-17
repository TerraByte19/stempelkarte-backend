package com.example.stemplekarte.service;

import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.GuthabenService.Kasse;
import com.example.stemplekarte.service.GuthabenTagesgrenze.Erreicht;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Wie viel Guthaben ein Geraet am Berliner Tag verkauft. Haelt fest:
 * Aufladungen und Gutscheine zaehlen zusammen, am selben Tag Zurueckgenommenes
 * nicht; abbuchen geht immer; umbenennen, ein neuer Schluessel oder loeschen und
 * neu anlegen setzen nichts zurueck; auch gleichzeitig kommt niemand darueber;
 * und der Inhaber bekommt hoechstens eine Mail je Geraet und Tag. Dasselbe
 * gilt fuer alle Geraete zusammen mit der Grenze des Ladens. In jeder
 * Reihenfolge aus Verkaufen, Verschenken, Aufladen und Zuruecknehmen kommt nie
 * mehr neues Geld in Umlauf, als die Grenze erlaubt. Erhoeht jemand eine
 * Grenze, erfaehrt es der Inhaber.
 */
class GuthabenTagesgrenzeTest extends GuthabenTestBasis {

    @Autowired private MockMvc mvc;
    @Autowired private StaffTokenRepository staff;
    @Autowired private JwtService jwt;
    @MockitoBean private EmailService mail;

    private Shop laden(String name, long grenze) {
        Shop s = laden(name);
        s.setGuthabenTagesgrenzeCents(grenze);
        s = shops.save(s);
        karte(s);
        return s;
    }

    private StaffToken geraet(Shop s, String name) { return staff.save(StaffToken.create(s, name, StaffToken.ROLLE_MITARBEITER)); }

    private static Kasse an(Shop s, StaffToken t) {
        return new Kasse(s, t.getLabel(), null, null, false, t.getZaehlNummer());
    }

    /** Karte mit diesem Stand, an einer anderen Kasse verkauft. */
    private CustomerCard kundin(Shop s, long cents) {
        var g = gutscheine.ausstellen(cents, "Kim Muster", key(), an(s, geraet(s, "Nebenan")));
        gutscheine.fuerMich(token(g.url()), "de");
        return karteVon(g.id());
    }


    private static void zu(Callable<?> r, long rest) {
        assertThatThrownBy(r::call).isInstanceOfSatisfying(Erreicht.class, e -> assertThat(e.getRestCents()).isEqualTo(rest));
    }

    @Test
    void standard500Euro() {
        Shop s = shops.save(Shop.create("std-" + key() + "@test.invalid", "hash", "Standard", 3));
        assertThat(guthaben.uebersicht(s).tagesgrenzeCents()).isEqualTo(50_000);
        assertThat(guthaben.uebersicht(s).tagesgrenzeLadenCents()).isEqualTo(150_000);
    }

    private Shop ladenGrenze(String name, long grenze) {
        Shop s = laden(name);
        s.setGuthabenLadengrenzeCents(grenze);
        s = shops.save(s);
        karte(s);
        return s;
    }

    private static void ladenZu(Callable<?> r, long rest) {
        assertThatThrownBy(r::call).isInstanceOfSatisfying(Erreicht.class, e -> {
            assertThat(e.getCode()).isEqualTo("TAGESGRENZE_LADEN");
            assertThat(e.getRestCents()).isEqualTo(rest);
        });
    }

    /** Viele Geraete nebeneinander helfen nicht mehr. */
    @Test
    void grenzeDesLadens_alleGeraeteZusammen_eineMailAmTag() {
        Shop s = ladenGrenze("Viele Geraete", 10_000);
        zeit("2027-03-01T10:00:00Z");
        for (int i = 0; i < 4; i++) gutscheine.ausstellen(2500, "Kim Muster", key(), an(s, geraet(s, "Geraet " + i)));
        Kasse neu = an(s, geraet(s, "Noch eins"));
        assertThat(guthaben.info(neu).tagesRestCents()).isZero();
        ladenZu(() -> gutscheine.ausstellen(100, "Kim Muster", key(), neu), 0);
        ladenZu(() -> gutscheine.ausstellen(100, "Kim Muster", key(), an(s, geraet(s, "Und noch eins"))), 0);
        assertThat(guthaben.uebersicht(s).verkauftHeuteCents()).isEqualTo(10_000);
        verify(mail, times(1)).sendLadengrenzeMail(eq(s.getEmail()), eq("Viele Geraete"), eq(10_000L), eq(10_000L));
        verify(mail, never()).sendTagesgrenzeMail(any(), any(), any(), anyLong(), anyLong());
        zeit("2027-03-02T10:00:00Z");
        gutscheine.ausstellen(10_000, "Kim Muster", key(), neu);
        verify(mail, times(2)).sendLadengrenzeMail(any(), any(), anyLong(), anyLong());
    }

    @Test
    void gleichzeitigAnVielenGeraeten_kommtDerLadenNichtDarueber() throws Exception {
        for (int runde = 0; runde < 4; runde++) {
            Shop s = ladenGrenze("Laden gleichzeitig", 5_000);
            List<Callable<?>> auf = new ArrayList<>();
            for (int i = 0; i < 9; i++) {
                Kasse k = an(s, geraet(s, "Geraet " + i));
                auf.add(() -> gutscheine.ausstellen(1000, "Kim Muster", key(), k));
            }
            List<Object> e = gleichzeitig(auf);
            assertThat(fehler(e)).isEqualTo(4);
            e.stream().filter(Exception.class::isInstance).forEach(x -> assertThat(x).isInstanceOf(Erreicht.class));
            assertThat(guthaben.offenCents(s.getId())).isEqualTo(5_000);
        }
    }

    /**
     * Zufaellige Vorgaenge, je Durchlauf einmal mit der Grenze des Ladens und
     * einmal mit der eines Geraets. Gerechnet wird mit dem Geld selbst (auf
     * Karten, in Gutscheinen, schon abgebucht) und nicht mit dem, was die
     * Grenze zaehlt: ein Storno darf nur freigeben, was wirklich weg ist.
     */
    @Test
    void jedeReihenfolge_nieMehrNeuesGeldAlsErlaubt() {
        for (int lauf = 0; lauf < 6; lauf++) {
            boolean jeLaden = lauf % 2 == 0;
            long grenze = 30_000;
            Shop s = jeLaden ? ladenGrenze("Zufall", grenze) : laden("Zufall", grenze);
            List<Kasse> kassen = jeLaden ? List.of(an(s, geraet(s, "A")), an(s, geraet(s, "B"))) : List.of(an(s, geraet(s, "A")));
            java.util.Random z = new java.util.Random(4711 + lauf);
            List<String> codes = new ArrayList<>(), geschenke = new ArrayList<>(), gutscheinIds = new ArrayList<>();
            int abgelehnt = 0, zurueck = 0;
            for (int i = 0; i < 250; i++) {
                Kasse k = kassen.get(z.nextInt(kassen.size()));
                var karten = konten.findAll().stream().filter(x -> x.getShopId().equals(s.getId()))
                        .sorted(java.util.Comparator.comparing(x -> x.getCustomerCardId())).toList();
                String qr = karten.isEmpty() ? null : qr(karten.get(z.nextInt(karten.size())).getCustomerCardId());
                long betrag = 100 + z.nextInt(6000);
                try {
                    switch (z.nextInt(9)) {
                        case 0, 1 -> {
                            var g = gutscheine.ausstellen(betrag, "Kim Muster", key(), k);
                            gutscheinIds.add(g.id());
                            codes.add(g.url());
                        }
                        case 2 -> { if (!codes.isEmpty()) gutscheine.fuerMich(token(codes.remove(z.nextInt(codes.size()))), null); }
                        case 3 -> { if (!codes.isEmpty()) geschenke.add(gutscheine.verschenken(
                                token(codes.remove(z.nextInt(codes.size()))), null, null).geschenkUrl()); }
                        case 4 -> { if (!geschenke.isEmpty()) gutscheine.einloesen(token(geschenke.remove(0)), null); }
                        case 5 -> { if (qr != null) guthaben.aufladen(qr, betrag, key(), k); }
                        case 6 -> { if (qr != null) guthaben.abbuchen(qr, betrag / 2, key(), k); }
                        case 7 -> {
                            if (!gutscheinIds.isEmpty()) {
                                gutscheine.stornieren(gutscheinIds.get(z.nextInt(gutscheinIds.size())), k);
                                zurueck++;
                            }
                        }
                        default -> {
                            var letzte = qr == null ? null : guthaben.stand(qr, k).letzteBuchung();
                            if (letzte != null) {
                                guthaben.storno(qr, letzte.id(), key(), k);
                                zurueck++;
                            }
                        }
                    }
                } catch (Erreicht e) {
                    abgelehnt++;
                } catch (IllegalArgumentException | GutscheinService.Vorbei | GutscheinService.NichtStornierbar
                         | java.util.NoSuchElementException e) {
                    // Nicht genug Guthaben, schon abgeholt, Karte voll: hier egal, gerechnet wird trotzdem.
                }
                long ausgegeben = -jdbc.queryForObject("select coalesce(sum(b.delta_cents), 0) from guthaben_buchungen b "
                        + "where b.shop_id = ? and b.art = 'ABBUCHUNG' and b.storniert_am is null", Long.class, s.getId());
                long umlauf = guthaben.offenCents(s.getId()) + ausgegeben;
                assertThat(umlauf).as("Lauf %s Schritt %s", lauf, i).isLessThanOrEqualTo(grenze);
                // Und genau so viel ist noch frei: nichts bleibt faelschlich gesperrt.
                assertThat(guthaben.info(k).tagesRestCents()).as("Lauf %s Schritt %s", lauf, i).isEqualTo(grenze - umlauf);
            }
            assertThat(abgelehnt).as("Lauf %s: die Grenze wurde erreicht", lauf).isPositive();
            assertThat(zurueck).as("Lauf %s: es wurde zurueckgenommen", lauf).isPositive();
        }
    }

    // ── Grenze aendern ──────────────────────────────────────────────────

    @Test
    void erhoehen_mailUndVerlauf_senkenNurVerlauf() throws Exception {
        Shop s = laden("Erhoehen", 5_000);
        s.setGuthabenLadengrenzeCents(100_000);
        s = shops.save(s);
        String pfad = "/api/shop/guthaben/tagesgrenze";
        assertThat(inhaber(s, put(pfad), "{\"cents\":8000,\"ladenCents\":90000}").getContentAsString())
                .contains("\"tagesgrenzeCents\":8000", "\"tagesgrenzeLadenCents\":90000");
        verify(mail, times(1)).sendGrenzeErhoehtMail(s.getEmail(), "Erhoehen", false, 5000, 8000);
        inhaber(s, put(pfad), "{\"ladenCents\":2000000}");
        verify(mail, times(1)).sendGrenzeErhoehtMail(s.getEmail(), "Erhoehen", true, 90_000, 2_000_000);
        // Derselbe Wert noch einmal ist keine Aenderung.
        inhaber(s, put(pfad), "{\"cents\":8000}");
        verify(mail, times(2)).sendGrenzeErhoehtMail(any(), any(), anyBoolean(), anyLong(), anyLong());

        String verlauf = inhaber(s, get("/api/shop/guthaben/verlauf"), "").getContentAsString();
        assertThat(verlauf).contains("\"totalItems\":3", "\"art\":\"GRENZE_GERAET\"", "\"art\":\"GRENZE_LADEN\"",
                "\"vorherCents\":100000,\"nachherCents\":90000", "\"von\":\"Dashboard\"");
        for (String falsch : List.of("{}", "{\"ladenCents\":4999}", "{\"ladenCents\":2000001}", "{\"ladenCents\":\"9000\"}",
                "{\"cents\":6000,\"ladenCents\":1}")) {
            assertThat(inhaber(s, put(pfad), falsch).getStatus()).as(falsch).isEqualTo(400);
        }
        assertThat(guthaben.uebersicht(s).tagesgrenzeCents()).isEqualTo(8000);
    }

    /** Oft hin und her: die Mails sind am Tag begrenzt, aber vorher senken verbraucht sie nicht. */
    @Test
    void erhoehen_hoechstensFuenfMailsAmTag_senkenZaehltNicht() {
        Shop s = laden("Hin und her", 100_000);
        for (long c = 90_000; c >= 20_000; c -= 10_000) guthaben.tagesgrenzeSetzen(s, c, null);
        for (long c = 30_000; c <= 100_000; c += 10_000) guthaben.tagesgrenzeSetzen(s, c, null);
        verify(mail, times(5)).sendGrenzeErhoehtMail(any(), any(), anyBoolean(), anyLong(), anyLong());
    }

    @Test
    void aufladenUndGutscheineZusammen_abbuchenNie() {
        Shop s = laden("Zusammen", 10_000);
        Kasse k = an(s, geraet(s, "Kasse"));
        CustomerCard cc = kundin(s, 2000);
        assertThat(guthaben.info(k).tagesRestCents()).isEqualTo(10_000);
        assertThat(guthaben.aufladen(qr(cc), 4000, key(), k).tagesRestCents()).isEqualTo(6000);
        String kauf = key();
        gutscheine.ausstellen(5000, "Kim Muster", kauf, k);
        assertThat(guthaben.stand(qr(cc), k).tagesRestCents()).isEqualTo(1000);
        zu(() -> guthaben.aufladen(qr(cc), 1001, key(), k), 1000);
        zu(() -> gutscheine.ausstellen(1001, "Kim Muster", key(), k), 1000);
        stimmt(cc, 6000);
        guthaben.aufladen(qr(cc), 1000, key(), k);
        zu(() -> guthaben.aufladen(qr(cc), 1, key(), k), 0);
        // Derselbe Vorgang noch einmal ist kein neuer Verkauf.
        assertThat(gutscheine.ausstellen(5000, "Kim Muster", kauf, k).betragCents()).isEqualTo(5000);
        assertThat(guthaben.abbuchen(qr(cc), 7000, key(), k).tagesRestCents()).isZero();
        // Je Geraet, nicht je Laden.
        assertThat(guthaben.info(an(s, geraet(s, "Zweite"))).tagesRestCents()).isEqualTo(10_000);
    }

    @Test
    void stornoAmSelbenTag_zaehltZurueck_auchBeimGutschein() {
        Shop s = laden("Storno", 10_000);
        Kasse k = an(s, geraet(s, "Kasse"));
        CustomerCard cc = kundin(s, 2000);
        var auf = guthaben.aufladen(qr(cc), 6000, key(), k);
        var g = gutscheine.ausstellen(4000, "Kim Muster", key(), k);
        assertThat(guthaben.info(k).tagesRestCents()).isZero();
        assertThat(guthaben.storno(qr(cc), auf.letzteBuchung().id(), key(), k).tagesRestCents()).isEqualTo(6000);
        gutscheine.stornierenLaden(g.id(), s);
        assertThat(guthaben.info(k).tagesRestCents()).isEqualTo(10_000);
    }

    /** Mitternacht in Berlin, nicht in UTC. */
    @Test
    void giltBisMitternachtInBerlin() {
        Shop s = laden("Mitternacht", 5_000);
        Kasse k = an(s, geraet(s, "Kasse"));
        zeit("2027-01-15T22:59:00Z");
        gutscheine.ausstellen(5000, "Kim Muster", key(), k);
        zu(() -> gutscheine.ausstellen(500, "Kim Muster", key(), k), 0);
        zeit("2027-01-15T23:01:00Z");
        assertThat(guthaben.info(k).tagesRestCents()).isEqualTo(5000);
        gutscheine.ausstellen(5000, "Kim Muster", key(), k);
    }

    // ── Umgehen ─────────────────────────────────────────────────────────

    private MockHttpServletResponse inhaber(Shop s, MockHttpServletRequestBuilder r, String body) throws Exception {
        MockHttpServletResponse a = mvc.perform(r.header("Authorization", "Bearer " + jwt.generateToken(s.getId(), s.getEmail()))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
        a.setCharacterEncoding(StandardCharsets.UTF_8.name());
        return a;
    }

    @Test
    void umbenennen_setztNichtsZurueck() throws Exception {
        Shop s = laden("Umbenennen", 5_000);
        StaffToken t = geraet(s, "Kasse");
        gutscheine.ausstellen(4000, "Kim Muster", key(), an(s, t));
        assertThat(inhaber(s, put("/api/shop/team/" + t.getToken()), "{\"label\":\"Ganz neu\"}").getStatus()).isEqualTo(200);
        StaffToken neu = staff.findById(t.getToken()).orElseThrow();
        assertThat(neu.getLabel()).isEqualTo("Ganz neu");
        zu(() -> gutscheine.ausstellen(2000, "Kim Muster", key(), an(s, neu)), 1000);
    }

    /** Loeschen und neu anlegen geht auch mit einem Filial-Login, also nicht nur durch den Inhaber. */
    @Test
    void loeschenUndNeuAnlegen_erbtDenVerkaufDesTages_nurHeute() throws Exception {
        Shop s = laden("Neu anlegen", 5_000);
        StaffToken bleibt = geraet(s, "Bleibt"), weg = geraet(s, "Weg");
        gutscheine.ausstellen(1000, "Kim Muster", key(), an(s, bleibt));
        gutscheine.ausstellen(4000, "Kim Muster", key(), an(s, weg));
        assertThat(inhaber(s, delete("/api/shop/team/" + weg.getToken()), "{}").getStatus()).isBetween(200, 204);
        StaffToken neu = geraet(s, "Weg");
        assertThat(guthaben.info(an(s, neu)).tagesRestCents()).isEqualTo(1000);
        zu(() -> gutscheine.ausstellen(1500, "Kim Muster", key(), an(s, neu)), 1000);
        // Wer schon laenger da ist, erbt nichts; was ein vorhandenes Geraet verkauft hat, erbt niemand.
        jdbc.update("update staff_tokens set created_at = ? where token = ?",
                java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(3 * 86_400)), bleibt.getToken());
        assertThat(guthaben.info(an(s, bleibt)).tagesRestCents()).isEqualTo(4000);
        zeit(java.time.Instant.now().plusSeconds(86_400).toString());
        assertThat(guthaben.info(an(s, neu)).tagesRestCents()).isEqualTo(5000);
    }

    @Test
    void neuerSchluesselNachSperreDerFiliale_zaehltWeiter() {
        Shop s = laden("Neuer Schluessel", 5_000);
        StaffToken alt = geraet(s, "Kasse");
        gutscheine.ausstellen(4000, "Kim Muster", key(), an(s, alt));
        StaffToken neu = alt.mitNeuemSchluessel();
        staff.delete(alt);
        staff.save(neu);
        assertThat(neu.getKennung()).isNotEqualTo(alt.getKennung());
        assertThat(guthaben.info(an(s, staff.findById(neu.getToken()).orElseThrow())).tagesRestCents()).isEqualTo(1000);
    }

    @Test
    void gleichzeitig_kommtNiemandDarueber() throws Exception {
        for (int runde = 0; runde < 4; runde++) {
            Shop s = laden("Gleichzeitig", 5_000);
            Kasse k = an(s, geraet(s, "Kasse"));
            CustomerCard a = kundin(s, 500), b = kundin(s, 500);
            List<Callable<?>> auf = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                auf.add(() -> gutscheine.ausstellen(1000, "Kim Muster", key(), k));
                auf.add(() -> guthaben.aufladen(qr(a), 1000, key(), k));
                auf.add(() -> guthaben.aufladen(qr(b), 1000, key(), k));
            }
            List<Object> e = gleichzeitig(auf);
            assertThat(fehler(e)).isEqualTo(4);
            e.stream().filter(Exception.class::isInstance).forEach(x -> assertThat(x).isInstanceOf(Erreicht.class));
            assertThat(guthaben.info(k).tagesRestCents()).isZero();
        }
        verify(mail, times(4)).sendTagesgrenzeMail(any(), any(), any(), anyLong(), anyLong());
    }

    // ── Mail ────────────────────────────────────────────────────────────

    @Test
    void eineMailJeGeraetUndTag_auchBeiEinerAbsageMitRest() {
        Shop s = laden("Mail", 5_000);
        StaffToken eins = geraet(s, "Kasse eins"), zwei = geraet(s, "Kasse zwei");
        zeit("2027-03-01T10:00:00Z");
        gutscheine.ausstellen(4500, "Kim Muster", key(), an(s, eins));
        verify(mail, never()).sendTagesgrenzeMail(anyString(), anyString(), anyString(), anyLong(), anyLong());
        for (int i = 0; i < 3; i++) zu(() -> gutscheine.ausstellen(1000, "Kim Muster", key(), an(s, eins)), 500);
        gutscheine.ausstellen(500, "Kim Muster", key(), an(s, eins));
        zu(() -> gutscheine.ausstellen(500, "Kim Muster", key(), an(s, eins)), 0);
        verify(mail, times(1)).sendTagesgrenzeMail(eq(s.getEmail()), eq("Mail"), eq("Kasse eins"), eq(4500L), eq(5000L));
        gutscheine.ausstellen(5000, "Kim Muster", key(), an(s, zwei));
        verify(mail, times(1)).sendTagesgrenzeMail(eq(s.getEmail()), eq("Mail"), eq("Kasse zwei"), eq(5000L), eq(5000L));
        zeit("2027-03-02T10:00:00Z");
        gutscheine.ausstellen(5000, "Kim Muster", key(), an(s, eins));
        verify(mail, times(3)).sendTagesgrenzeMail(anyString(), anyString(), anyString(), anyLong(), anyLong());
    }

    @Test
    void mailKaputt_verkauftIstVerkauft() {
        doThrow(new IllegalStateException("Mail aus")).when(mail).sendTagesgrenzeMail(any(), any(), any(), anyLong(), anyLong());
        Shop s = laden("Mail kaputt", 5_000);
        assertThat(gutscheine.ausstellen(5000, "Kim Muster", key(), an(s, geraet(s, "Kasse"))).betragCents()).isEqualTo(5000);
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(5000);
    }

    // ── Adressen ────────────────────────────────────────────────────────

    @Test
    void scanner_409MitRest_undEigenenFeldern() throws Exception {
        Shop s = laden("Scanner", 5_000);
        StaffToken t = geraet(s, "Kasse");
        gutscheine.ausstellen(4000, "Kim Muster", key(), an(s, t));
        MockHttpServletResponse info = mvc.perform(get("/api/guthaben/info").header("X-Staff-Token", t.getToken())).andReturn().getResponse();
        assertThat(info.getContentAsString()).contains("\"tagesRestCents\":1000");
        MockHttpServletResponse a = mvc.perform(post("/api/guthaben/gutscheine").header("X-Staff-Token", t.getToken())
                .contentType(MediaType.APPLICATION_JSON).content("{\"amountCents\":2000,\"name\":\"Kim Muster\",\"idempotencyKey\":\"" + key() + "\"}"))
                .andReturn().getResponse();
        assertThat(a.getStatus()).isEqualTo(409);
        assertThat(a.getContentAsString()).contains("\"code\":\"TAGESGRENZE\"", "\"restCents\":1000");
    }

    @Test
    void inhaberStelltEin_50Bis5000Euro_nichtImSupport() throws Exception {
        Shop s = laden("Einstellen", 5_000);
        String pfad = "/api/shop/guthaben/tagesgrenze";
        assertThat(inhaber(s, put(pfad), "{\"cents\":500000}").getContentAsString()).contains("\"tagesgrenzeCents\":500000");
        for (String falsch : List.of("4999", "500001", "null", "-1", "7000.5", "\"7000\"")) {
            assertThat(inhaber(s, put(pfad), "{\"cents\":" + falsch + "}").getStatus()).as(falsch).isEqualTo(400);
        }
        assertThat(mvc.perform(put(pfad).header("Authorization", "Bearer " + jwt.generateSupportToken(s.getId(), 0))
                .contentType(MediaType.APPLICATION_JSON).content("{\"cents\":5000}")).andReturn().getResponse().getStatus()).isEqualTo(409);
        assertThat(shops.findById(s.getId()).orElseThrow().getGuthabenTagesgrenzeCents()).isEqualTo(500_000);
    }
}
