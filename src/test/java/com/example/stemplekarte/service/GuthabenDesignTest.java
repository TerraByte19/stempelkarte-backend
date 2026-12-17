package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.GuthabenService.KartenDesign;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Entscheidung des Inhabers: eine Guthabenkarte ohne eigenes Design sieht
 * aus wie die Stempelkarte des Ladens (Farben und Logo), nicht wie Stampit.
 * "Ohne eigenes Design" = nichts geschickt oder genau das, was das Formular
 * vorbelegt (Ladenfarben, sonst Stampit-Standard; Ladenlogo).
 */
class GuthabenDesignTest extends GuthabenTestBasis {

    /** So schickt das Dashboard heute, wenn der Laden nichts einstellt und keine Ladenfarben hat. */
    private static final KartenDesign FORMULAR_STANDARD =
            new KartenDesign("#3C3489", "#FFFFFF", "#FAC875", "", "");

    private Card stempelkarte(Shop s, String bg, String fg, String label, String logo, String original) {
        Card c = Card.create(s, "Kaffee", "Stempel", 10, "Gratis Kaffee");
        c.updateColors(bg, fg, label);
        c.setLogoUrl(logo);
        c.setLogoOriginalUrl(original);
        return cards.save(c);
    }

    private void erstelltAm(Card c, String instant) {
        jdbc.update("update cards set created_at = ? where id = ?", Timestamp.from(Instant.parse(instant)), c.getId());
    }

    private Card neu(Shop s, KartenDesign d) {
        Card k = guthaben.karteAnlegen(s, "Guthaben", "Guthabenkarte", d);
        return cards.findById(k.getId()).orElseThrow();
    }

    @Test
    void ohneEigenesDesignErbtFarbenUndLogoDerStempelkarte() {
        Shop s = laden("Erbt");
        stempelkarte(s, "#112233", "#F0F0F0", "#AABBCC", "https://bilder.test/logo.png", "https://bilder.test/logo-orig.png");

        Card k = neu(s, FORMULAR_STANDARD);

        assertThat(k.getColorBackground()).isEqualTo("#112233");
        assertThat(k.getColorForeground()).isEqualTo("#F0F0F0");
        assertThat(k.getColorLabel()).isEqualTo("#AABBCC");
        assertThat(k.getLogoUrl()).isEqualTo("https://bilder.test/logo.png");
        assertThat(k.getLogoOriginalUrl()).isEqualTo("https://bilder.test/logo-orig.png");
        // Geschenk- und Kundenseiten lesen dieselben Werte der Karte.
        GutscheinService.LadenAnsicht seite = GutscheinService.LadenAnsicht.von(k);
        assertThat(seite.colorBackground()).isEqualTo("#112233");
        assertThat(seite.logoUrl()).isEqualTo("https://bilder.test/logo.png");
    }

    @Test
    void nichtsGeschicktErbtEbenfalls() {
        Shop s = laden("Leer");
        stempelkarte(s, "#204060", "#FFFFFF", "#FFD000", "https://bilder.test/l.png", null);

        Card k = neu(s, new KartenDesign(null, null, null, null, null));

        assertThat(k.getColorBackground()).isEqualTo("#204060");
        assertThat(k.getColorLabel()).isEqualTo("#FFD000");
        assertThat(k.getLogoUrl()).isEqualTo("https://bilder.test/l.png");
    }

    @Test
    void ladenfarbenAlsVorbelegungZaehlenAlsKeinEigenesDesign() {
        Shop s = laden("Ladenfarben");
        s.update(null, "https://bilder.test/laden.png", "#0A0A0A", "#FFFFFF", "#CCCCCC");
        s = shops.save(s);
        stempelkarte(s, "#7A1F1F", "#FFFFFF", "#FFE0A0", "https://bilder.test/stempel.png", null);

        Card k = neu(s, new KartenDesign("#0A0A0A", "#FFFFFF", "#CCCCCC", "https://bilder.test/laden.png", ""));

        assertThat(k.getColorBackground()).isEqualTo("#7A1F1F");
        assertThat(k.getColorLabel()).isEqualTo("#FFE0A0");
        assertThat(k.getLogoUrl()).isEqualTo("https://bilder.test/stempel.png");
    }

