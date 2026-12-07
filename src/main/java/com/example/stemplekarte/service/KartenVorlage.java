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

    CAFE("Kaffeekarte", 10, "1 Kaffee gratis", "#4E342E", "#FFFFFF", "#F2C894", "coffee"),
    FRISEUR("Stammkunden", 10, "1 Haarschnitt gratis", "#1F2A44", "#FFFFFF", "#C9A66B", "star"),
    DOENER("Treuekarte", 10, "1 Döner gratis", "#B3261E", "#FFFFFF", "#FFD166", "heart"),
    EISCAFE("Eiskarte", 10, "1 Kugel Eis gratis", "#F4A7B9", "#3B1F2B", "#7A3E55", "heart"),
    SONSTIGES("Treuekarte", 10, "1 Geschenk gratis", "#3C3489", "#FFFFFF", "#FAC875", "star");

    public final String kartenName;
    public final int stempel;
    public final String praemie;
    public final String hintergrund;
    public final String schrift;
    public final String akzent;
    public final String stempelSymbol;

    KartenVorlage(String kartenName, int stempel, String praemie,
                  String hintergrund, String schrift, String akzent, String stempelSymbol) {
        this.kartenName = kartenName;
        this.stempel = stempel;
        this.praemie = praemie;
        this.hintergrund = hintergrund;
        this.schrift = schrift;
        this.akzent = akzent;
        this.stempelSymbol = stempelSymbol;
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
