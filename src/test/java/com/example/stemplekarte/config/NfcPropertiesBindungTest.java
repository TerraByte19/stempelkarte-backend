package com.example.stemplekarte.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AppProperties.Nfc hat seit dem eigenen Display-Schluessel zwei
 * Konstruktoren. Haelt fest, dass Spring weiter den vollen nimmt: mit
 * zwei Konstruktoren ohne @ConstructorBinding bindet Spring einen Record
 * nicht mehr, und NFC samt Selbst-Scan waere nach dem Deploy aus.
 * Ohne SELBST_SCAN_SECRET muss alles wie vorher laufen (Cookie-Geheimwert).
 */
class NfcPropertiesBindungTest {

    private static AppProperties.Nfc binden(Map<String, String> werte) {
        return new Binder(new MapConfigurationPropertySource(werte))
                .bind("stempelkarte.nfc", AppProperties.Nfc.class).get();
    }

    @Test
    void ohneEigenenSchluessel_allesWieVorher() {
        AppProperties.Nfc nfc = binden(Map.of(
                "stempelkarte.nfc.enabled", "true",
                "stempelkarte.nfc.cookie-secret", "cookie-geheim",
                "stempelkarte.nfc.cooldown-seconds", "120"));
        assertThat(nfc.enabled()).isTrue();
        assertThat(nfc.cookieSecret()).isEqualTo("cookie-geheim");
        assertThat(nfc.cooldownSeconds()).isEqualTo(120);
        assertThat(nfc.selbstScanSecret()).isNull();
        assertThat(nfc.selbstScanGeheimwert()).isEqualTo("cookie-geheim");
    }

    @Test
    void leererEigenerSchluessel_wieAusYml_nimmtCookieGeheimwert() {
        // application.yml setzt ${SELBST_SCAN_SECRET:} - ohne Variable also "".
        AppProperties.Nfc nfc = binden(Map.of(
                "stempelkarte.nfc.enabled", "true",
                "stempelkarte.nfc.cookie-secret", "cookie-geheim",
                "stempelkarte.nfc.selbst-scan-secret", ""));
        assertThat(nfc.selbstScanGeheimwert()).isEqualTo("cookie-geheim");
    }

    @Test
    void eigenerSchluessel_wirdGebunden() {
        AppProperties.Nfc nfc = binden(Map.of(
                "stempelkarte.nfc.enabled", "true",
                "stempelkarte.nfc.cookie-secret", "cookie-geheim",
                "stempelkarte.nfc.selbst-scan-secret", "display-geheim"));
        assertThat(nfc.cookieSecret()).isEqualTo("cookie-geheim");
        assertThat(nfc.selbstScanGeheimwert()).isEqualTo("display-geheim");
    }
}
