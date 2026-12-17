package com.example.stemplekarte.service;

import com.example.stemplekarte.model.GeoVorfall;
import com.example.stemplekarte.model.Shop;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Prueft, ob ein Scan dort passiert ist, wo der Laden steht.
 *
 * <p>Der Ort des Ladens liegt schon in der Datenbank - er versorgt die
 * Ortsfelder im Wallet-Pass, damit die Karte auf dem Sperrbildschirm
 * auftaucht. Dieselben Koordinaten dienen hier als Mittelpunkt.
 *
 * <p>Seit 25.10.2026 ein harter Riegel: ohne Ort oder ausserhalb des
 * Radius wird gar nicht erst gestempelt. Vorher lief alles durch und wurde
 * nur gemeldet - wer die Ortsabfrage im Browser wegklickte, stempelte
 * trotzdem, und genau so wurde es umgangen. Der Radius ist grosszuegig,
 * weil ein Tablet ohne GPS ueber das WLAN schaetzt.
 *
 * <p>Seit 10.12.2026 wird ein abgelehnter Scan nicht mehr gespeichert
 * (Entscheidung des Inhabers): das Personal bekommt die Meldung, mehr nicht.
 * Auch im Log stehen weder Kasse noch Ort noch Entfernung.
 */
@Service
public class GeoPruefung {

    private static final Logger log = LoggerFactory.getLogger(GeoPruefung.class);

    /** Bis hierhin gilt ein Scan als "im Laden". Fest, nicht pro Laden waehlbar. */
    public static final long RADIUS_METER = 100;

    private static final double ERDRADIUS_METER = 6_371_000;

    // Weitere Orte. Null in Tests, die den Dienst von Hand bauen.
    private final com.example.stemplekarte.repository.ShopOrtRepository ortRepo;

    public GeoPruefung() {
        this(null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public GeoPruefung(com.example.stemplekarte.repository.ShopOrtRepository ortRepo) {
        this.ortRepo = ortRepo;
    }

    /**
     * Luftlinie zwischen zwei Punkten in Metern (Haversine).
     *
     * <p>Ohne Hoehe und ohne Erdabplattung - auf den paar hundert Metern,
     * um die es hier geht, liegt der Fehler im Zentimeterbereich und damit
     * weit unter dem, was ein Handy-GPS ohnehin schwankt.
     */
    public static long distanzMeter(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        // Unbrauchbare Koordinaten (NaN, unendlich) zaehlen als unendlich weit
        // weg. Math.round(NaN) waere 0 - und 0 Meter hiesse "im Laden".
        if (!Double.isFinite(c)) return Long.MAX_VALUE;
        return Math.round(ERDRADIUS_METER * c);
    }

    /**
     * Entscheidet, ob ein Scan auffaellt. Null heisst: alles in Ordnung,
     * der Scan darf durch.
     *
     * <p>Ohne hinterlegten Ladenort ist die Pruefung aus - sonst waere jeder
     * Scan jedes Ladens ohne Koordinaten ein Vorfall.
     */
    public static GeoVorfall.Art pruefe(Double ladenLat, Double ladenLon,
                                        Double scanLat, Double scanLon, long radiusMeter) {
        if (ladenLat == null || ladenLon == null) return null;
        if (scanLat == null || scanLon == null) return GeoVorfall.Art.OHNE_ORT;
        long distanz = distanzMeter(ladenLat, ladenLon, scanLat, scanLon);
        return distanz > radiusMeter ? GeoVorfall.Art.WEIT_WEG : null;
    }

    /**
     * Wo das Geraet steht, verglichen mit dem Laden. art null = im Laden
     * (oder der Laden hat keinen Ort, das prueft StandortPflicht).
     * distanzMeter nur bei WEIT_WEG.
     */
    public record Ergebnis(GeoVorfall.Art art, Long distanzMeter) {
        public boolean imLaden() { return art == null; }
    }

    /**
     * Entscheidet vor dem Stempel, ob der Scan durch darf. Null heisst ja,
     * sonst kommt der Text fuer das Personal zurueck.
     */
    public String sperre(Shop shop, String staffLabel, Double scanLat, Double scanLon) {
        Ergebnis e = ort(shop, scanLat, scanLon);
        if (e.imLaden()) return null;
        log.warn("[GEO] GESPERRT laden={} art={}", shop.getId(), e.art());
        return sperrText(e.art(), e.distanzMeter());
    }

    /**
     * Dieselbe Pruefung wie sperre, als Ergebnis statt Text. Hauptort plus
     * weitere Orte (ShopOrt): im Laden ist, wer bei IRGENDEINEM davon steht.
     * Gemeldet wird die Entfernung zum naechsten. Vom Admin befreit: weder
     * Ort noetig noch Entfernung geprueft.
     */
    public Ergebnis ort(Shop shop, Double scanLat, Double scanLon) {
        if (shop.isGeoBefreit()) return new Ergebnis(null, null);
        if (shop.getLatitude() == null || shop.getLongitude() == null) return new Ergebnis(null, null);
        if (scanLat == null || scanLon == null) return new Ergebnis(GeoVorfall.Art.OHNE_ORT, null);
        long naechster = distanzMeter(shop.getLatitude(), shop.getLongitude(), scanLat, scanLon);
        if (ortRepo != null && OrteService.erlaubt(shop) > 0) {
            // Nur die geltenden Orte zaehlen (gleiche Regel wie im Pass):
            // vom Tarif erlaubt, bei Ketten eingeschaltet.
            for (com.example.stemplekarte.model.ShopOrt o
                    : OrteService.geltende(shop, ortRepo.findByShopOrderByCreatedAtAsc(shop))) {
                naechster = Math.min(naechster, distanzMeter(o.getLatitude(), o.getLongitude(), scanLat, scanLon));
            }
        }
        return naechster > RADIUS_METER ? new Ergebnis(GeoVorfall.Art.WEIT_WEG, naechster) : new Ergebnis(null, null);
    }

    public static String sperrText(GeoVorfall.Art art, Long distanz) {
        if (art == GeoVorfall.Art.WEIT_WEG) {
            return "Scan abgelehnt: Das Gerät ist rund " + distanz + " m vom Laden entfernt. "
                    + "Gescannt werden kann nur im Laden.";
        }
        return "Scan abgelehnt: Das Gerät hat keinen Standort geschickt. "
                + "Standort für diese Seite erlauben und erneut scannen.";
    }
}
