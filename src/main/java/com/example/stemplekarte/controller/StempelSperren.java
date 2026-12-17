package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopOrt;
import com.example.stemplekarte.repository.ShopOrtRepository;
import com.example.stemplekarte.service.OrteService;
import com.example.stemplekarte.service.StandortPflicht;
import com.example.stemplekarte.service.TarifPruefung;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.Optional;

/**
 * Sperren, an denen ein Stempel ohne Personal scheitert: NFC-Tippen
 * (NfcController) und Selbst-Scan (SelbstScanController). Dieselben Regeln
 * wie am Scanner.
 *
 * <p>Zwei Teile, weil der NFC-Weg dazwischen noch die gesperrte NFC-Karte
 * prueft: erst der Laden (aktiv, Testphase, Standort), dann die Filiale
 * (Kette: Karte gilt dort, Filiale eingeschaltet).
 *
 * <p>Die Kundentexte liegen in i18n/Texts (Schluessel nfc.*), die Seite baut
 * der Aufrufer in der Sprache des Kunden.
 */
final class StempelSperren {

    private static final Logger log = LoggerFactory.getLogger(StempelSperren.class);

    /** Titel- und Text-Schluessel der Sperrseite. */
    record Grund(String titelKey, String textKey) {}

    private StempelSperren() {}

    /** Alles zusammen, fuer Wege ohne eigene Zwischenpruefung (Selbst-Scan). */
    static Optional<Grund> pruefe(Shop shop, Card card, String ortId, Instant jetzt,
                                  ShopOrtRepository orte, String quelle) {
        Optional<Grund> g = laden(shop, card, jetzt, quelle);
        return g.isPresent() ? g : filiale(shop, card, ortId, orte, quelle);
    }

    /** Laden oder Karte pausiert, Testphase vorbei, Standort fehlt. */
    static Optional<Grund> laden(Shop shop, Card card, Instant jetzt, String quelle) {
        if (!card.isActive() || !shop.isActive()) {
            return Optional.of(new Grund("nfc.inactive_title", "nfc.shop_paused_text"));
        }
        // Testphase vorbei: der Scanner ist gesperrt, also auch dieser Weg.
        if (TarifPruefung.testVorbei(shop, jetzt)) {
            log.warn("[{}] GESPERRT laden={} grund=testphase_vorbei", quelle, shop.getId());
            return Optional.of(new Grund("nfc.blocked_title", "nfc.shop_paused_text"));
        }
        if (!StandortPflicht.darfScannen(shop, jetzt)) {
            log.warn("[{}] GESPERRT laden={} grund=kein_standort", quelle, shop.getId());
            // Deutsch gleich StandortPflicht.sperrText() (NfcStempelTest prueft das).
            return Optional.of(new Grund("nfc.blocked_title", "nfc.no_location_text"));
        }
        return Optional.empty();
    }

    /**
     * Kette: dieselben Regeln wie am Scanner - die Karte muss in der Filiale
     * gelten, und die Filiale muss eingeschaltet sein. ortId null = Hauptstandort.
     */
    static Optional<Grund> filiale(Shop shop, Card card, String ortId, ShopOrtRepository orte, String quelle) {
        if (!OrteService.kette(shop)) return Optional.empty();
        if (!card.giltIn(ortId)) {
            log.warn("[{}] GESPERRT laden={} grund=karte_gilt_nicht ort={}", quelle, shop.getId(), ortId);
            // Deutsch gleich KartenGeltung.GILT_NICHT (NfcStempelTest prueft das).
            return Optional.of(new Grund("nfc.wrong_branch_title", "nfc.wrong_branch_text"));
        }
        boolean filialeAn = ortId == null
                ? shop.isHauptIstFiliale()
                : orte != null && orte.findById(ortId).map(ShopOrt::isAktiv).orElse(false);
        if (!filialeAn) {
            log.warn("[{}] GESPERRT laden={} grund=filiale_aus ort={}", quelle, shop.getId(), ortId);
            return Optional.of(new Grund("nfc.blocked_title", "nfc.branch_off_text"));
        }
        return Optional.empty();
    }
}
