package com.example.stemplekarte.service;

import java.util.Locale;

/**
 * Fertige Stempelkarte je Branche fuer den Einrichtungs-Assistenten
 * (EinrichtungService). Die Branchen sind die der Website (/branchen/...),
 * dazu SONSTIGES fuer alle anderen.
 *
 * <p>Der Kartentext ist Deutsch, auch wenn der Laden die App in einer
 * anderen Sprache bedient: er steht auf der Karte, die Kunden sehen, und
 * die Kundenseiten starten auf Deutsch. Im Schritt "Praemie" aendert der
 * Laden ihn. Kartenname hoechstens 18 Zeichen (StampDesignController.MAX_NAME).
 *
 * <p>Farben mit genug Kontrast zwischen Hintergrund und Schrift - sonst ist
 * die Karte im Wallet schlecht lesbar. Stempel-Symbole nur aus der Auswahl
 * im Karten-Editor (coffee, star, heart, dot, square).
 */
public enum KartenVorlage {

    CAFE("Kaffeekarte", 10, "1 Kaffee gratis", "#4E342E", "#FFFFFF", "#F2C894", "coffee", "#4E342E"),
    FRISEUR("Stammkunden", 10, "1 Haarschnitt gratis", "#1F2A44", "#FFFFFF", "#C9A66B", "star", "#1F2A44"),
    DOENER("Treuekarte", 10, "1 Döner gratis", "#B3261E", "#FFFFFF", "#FFD166", "heart", "#B3261E"),
    EISCAFE("Eiskarte", 10, "1 Kugel Eis gratis", "#F4A7B9", "#3B1F2B", "#7A3E55", "heart", "#7A3E55"),
    SONSTIGES("Treuekarte", 10, "1 Geschenk gratis", "#3C3489", "#FFFFFF", "#FAC875", "star", "#3C3489");

    public final String kartenName;
    public final int stempel;
    public final String praemie;
    public final String hintergrund;
    public final String schrift;
    public final String akzent;
    public final String stempelSymbol;
    /** Farbe des Symbols. Es liegt auf einem weissen Kreis, muss also dunkel sein. */
    public final String stempelFarbe;

    KartenVorlage(String kartenName, int stempel, String praemie,
                  String hintergrund, String schrift, String akzent, String stempelSymbol,
                  String stempelFarbe) {
        this.kartenName = kartenName;
        this.stempel = stempel;
        this.praemie = praemie;
        this.hintergrund = hintergrund;
        this.schrift = schrift;
        this.akzent = akzent;
        this.stempelSymbol = stempelSymbol;
        this.stempelFarbe = stempelFarbe;
    }

    /** Unbekannt oder leer = null. Gross/klein egal ("cafe" wie auf der Website). */
    public static KartenVorlage von(String branche) {
        if (branche == null || branche.isBlank()) return null;
        try {
            return valueOf(branche.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
