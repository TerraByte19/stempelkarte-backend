package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.NoSuchElementException;

/**
 * Die zwei Schalter der Guthabenkarte: GUTHABEN_AKTIV fuer alle und
 * Shop.guthabenAktiv je Laden. Beide muessen an sein, damit NEUES Geld auf
 * eine Karte kommt (Karte anlegen, aufladen, Gutschein ausstellen).
 *
 * Wer abbucht, nachsieht, zuruecknimmt oder einen Gutschein einloest, fragt
 * hier NICHT: das Geld gehoert den Kunden, und ein Schalter bei uns darf es
 * nicht einsperren.
 */
@Component
public class GuthabenSchalter {

    private final boolean aktiv;

    public GuthabenSchalter(@Value("${stempelkarte.guthaben.aktiv:false}") boolean aktiv) {
        this.aktiv = aktiv;
    }

    public boolean aktiv(Shop shop) {
        return aktiv && shop != null && shop.isGuthabenAktiv();
    }

    /**
     * Darf der Laden gerade Geld annehmen (aufladen, Gutschein verkaufen)?
     * Fuer Anzeigen; gebucht wird nur nach pruefeVerkauf, mit derselben Regel.
     */
    public boolean darfVerkaufen(Shop shop) {
        return aktiv(shop) && !TarifPruefung.testVorbei(shop, Instant.now());
    }

    /** 404 ohne Schalter, 402 nach der Testphase, bei offener Zahlung und nach dem Loeschantrag. */
    public void pruefeVerkauf(Shop shop) {
        pruefe(shop);
        TarifPruefung.pruefeTestphase(shop);
    }

    /** 404 wie eine unbekannte Adresse: ohne Schalter gibt es die Funktion fuer diesen Laden nicht. */
    public void pruefe(Shop shop) {
        if (!aktiv(shop)) throw new NoSuchElementException("Guthabenkarten sind für diesen Laden nicht eingeschaltet.");
    }
}
