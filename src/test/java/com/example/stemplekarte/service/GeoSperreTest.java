package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Ohne Ort oder ausserhalb des Ladens wird nicht gestempelt. Vorher lief
 * der Scan durch, wenn man die Ortsabfrage im Browser wegklickte.
 */
@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
class GeoSperreTest {

    private static final double LAT = 52.5163, LON = 13.3777;

    private final GeoPruefung pruefung = new GeoPruefung();

    private Shop laden() {
        Shop shop = mock(Shop.class);
        when(shop.getId()).thenReturn("SHOP-1");
        when(shop.getLatitude()).thenReturn(LAT);
        when(shop.getLongitude()).thenReturn(LON);
        return shop;
    }

    @Test
    void imLadenDarfDurch() {
        assertThat(pruefung.sperre(laden(), "Kasse 1", LAT + 0.0005, LON)).isNull();
    }

    @Test
    void ohneOrtWirdGesperrt() {
        assertThat(pruefung.sperre(laden(), "Kasse 1", null, null)).contains("keinen Standort");
    }

    @Test
    void weitWegWirdGesperrt() {
        // Berliner Dom, gut 1,5 km vom Tor.
        assertThat(pruefung.sperre(laden(), "Kasse 1", 52.5190, 13.4010)).contains("vom Laden entfernt");
    }

    /** Vom Admin befreit: weder ohne Ort noch weit weg wird gesperrt. */
    @Test
    void befreiterLadenScanntUeberall() {
        Shop shop = laden();
        when(shop.isGeoBefreit()).thenReturn(true);
        assertThat(pruefung.sperre(shop, "Kasse 1", null, null)).isNull();
        assertThat(pruefung.sperre(shop, "Kasse 1", 52.5190, 13.4010)).isNull();
    }

    @Test
    void befreiterLadenBrauchtKeinenStandort() {
        Shop shop = mock(Shop.class);
        when(shop.isGeoBefreit()).thenReturn(true);
        when(shop.getCreatedAt()).thenReturn(java.time.Instant.now());
        assertThat(StandortPflicht.darfScannen(shop, java.time.Instant.now())).isTrue();
    }

    /** Seit 10.12.2026 wird ein abgelehnter Scan nicht gespeichert, auch nicht im Log. */
    @Test
    void abgelehnterScan_hinterlaesstWederOrtNochKasse(
            org.springframework.boot.test.system.CapturedOutput log) {
        String text = pruefung.sperre(laden(), "Kasse Erika", 52.5190, 13.4010);
        // Meldung unveraendert, mit Entfernung.
        assertThat(text).isEqualTo("Scan abgelehnt: Das Gerät ist rund "
                + GeoPruefung.distanzMeter(LAT, LON, 52.5190, 13.4010) + " m vom Laden entfernt. "
                + "Gescannt werden kann nur im Laden.");
        assertThat(log.getAll()).contains("[GEO] GESPERRT laden=SHOP-1")
                .doesNotContain("Erika").doesNotContain("52.519").doesNotContain("13.401");
    }
}
