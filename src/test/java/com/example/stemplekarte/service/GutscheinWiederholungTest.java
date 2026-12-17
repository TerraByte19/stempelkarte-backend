package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Gutschein;
import com.example.stemplekarte.model.GutscheinStatus;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.GutscheinService.Eingeloest;
import com.example.stemplekarte.service.GutscheinService.Grund;
import com.example.stemplekarte.service.GutscheinService.Verschenkt;
import com.example.stemplekarte.service.GutscheinService.Vorbei;
import com.example.stemplekarte.service.GutscheinService.Wiederholung;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Die Antwort beim Einloesen oder Verschenken geht verloren (Funkloch). Haelt
 * fest: mit seinem Wiederhol-Schluessel bekommt derselbe Browser dasselbe
 * Ergebnis noch einmal, ohne zweite Karte und zweite Buchung. Ohne, mit
 * falschem, abgelaufenem oder ueberholtem Schluessel bleibt alles beim Alten.
 */
@ExtendWith(OutputCaptureExtension.class)
class GutscheinWiederholungTest extends GuthabenTestBasis {

    @Autowired private MockMvc mvc;

    private Shop s;

    private GutscheinService.Ausgestellt verkauft(String laden) {
        s = laden(laden);
        karte(s);
        return gutscheine.ausstellen(2500, "Kim Muster", key(), kasse(s));
    }

    private static Wiederholung w(int versuch) { return new Wiederholung(GutscheinToken.neu(), versuch); }
    private static Wiederholung nochmal(Wiederholung w) { return new Wiederholung(w.schluessel(), w.versuch() + 1); }

    private Gutschein zeile(String id) { return gutscheinRepo.findById(id).orElseThrow(); }
    private List<Map<String, Object>> roh(String id) {
        return jdbc.queryForList("select * from gutscheine where id = ?", id);
    }

    private static void verwendet(Runnable r) {
        assertThatThrownBy(r::run).isInstanceOfSatisfying(Vorbei.class,
                v -> assertThat(v.getGrund()).isEqualTo(Grund.VERWENDET));
    }

    private static void tot(Runnable r) { assertThatThrownBy(r::run).isInstanceOf(NoSuchElementException.class); }

    private void genauEineKarte(String id) {
        stimmt(karteVon(id), 2500);
        assertThat(guthaben.uebersicht(s).karten()).isEqualTo(1);
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(2500);
        assertThat(mitschrift.fuer(karteVon(id).getId())).hasSize(1);
    }

    // ── Antwort verloren ────────────────────────────────────────────────

    @Test
    void fuerMich_dieselbeKarte() {
        var g = verkauft("W Fuer mich");
        Wiederholung w = w(1);
        Eingeloest eins = gutscheine.fuerMich(token(g.url()), "de", w);
        var vorher = roh(g.id());
        long kunden = customers.count();
        assertThat(gutscheine.fuerMich(token(g.url()), "tr", nochmal(w))).isEqualTo(eins);
        assertThat(gutscheine.fuerMich(token(g.url()), "de", w)).isEqualTo(eins);
        assertThat(roh(g.id())).isEqualTo(vorher);
        assertThat(customers.count()).isEqualTo(kunden);
        genauEineKarte(g.id());
    }

    @Test
    void einloesen_dieselbeKarte_mitNachricht() {
        var g = verkauft("W Einloesen");
        String geschenk = token(gutscheine.verschenken(token(g.url()), "Oma", "Alles Gute").geschenkUrl());
        Wiederholung w = w(1);
        Eingeloest eins = gutscheine.einloesen(geschenk, "de", w);
        assertThat(gutscheine.einloesen(geschenk, "de", nochmal(w))).isEqualTo(eins);
        genauEineKarte(g.id());
        assertThat(guthaben.ansicht(karteVon(g.id()).getId(), 5).orElseThrow().nachrichtVon()).isEqualTo("Oma");
    }

