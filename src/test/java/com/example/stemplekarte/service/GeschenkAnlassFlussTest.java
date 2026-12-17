package com.example.stemplekarte.service;

import com.example.stemplekarte.model.GeschenkAnlass;
import com.example.stemplekarte.model.Gutschein;
import com.example.stemplekarte.model.GutscheinStatus;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.GutscheinService.Wiederholung;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Anlass beim Verschenken: wird gespeichert, nur aus der festen Liste, und
 * die Geschenkseite bekommt die passende Feier - gewaehlt oder nach dem Tag
 * des Oeffnens (Berlin). Bleibt bei einer Wiederholung der vom ersten Mal und
 * geht mit Name und Nachricht.
 */
class GeschenkAnlassFlussTest extends GuthabenTestBasis {

    private Shop s;

    private GutscheinService.Ausgestellt verkauft() {
        s = laden("Anlass");
        karte(s);
        return gutscheine.ausstellen(2000, "Kim Muster", key(), kasse(s));
    }

    private Gutschein zeile(String id) { return gutscheinRepo.findById(id).orElseThrow(); }

    @Test
    void gewaehlt_wirdGespeichert_undBestimmtDieFeier() {
        zeit("2026-12-24T10:00:00Z");
        var g = verkauft();
        var v = gutscheine.verschenken(token(g.url()), "Oma", "Alles Liebe", "LIEBE", Wiederholung.KEINE);
        assertThat(zeile(g.id()).getAnlass()).isEqualTo(GeschenkAnlass.LIEBE);
        // Gewaehlt geht vor Weihnachten.
        assertThat(gutscheine.ansehenGeschenk(token(v.geschenkUrl())).feier()).isEqualTo("liebe");
    }

    @Test
    void ohneWahl_nachDemTagDesOeffnens_inBerlin() {
        zeit("2026-12-20T10:00:00Z");
        var g = verkauft();
        var v = gutscheine.verschenken(token(g.url()), null, null);
        assertThat(zeile(g.id()).getAnlass()).isNull();
        String geschenk = token(v.geschenkUrl());
        assertThat(gutscheine.ansehenGeschenk(geschenk).feier()).isEqualTo("weihnachten");
        // 31.12. 23:30 UTC ist in Berlin schon Neujahr.
        zeit("2026-12-31T23:30:00Z");
        assertThat(gutscheine.ansehenGeschenk(geschenk).feier()).isEqualTo("silvester");
        zeit("2027-01-01T23:30:00Z");
        assertThat(gutscheine.ansehenGeschenk(geschenk).feier()).isEqualTo("konfetti");
        zeit("2027-03-28T12:00:00Z");
        assertThat(gutscheine.ansehenGeschenk(geschenk).feier()).isEqualTo("ostern");
        zeit("2027-10-30T22:30:00Z");
        assertThat(gutscheine.ansehenGeschenk(geschenk).feier()).isEqualTo("halloween");
    }

    @Test
    void leerUndAuto_sindAutomatisch() {
        zeit("2026-07-01T10:00:00Z");
        for (String leer : new String[]{"", "AUTO"}) {
            var g = verkauft();
            var v = gutscheine.verschenken(token(g.url()), null, null, leer, Wiederholung.KEINE);
            assertThat(zeile(g.id()).getAnlass()).isNull();
            assertThat(gutscheine.ansehenGeschenk(token(v.geschenkUrl())).feier()).isEqualTo("konfetti");
        }
    }

    @Test
    void unbekannt_abgelehnt_derGutscheinBleibtOffen() {
        var g = verkauft();
        assertThatThrownBy(() -> gutscheine.verschenken(token(g.url()), "Oma", "Hi", "<b>FEUERWERK</b>",
                Wiederholung.KEINE)).isInstanceOf(IllegalArgumentException.class).hasMessage("Unbekannter Anlass.");
        assertThat(zeile(g.id()).getStatus()).isEqualTo(GutscheinStatus.OFFEN);
        assertThat(gutscheine.ansehenKasse(token(g.url())).grund()).isNull();
        gutscheine.verschenken(token(g.url()), "Oma", "Hi", "DANKE", Wiederholung.KEINE);
        assertThat(zeile(g.id()).getAnlass()).isEqualTo(GeschenkAnlass.DANKE);
    }

    @Test
    void wiederholung_behaeltDenAnlassVomErstenMal() {
        var g = verkauft();
        Wiederholung w = new Wiederholung(GutscheinToken.neu(), 1);
        gutscheine.verschenken(token(g.url()), "Oma", "Hi", "OSTERN", w);
        var v = gutscheine.verschenken(token(g.url()), "Oma", "Hi", "HALLOWEEN", new Wiederholung(w.schluessel(), 2));
        assertThat(zeile(g.id()).getAnlass()).isEqualTo(GeschenkAnlass.OSTERN);
        assertThat(gutscheine.ansehenGeschenk(token(v.geschenkUrl())).feier()).isEqualTo("ostern");
    }

    @Test
    void neuerLink_behaeltIhn_einloesenUndNeuerCode_nehmenIhnMit() {
        var g = verkauft();
        var v = gutscheine.verschenken(token(g.url()), null, null, "GEBURTSTAG", Wiederholung.KEINE);
        String neu = token(gutscheine.neuerLink(token(v.verwaltungsUrl())).geschenkUrl());
        assertThat(gutscheine.ansehenGeschenk(neu).feier()).isEqualTo("geburtstag");
        gutscheine.einloesen(neu, null);
        assertThat(zeile(g.id()).getAnlass()).isNull();

        var h = gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s));
        gutscheine.verschenken(token(h.url()), null, null, "SILVESTER", Wiederholung.KEINE);
        gutscheine.neuerCodeLaden(h.id(), s);
        // Der naechste Kaeufer am Tresen bekommt den Anlass des vorigen nicht mit.
        assertThat(zeile(h.id()).getAnlass()).isNull();
    }

    @Test
    void verwendetesGeschenk_ohneFeier() {
        var g = verkauft();
        var v = gutscheine.verschenken(token(g.url()), null, null, "LIEBE", Wiederholung.KEINE);
        gutscheine.sperren(token(v.verwaltungsUrl()));
        var a = gutscheine.ansehenGeschenk(token(v.geschenkUrl()));
        assertThat(a.grund()).isNotNull();
        assertThat(a.feier()).isNull();
    }
}
