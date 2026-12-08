package com.example.stemplekarte.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Rueckkehr von Stripe auf die Domain, auf der der Laden angemeldet ist.
 * Der Login steckt im localStorage - der gilt nur fuer genau eine Origin.
 * Kommt der Laden von www.stampit-app.de und Stripe schickt ihn auf die
 * erste Adresse aus FRONTEND_URL, ist er dort abgemeldet.
 *
 * Nur bekannte Origins: sonst waere der Aufruf eine offene Weiterleitung.
 */
class RueckkehrAdresseTest {

    private final RueckkehrAdresse adresse =
            new RueckkehrAdresse("https://app.test.invalid/, https://zwei.test.invalid");

    @Test
    void ohneHerkunft_ersteAdresseAusFrontendUrl() {
        assertThat(adresse.kanonisch()).isEqualTo("https://app.test.invalid");
        assertThat(adresse.basis(null, null)).isEqualTo("https://app.test.invalid");
        assertThat(adresse.basis("", " ")).isEqualTo("https://app.test.invalid");
        // Browser schicken "null" z. B. aus einer Datei oder einer Sandbox.
        assertThat(adresse.basis("null", null)).isEqualTo("https://app.test.invalid");
    }

    @Test
    void erlaubteOrigin_ausFrontendUrl_bleibt() {
        assertThat(adresse.basis("https://zwei.test.invalid", null)).isEqualTo("https://zwei.test.invalid");
        assertThat(adresse.basis("https://app.test.invalid", null)).isEqualTo("https://app.test.invalid");
        // Gross/klein spielt bei Schema und Host keine Rolle.
        assertThat(adresse.basis("HTTPS://Zwei.Test.Invalid", null)).isEqualTo("https://zwei.test.invalid");
    }

    @Test
    void websiteMitUndOhneWww_bleibt() {
        // Beide Adressen der Website liefern die App aus (Frontend: adressen.js WEBSITE_HOSTS).
        assertThat(adresse.basis("https://www.stampit-app.de", null)).isEqualTo("https://www.stampit-app.de");
        assertThat(adresse.basis("https://stampit-app.de", null)).isEqualTo("https://stampit-app.de");
    }

    @Test
    void fremdeOrigin_kanonischeAdresse() {
        for (String fremd : new String[]{
                "https://evil.test.invalid",
                "http://www.stampit-app.de",                 // nur https
                "https://karte.stampit-app.de",              // Kundenseite, keine App
                "https://irgendwas.vercel.app",              // CORS ja, Rueckkehr nein
                "https://www.stampit-app.de.evil.test",
                "https://www.stampit-app.de@evil.test",
                "https://www.stampit-app.de:8443",
                "capacitor://localhost",                     // Laden-App (iOS)
                "https://localhost",                         // Laden-App (Android)
                "javascript:alert(1)",
                "kein url",
        }) {
            assertThat(adresse.basis(fremd, null)).as(fremd).isEqualTo("https://app.test.invalid");
        }
    }

    @Test
    void ohneOrigin_zaehltDerReferer() {
        assertThat(adresse.basis(null, "https://www.stampit-app.de/profil?x=1"))
                .isEqualTo("https://www.stampit-app.de");
        assertThat(adresse.basis(null, "https://evil.test.invalid/profil"))
                .isEqualTo("https://app.test.invalid");
        // Die Origin geht vor, auch wenn der Referer etwas anderes sagt.
        assertThat(adresse.basis("https://zwei.test.invalid", "https://www.stampit-app.de/profil"))
                .isEqualTo("https://zwei.test.invalid");
        // Unbekannte Origin: kein Ausweichen auf den Referer.
        assertThat(adresse.basis("https://evil.test.invalid", "https://www.stampit-app.de/profil"))
                .isEqualTo("https://app.test.invalid");
    }

    @Test
    void einzelneAdresseOhneListe() {
        RueckkehrAdresse eine = new RueckkehrAdresse("https://app.test.invalid");
        assertThat(eine.kanonisch()).isEqualTo("https://app.test.invalid");
        assertThat(eine.basis("https://www.stampit-app.de", null)).isEqualTo("https://www.stampit-app.de");
    }
}