    @Test
    void dochSelbstNehmen_dieselbeKarte() {
        var g = verkauft("W Selbst");
        String verwalten = token(gutscheine.verschenken(token(g.url()), null, null).verwaltungsUrl());
        Wiederholung w = w(1);
        Eingeloest eins = gutscheine.verwaltungFuerMich(verwalten, "de", w);
        assertThat(gutscheine.verwaltungFuerMich(verwalten, "de", nochmal(w))).isEqualTo(eins);
        verwendet(() -> gutscheine.verwaltungFuerMich(verwalten, "de", w(1)));
        genauEineKarte(g.id());
    }

    @Test
    void verschenken_neueLinks_alteTot_textVomErstenMal() {
        var g = verkauft("W Verschenken");
        String kasse = token(g.url());
        Wiederholung w = w(1);
        Verschenkt eins = gutscheine.verschenken(kasse, "Oma", "Erste Nachricht", w);
        Instant am = zeile(g.id()).getVerschenktAm();
        Verschenkt zwei = gutscheine.verschenken(kasse, "Fremd", "Zweite Nachricht", nochmal(w));
        Verschenkt drei = gutscheine.verschenken(kasse, null, null, nochmal(nochmal(w)));

        for (Verschenkt alt : List.of(eins, zwei)) {
            tot(() -> gutscheine.ansehenGeschenk(token(alt.geschenkUrl())));
            tot(() -> gutscheine.einloesen(token(alt.geschenkUrl()), null));
            tot(() -> gutscheine.sperren(token(alt.verwaltungsUrl())));
        }
        var a = gutscheine.ansehenGeschenk(token(drei.geschenkUrl()));
        assertThat(a.vonName()).isEqualTo("Oma");
        assertThat(a.nachricht()).isEqualTo("Erste Nachricht");
        assertThat(zeile(g.id()).getVerschenktAm()).isEqualTo(am);
        assertThat(guthaben.offenCents(s.getId())).isEqualTo(2500);

        // Abgeholt: dem Kaeufer hilft der Schluessel nicht mehr.
        gutscheine.einloesen(token(drei.geschenkUrl()), null);
        verwendet(() -> gutscheine.verschenken(kasse, null, null, new Wiederholung(w.schluessel(), 9)));
        genauEineKarte(g.id());
    }

    /** Eine abgebrochene Anfrage erreicht den Server erst nach ihrer Wiederholung. */
    @Test
    void verspaeteterErsterVersuch_toetetDieNeuenLinksNicht() {
        var g = verkauft("W Verspaetet");
        Wiederholung w = w(1);
        Verschenkt gilt = gutscheine.verschenken(token(g.url()), null, null, nochmal(w));
        verwendet(() -> gutscheine.verschenken(token(g.url()), null, null, w));
        assertThat(gutscheine.ansehenGeschenk(token(gilt.geschenkUrl())).grund()).isNull();
        assertThat(gutscheine.ansehenVerwaltung(token(gilt.verwaltungsUrl())).status()).isEqualTo(GutscheinStatus.VERSCHENKT);
    }

    // ── Kein Ausweis, kein Ergebnis ─────────────────────────────────────

