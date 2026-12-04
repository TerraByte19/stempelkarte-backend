package com.example.stemplekarte.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Text einer Mitteilung an die Laeden: Zeilenumbrueche bleiben (der Balken
 * zeigt sie), unsichtbare Steuerzeichen fliegen raus, Raender werden
 * abgeschnitten. HTML bleibt stehen - es wird beim Anzeigen als Text
 * gesetzt, nicht hier "repariert".
 */
class LadenMitteilungTextTest {

    @Test
    void zeilenumbruecheBleiben_steuerzeichenNicht() {
        assertThat(LadenMitteilungService.saeubern("  Zeile 1\r\nZeile 2\rZeile 3\u0007\u0000  "))
                .isEqualTo("Zeile 1\nZeile 2\nZeile 3");
    }

    @Test
    void htmlBleibtUnveraendert() {
        assertThat(LadenMitteilungService.saeubern("<b>fett</b> & Co")).isEqualTo("<b>fett</b> & Co");
    }

    @Test
    void nullWirdLeer() {
        assertThat(LadenMitteilungService.saeubern(null)).isEmpty();
    }
}
