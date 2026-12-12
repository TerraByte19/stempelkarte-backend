package com.example.stemplekarte.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Datenschutzerklaerung: im Log stehen E-Mail-Adressen nur gekuerzt
 * ("a***@gmail.com"). Vorher schrieb EmailService jede Adresse voll hin,
 * bei Fehlern zusaetzlich in der Meldung des Mailservers.
 */
class LogMaskeTest {

    @Test
    void adresse_erstesZeichenSterneDomain() {
        assertThat(LogMaske.mail("anna.schmidt@gmail.com")).isEqualTo("a***@gmail.com");
        assertThat(LogMaske.mail(" x@y.de ")).isEqualTo("x***@y.de");
        assertThat(LogMaske.mail("kein-at")).isEqualTo("***");
        assertThat(LogMaske.mail("@nur-domain.de")).isEqualTo("***");
        assertThat(LogMaske.mail(null)).isEqualTo("-");
        assertThat(LogMaske.mail("")).isEqualTo("-");
    }

    @Test
    void freierText_jedeAdresseGekuerzt() {
        assertThat(LogMaske.text("550 5.1.1 <max.muster@web.de>: Recipient address rejected; cc bob@firma.co.uk"))
                .isEqualTo("550 5.1.1 <m***@web.de>: Recipient address rejected; cc b***@firma.co.uk");
        assertThat(LogMaske.text("Connection refused")).isEqualTo("Connection refused");
        assertThat(LogMaske.text(null)).isNull();
    }
}
