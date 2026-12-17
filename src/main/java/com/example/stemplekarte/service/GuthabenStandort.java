package com.example.stemplekarte.service;

import com.example.stemplekarte.model.GeoVorfall;
import com.example.stemplekarte.model.Shop;

/**
 * Guthaben am Scanner nur im Laden. Seit 17.12.2026 (Entscheidung des
 * Inhabers) der einzige Schutz gegen Geld aus dem Nichts: die Tagesgrenze je
 * Geraet und Laden ist weg. Wer einen Geraete-Zugang hat, aber nicht im Laden
 * steht, kann weder aufladen noch Gutscheine verkaufen.
 *
 * Dieselbe Pruefung wie beim Stempeln (GeoPruefung: 100 m um den Ladenort
 * oder einen geltenden weiteren Ort, nur Breite und Laenge, ohne Genauigkeit
 * und Zeitstempel). Ausnahme nur vom Admin (Shop.isGeoBefreit: Demo, App-Test).
 * Strenger als StandortPflicht.darfScannen: ohne Ladenort gibt es keine Frist.
 *
 * Gilt fuer jede Buchung am Scanner (auch Abbuchen und Zuruecknehmen, wie seit
 * dem Start des Guthabens), nicht fuers Nachsehen (Stand, Verlauf, Info).
 *
 * 403 mit code (GlobalExceptionHandler), wie die Standort-Sperre beim Stempeln:
 * der Scanner zeigt den Text in seiner Sprache. Geprueft wird vor dem
 * Vorgangs-Schluessel: abgelehnt heisst nichts gebucht, derselbe Schluessel
 * geht spaeter im Laden noch.
 */
public class GuthabenStandort extends RuntimeException {

    public enum Grund {
        /** Der Laden hat keinen Standort im Profil. */
        KEIN_LADENSTANDORT,
        /** Das Geraet hat keinen Standort geschickt. */
        KEIN_STANDORT,
        /** Mehr als GeoPruefung.RADIUS_METER vom Laden weg. */
        ZU_WEIT_WEG
    }

    private final Grund grund;
    private final Long entfernungMeter;

    GuthabenStandort(Grund grund, Long entfernungMeter) {
        super(text(grund, entfernungMeter));
        this.grund = grund;
        this.entfernungMeter = entfernungMeter;
    }

    public Grund getGrund() { return grund; }

    /** Nur bei ZU_WEIT_WEG, sonst null. */
    public Long getEntfernungMeter() { return entfernungMeter; }

    /** Wirft, wenn das Geraet hier kein Guthaben buchen darf. */
    public static void pruefe(Shop shop, GeoPruefung geo, Double lat, Double lon) {
        if (shop.isGeoBefreit()) return;
        if (!StandortPflicht.hatStandort(shop)) throw new GuthabenStandort(Grund.KEIN_LADENSTANDORT, null);
        GeoPruefung.Ergebnis e = geo.ort(shop, lat, lon);
        if (e.imLaden()) return;
        throw e.art() == GeoVorfall.Art.WEIT_WEG ? new GuthabenStandort(Grund.ZU_WEIT_WEG, e.distanzMeter())
                : new GuthabenStandort(Grund.KEIN_STANDORT, null);
    }

    static String text(Grund grund, Long meter) {
        return switch (grund) {
            // Wie beim Stempeln: das Personal kann den Ort nicht selbst setzen.
            case KEIN_LADENSTANDORT -> StandortPflicht.sperrText();
            case KEIN_STANDORT -> "Abgelehnt: Das Gerät hat keinen Standort geschickt. Guthaben buchen geht nur im Laden. "
                    + "Standort erlauben und erneut versuchen.";
            case ZU_WEIT_WEG -> "Abgelehnt: Das Gerät ist rund " + meter + " m vom Laden entfernt. "
                    + "Guthaben buchen geht nur im Laden.";
        };
    }
}