    @Test
    void falscherSchluessel_wieHeute() {
        var g = verkauft("W Falsch");
        String kasse = token(g.url());
        Wiederholung w = w(1);
        gutscheine.fuerMich(kasse, null, w);
        var vorher = roh(g.id());
        List<Wiederholung> falsche = List.of(Wiederholung.KEINE, w(2), new Wiederholung("", 2), new Wiederholung("x", 2),
                new Wiederholung(w.schluessel() + "a", 2), new Wiederholung("a".repeat(5000), 2),
                new Wiederholung(zeile(g.id()).getWiederholHash(), 2));
        for (Wiederholung f : falsche) verwendet(() -> gutscheine.fuerMich(kasse, null, f));
        // Richtiger Schluessel, anderer Vorgang.
        verwendet(() -> gutscheine.verschenken(kasse, null, null, nochmal(w)));
        assertThat(roh(g.id())).isEqualTo(vorher);

        // Richtiger Schluessel, anderer Gutschein.
        var h = gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s));
        gutscheine.fuerMich(token(h.url()), null, w(1));
        verwendet(() -> gutscheine.fuerMich(token(h.url()), null, nochmal(w)));

        // Verschenkt: wer nur den Kassen-Code kennt, kommt nicht an den Link.
        var v = gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s));
        Verschenkt links = gutscheine.verschenken(token(v.url()), null, null, w(1));
        for (Wiederholung f : falsche) verwendet(() -> gutscheine.verschenken(token(v.url()), null, null, f));
        assertThat(gutscheine.ansehenGeschenk(token(links.geschenkUrl())).grund()).isNull();
    }

    @Test
    void ersterAufrufOhneSchluessel_laesstSichNichtWiederholen() {
        var g = verkauft("W Ohne");
        gutscheine.verschenken(token(g.url()), null, null, new Wiederholung("kaputt", 1));
        assertThat(zeile(g.id()).getWiederholHash()).isNull();
        verwendet(() -> gutscheine.verschenken(token(g.url()), null, null, new Wiederholung("kaputt", 2)));
        verwendet(() -> gutscheine.verschenken(token(g.url()), null, null, Wiederholung.KEINE));
    }

    @Test
    void nach24Stunden_vorbei() {
        s = laden("W Frist");
        karte(s);
        Instant start = Instant.parse("2026-12-15T10:00:00Z");
        zeit(start.toString());
        var a = gutscheine.ausstellen(2500, "Kim Muster", key(), kasse(s));
        var b = gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s));
        Wiederholung wa = w(1), wb = w(1);
        Eingeloest eins = gutscheine.fuerMich(token(a.url()), null, wa);
        gutscheine.verschenken(token(b.url()), null, null, wb);

        zeit(start.plus(GuthabenRegeln.WIEDERHOL_FRIST).toString());
        assertThat(gutscheine.fuerMich(token(a.url()), null, nochmal(wa))).isEqualTo(eins);
        Verschenkt links = gutscheine.verschenken(token(b.url()), null, null, nochmal(wb));
        // Eine Wiederholung verlaengert die Frist nicht.
        zeit(start.plus(GuthabenRegeln.WIEDERHOL_FRIST).plusSeconds(1).toString());
        verwendet(() -> gutscheine.fuerMich(token(a.url()), null, nochmal(wa)));
        verwendet(() -> gutscheine.verschenken(token(b.url()), null, null, new Wiederholung(wb.schluessel(), 3)));
        assertThat(gutscheine.ansehenGeschenk(token(links.geschenkUrl())).grund()).isNull();
    }

    @Test
    void sperrenNeuerLinkNeuerCodeStorno_machenIhnUngueltig() {
        var g = verkauft("W Ungueltig");
        String kasse = token(g.url());
        Wiederholung w = w(1);
        String verwalten = token(gutscheine.verschenken(kasse, null, null, w).verwaltungsUrl());

        gutscheine.sperren(verwalten);
        assertThat(zeile(g.id()).getWiederholHash()).isNull();
        verwendet(() -> gutscheine.verschenken(kasse, null, null, nochmal(w)));
        assertThat(zeile(g.id()).getStatus()).isEqualTo(GutscheinStatus.GESPERRT);

        var h = gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s));
        Wiederholung wh = w(1);
        String verwaltenH = token(gutscheine.verschenken(token(h.url()), null, null, wh).verwaltungsUrl());
        String neu = token(gutscheine.neuerLink(verwaltenH).geschenkUrl());
        verwendet(() -> gutscheine.verschenken(token(h.url()), null, null, nochmal(wh)));
        assertThat(gutscheine.ansehenGeschenk(neu).grund()).isNull();

        // Der Laden stellt neu aus und storniert dann: der alte Code ist unbekannt, der Schluessel weg.
        var i = gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s));
        Wiederholung wi = w(1);
        gutscheine.verschenken(token(i.url()), null, null, wi);
        var neuerCode = gutscheine.neuerCodeLaden(i.id(), s);
        tot(() -> gutscheine.verschenken(token(i.url()), null, null, nochmal(wi)));
        assertThat(zeile(i.id()).getWiederholHash()).isNull();
        assertThat(zeile(i.id()).getStatus()).isEqualTo(GutscheinStatus.OFFEN);
        gutscheine.stornierenLaden(i.id(), s);
        tot(() -> gutscheine.verschenken(token(neuerCode.url()), null, null, nochmal(wi)));
        assertThat(zeile(i.id()).getWiederholHash()).isNull();
    }

    /** Nach "doch selbst nehmen" gilt nur noch dessen Schluessel, nicht der vom Verschenken. */
    @Test
    void jederWechselLoestDenSchluesselDavorAb() {
        var g = verkauft("W Abgeloest");
        Wiederholung w = w(1), selbst = w(1);
        String verwalten = token(gutscheine.verschenken(token(g.url()), null, null, w).verwaltungsUrl());
        Eingeloest e = gutscheine.verwaltungFuerMich(verwalten, null, selbst);
        verwendet(() -> gutscheine.verschenken(token(g.url()), null, null, nochmal(w)));
        verwendet(() -> gutscheine.fuerMich(token(g.url()), null, nochmal(selbst)));
        assertThat(gutscheine.verwaltungFuerMich(verwalten, null, nochmal(selbst))).isEqualTo(e);
    }

    @Test
    void karteInzwischenGeloescht_wieHeute() {
        var g = verkauft("W Geloescht");
        Wiederholung w = w(1);
        gutscheine.fuerMich(token(g.url()), null, w);
        jdbc.update("update gutscheine set customer_card_id = null where id = ?", g.id());
        verwendet(() -> gutscheine.fuerMich(token(g.url()), null, nochmal(w)));
    }

    // ── Gleichzeitig ────────────────────────────────────────────────────

    @Test
    void gleichzeitigEinloesen_einErgebnisFuerAlle_fremdeSehenVerwendet() throws Exception {
        for (int runde = 0; runde < 10; runde++) {
            var g = verkauft("W Wettlauf " + runde);
            boolean geschenk = runde % 2 == 0;
            String t = geschenk ? token(gutscheine.verschenken(token(g.url()), null, null).geschenkUrl()) : token(g.url());
            Wiederholung w = w(1);
            List<Object> e = gleichzeitig(Collections.nCopies(5,
                    () -> geschenk ? gutscheine.einloesen(t, null, w) : gutscheine.fuerMich(t, null, w)));
            assertThat(fehler(e)).isZero();
            assertThat(e).containsOnly(e.get(0));
            genauEineKarte(g.id());
            verwendet(() -> { if (geschenk) gutscheine.einloesen(t, null, w(1)); else gutscheine.fuerMich(t, null, w(1)); });
        }
    }

    /** In welcher Reihenfolge auch immer sie ankommen: die Links des letzten Versuchs gelten. */
    @Test
    void gleichzeitigVerschenken_derLetzteVersuchGilt() throws Exception {
        for (int runde = 0; runde < 15; runde++) {
            var g = verkauft("W Links " + runde);
            String schluessel = GutscheinToken.neu();
            List<Callable<?>> auf = new ArrayList<>();
            for (int v = 1; v <= 4; v++) {
                Wiederholung w = new Wiederholung(schluessel, v);
                auf.add(() -> gutscheine.verschenken(token(g.url()), "Oma", "Hallo", w));
            }
            List<Object> e = gleichzeitig(auf);
            assertThat(e).filteredOn(Exception.class::isInstance).allSatisfy(x -> assertThat(x).isInstanceOf(Vorbei.class));
            assertThat(e.get(3)).isInstanceOf(Verschenkt.class);
            Verschenkt gilt = (Verschenkt) e.get(3);
            assertThat(gutscheine.ansehenGeschenk(token(gilt.geschenkUrl())).vonName()).isEqualTo("Oma");
            assertThat(gutscheine.ansehenVerwaltung(token(gilt.verwaltungsUrl())).status())
                    .isEqualTo(GutscheinStatus.VERSCHENKT);
            for (Object alt : e.subList(0, 3)) {
                if (alt instanceof Verschenkt v) tot(() -> gutscheine.einloesen(token(v.geschenkUrl()), null));
            }
            assertThat(guthaben.offenCents(s.getId())).isEqualTo(2500);
        }
    }

    /** Wiederholung gegen Abholen oder Sperren: das Geld ist danach genau einmal da, und zwar erreichbar. */
    @Test
    void wiederholungGegenAbholenUndSperren() throws Exception {
        for (int runde = 0; runde < 20; runde++) {
            var g = verkauft("W Gegen " + runde);
            Wiederholung w = w(1);
            Verschenkt alt = gutscheine.verschenken(token(g.url()), null, null, w);
            boolean sperren = runde % 2 == 0;
            List<Callable<?>> auf = List.of(() -> gutscheine.verschenken(token(g.url()), null, null, nochmal(w)),
                    () -> sperren ? gutscheine.sperren(token(alt.verwaltungsUrl()))
                            : gutscheine.einloesen(token(alt.geschenkUrl()), null));
            List<Object> e = gleichzeitig(auf);
            assertThat(fehler(e)).isEqualTo(1);
            if (e.get(0) instanceof Verschenkt neu) {
                assertThat(e.get(1)).isInstanceOf(NoSuchElementException.class);
                gutscheine.einloesen(token(neu.geschenkUrl()), null);
                genauEineKarte(g.id());
            } else {
                assertThat(e.get(0)).isInstanceOf(Vorbei.class);
                assertThat(zeile(g.id()).getStatus())
                        .isEqualTo(sperren ? GutscheinStatus.GESPERRT : GutscheinStatus.EINGELOEST);
                assertThat(guthaben.offenCents(s.getId())).isEqualTo(2500);
            }
        }
    }

    // ── Ueber HTTP, wie die Seiten es schicken ──────────────────────────

    private String rumpf(Wiederholung w) {
        return "{\"language\":\"de\",\"wiederholung\":{\"schluessel\":\"" + w.schluessel() + "\",\"versuch\":" + w.versuch() + "}}";
    }

    private org.springframework.test.web.servlet.ResultActions schick(String pfad, String rumpf) throws Exception {
        return mvc.perform(post(pfad).contentType(MediaType.APPLICATION_JSON).content(rumpf));
    }

    @Test
    void ueberHttp_alleVierWege_schluesselNirgendsZuSehen(CapturedOutput log) throws Exception {
        var a = verkauft("W Http");
        List<Wiederholung> alle = List.of(w(1), w(1), w(1), w(1));
        String url = "/g/karte/";
        String pa = "/g/" + token(a.url()) + "/fuer-mich";
        String eins = schick(pa, rumpf(alle.get(0))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(eins).contains(url);
        assertThat(schick(pa, rumpf(nochmal(alle.get(0)))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).isEqualTo(eins).doesNotContain(alle.get(0).schluessel());
        schick(pa, "{\"language\":\"de\"}").andExpect(status().isGone()).andExpect(jsonPath("$.code").value("VERWENDET"));
        schick(pa, "{\"wiederholung\":null}").andExpect(status().isGone());

        var b = gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s));
        String pb = "/g/" + token(b.url()) + "/verschenken";
        schick(pb, rumpf(alle.get(1))).andExpect(status().isOk());
        String links = schick(pb, rumpf(nochmal(alle.get(1)))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String geschenk = links.replaceAll("(?s).*/geschenk/([\\w-]{43}).*", "$1");
        String pc = "/geschenk/" + geschenk + "/einloesen";
        eins = schick(pc, rumpf(alle.get(2))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(schick(pc, rumpf(nochmal(alle.get(2)))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).isEqualTo(eins);

        var d = gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s));
        String pd = "/g/verwalten/" + token(gutscheine.verschenken(token(d.url()), null, null).verwaltungsUrl()) + "/fuer-mich";
        eins = schick(pd, rumpf(alle.get(3))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(schick(pd, rumpf(nochmal(alle.get(3)))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).isEqualTo(eins);

        // Auch ein kaputter Rumpf verraet ihn nicht.
        schick(pa, "{\"wiederholung\":{\"schluessel\":\"" + alle.get(0).schluessel() + "\",\"versuch\":\"x\"}}")
                .andExpect(status().is4xxClientError());
        String db = jdbc.queryForList("select * from gutscheine where shop_id = ?", s.getId()).toString();
        for (Wiederholung w : alle) {
            assertThat(log.getAll()).doesNotContain(w.schluessel());
            assertThat(db).doesNotContain(w.schluessel());
            assertThat(w.toString()).doesNotContain(w.schluessel());
        }
        assertThat(log.getAll()).contains("Antwort wiederholt");
    }
}
