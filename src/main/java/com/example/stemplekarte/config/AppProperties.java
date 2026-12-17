package com.example.stemplekarte.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

@ConfigurationProperties(prefix = "stempelkarte")
public record AppProperties(
        int rewardThreshold,
        String baseUrl,
        Apple apple,
        Google google,
        Apns apns,
        Nfc nfc
) {
    public record Apple(
            String passTypeIdentifier,
            String teamIdentifier,
            String organizationName,
            String certPath,
            String certPassword,
            String wwdrCertPath,
            String templatePath,
            String authSecret
    ) {}

    public record Google(
            String issuerId,
            String classSuffix,
            String serviceAccountPath
    ) {}

    /**
     * NFC-Karte am Tresen.
     *
     * @param cookieSecret   signiert das Kunden-Cookie. Wird er geaendert,
     *                       sind alle Cookies ungueltig und die Kunden
     *                       muessen ihre Karte einmal wieder oeffnen.
     * @param cooldownSeconds Mindestabstand zwischen zwei Stempeln desselben
     *                        Kunden auf derselben Karte.
     * @param selbstScanSecret signiert den wechselnden QR-Code des
     *                        Scan-Displays (SELBST_SCAN_SECRET). Optional:
     *                        leer heisst wie bisher cookieSecret, damit sich
     *                        beim Deploy ohne neue Variable nichts aendert.
     *                        Gesetzt, kann man den Display-Schluessel tauschen,
     *                        ohne alle Kunden-Cookies ungueltig zu machen.
     */
    public record Nfc(
            boolean enabled,
            String cookieSecret,
            int cooldownSeconds,
            String selbstScanSecret
    ) {
        // Spring soll den vollen Konstruktor nehmen; der kurze ist fuer Tests
        // und aeltere Aufrufer, die den Display-Schluessel nicht kennen.
        @ConstructorBinding
        public Nfc {}

        public Nfc(boolean enabled, String cookieSecret, int cooldownSeconds) {
            this(enabled, cookieSecret, cooldownSeconds, null);
        }

        /** Schluessel fuer SelbstScanCode: der eigene, sonst wie bisher cookieSecret. */
        public String selbstScanGeheimwert() {
            return selbstScanSecret != null && !selbstScanSecret.isBlank() ? selbstScanSecret : cookieSecret;
        }
    }

    public record Apns(
            boolean enabled,
            String keyId,
            String teamId,
            String authKeyPath,
            boolean useSandbox
    ) {}
}