    @Test
    void vorschauMitDesignDerStempelkarteBringtAuchDasLogoOriginalMit() {
        Shop s = laden("Vorschau");
        stempelkarte(s, "#112233", "#F0F0F0", "#AABBCC", "https://bilder.test/logo.png", "https://bilder.test/logo-orig.png");

        // Das Dashboard zeigt in der Vorschau schon die Stempelkarte und schickt deren Werte.
        Card k = neu(s, new KartenDesign("#112233", "#F0F0F0", "#AABBCC", "https://bilder.test/logo.png", ""));

        assertThat(k.getColorBackground()).isEqualTo("#112233");
        assertThat(k.getLogoUrl()).isEqualTo("https://bilder.test/logo.png");
        assertThat(k.getLogoOriginalUrl()).isEqualTo("https://bilder.test/logo-orig.png");
    }

    @Test
    void eigeneFarbenUndEigenesLogoBleiben() {
        Shop s = laden("Eigen");
        stempelkarte(s, "#112233", "#F0F0F0", "#AABBCC", "https://bilder.test/logo.png", "https://bilder.test/logo-orig.png");

        Card k = neu(s, new KartenDesign("#004D40", "#FFFFFF", "#FFC107", "https://bilder.test/eigen.png", null));

        assertThat(k.getColorBackground()).isEqualTo("#004D40");
        assertThat(k.getColorForeground()).isEqualTo("#FFFFFF");
        assertThat(k.getColorLabel()).isEqualTo("#FFC107");
        assertThat(k.getLogoUrl()).isEqualTo("https://bilder.test/eigen.png");
        assertThat(k.getLogoOriginalUrl()).isNull();
    }

    @Test
    void eigeneFarbenOhneLogoErbenNurDasLogo() {
        Shop s = laden("Halb");
        stempelkarte(s, "#112233", "#F0F0F0", "#AABBCC", "https://bilder.test/logo.png", null);

        Card k = neu(s, new KartenDesign("#004D40", "#FFFFFF", "#FFC107", "", null));

        assertThat(k.getColorBackground()).isEqualTo("#004D40");
        assertThat(k.getLogoUrl()).isEqualTo("https://bilder.test/logo.png");
    }

    @Test
    void ohneStempelkarteBleibtDerStandard() {
        Shop s = laden("Ohne");
        // Andere Kartenarten und abgeschaltete Stempelkarten zaehlen nicht.
        Card punkte = Card.createPoints(s, "Punkte", "P", 100, null);
        punkte.updateColors("#123456", "#FFFFFF", "#ABCDEF");
        cards.save(punkte);
        Card alt = stempelkarte(s, "#654321", "#FFFFFF", "#FEDCBA", "https://bilder.test/alt.png", null);
        alt.setActive(false);
        cards.save(alt);

        Card k = neu(s, FORMULAR_STANDARD);

        assertThat(k.getColorBackground()).isEqualTo("#3C3489");
        assertThat(k.getColorForeground()).isEqualTo("#FFFFFF");
        assertThat(k.getColorLabel()).isEqualTo("#FAC875");
        assertThat(k.getLogoUrl()).isNullOrEmpty();
    }

    @Test
    void stempelkarteEinesAnderenLadensWirdNieVerwendet() {
        Shop fremd = laden("Fremd");
        stempelkarte(fremd, "#112233", "#F0F0F0", "#AABBCC", "https://bilder.test/fremd.png", "https://bilder.test/fremd-orig.png");
        Shop s = laden("Eigener");

        Card k = neu(s, FORMULAR_STANDARD);

        assertThat(k.getColorBackground()).isEqualTo("#3C3489");
        assertThat(k.getLogoUrl()).isNullOrEmpty();
        assertThat(k.getLogoOriginalUrl()).isNull();
    }

    @Test
    void mehrereStempelkartenDieAeltesteGilt() {
        Shop s = laden("Mehrere");
        Card jung = stempelkarte(s, "#222222", "#FFFFFF", "#EEEEEE", "https://bilder.test/jung.png", null);
        Card alt = stempelkarte(s, "#333366", "#FFFFFF", "#DDDD00", "https://bilder.test/alt.png", null);
        erstelltAm(jung, "2026-06-01T10:00:00Z");
        erstelltAm(alt, "2026-01-01T10:00:00Z");

        Card k = neu(s, FORMULAR_STANDARD);

        assertThat(k.getColorBackground()).isEqualTo("#333366");
        assertThat(k.getLogoUrl()).isEqualTo("https://bilder.test/alt.png");
    }
}
