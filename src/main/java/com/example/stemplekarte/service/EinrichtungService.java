package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.wallet.GoogleWalletService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;

/**
 * Einrichtungs-Assistent nach der Selbst-Anmeldung: Adresse, Branche,
 * Logo, Stempel, Praemie, Farben (Spec docs/specs/2026-12-07-selbst-anmeldung-design.md).
 *
 * <p>Der Assistent arbeitet an EINER Karte: der ersten aktiven Stempelkarte
 * des Ladens. Gibt es keine, legt er sie aus der Vorlage der Branche an.
 * So entsteht keine zweite Karte, wenn der Laden einen Schritt zurueckgeht
 * und die Branche wechselt.
 *
 * <p>Am Ende hat jeder Laden eine Karte: wer die Branche ueberspringt,
 * bekommt die neutrale Vorlage, und fertig() legt sie notfalls noch an
 * (aeltere App, Laeden von vor der Umstellung). Ohne Karte gaebe es keinen
 * QR-Code fuer den Aushang.
 *
 * <p>Die Adresse ist Pflicht, weil sie auch der Standort fuer die
 * Geo-Pruefung ist: ein neuer Laden darf ohne Standort nicht scannen
 * (StandortPflicht). Wird die Adresse gefunden, ist das gleich erledigt.
 *
 * <p>Aendern nur, solange der Assistent offen ist (Shop#isAssistentOffen),
 * sonst 409. Vorher ging PUT /karte fuer jeden Laden zu jeder Zeit - eine
 * Branchen-Vorlage haette Name, Stempelzahl und Farben einer laufenden
 * Karte ueberschrieben, die Kunden schon in der Wallet haben.
 */
@Service
public class EinrichtungService {

    private static final Logger log = LoggerFactory.getLogger(EinrichtungService.class);

    public static final int PRAEMIE_MAX = 25;      // wie das Feld im Karten-Editor
    public static final int STEMPEL_MIN = 1;
    public static final int STEMPEL_MAX = 100;     // wie StampDesignController.updateCardInfo
    private static final String FARBE = "#[0-9A-Fa-f]{6}";

    private final ShopRepository shops;
    private final CardRepository karten;
    private final Geocoder geocoder;
    // Nominatim erlaubt eine Anfrage je Sekunde fuer alle zusammen.
    private final Drossel suchenJeLaden = new Drossel(10, Duration.ofMinutes(10));

    @Autowired(required = false)
    private GoogleWalletService googleWallet;
    @Autowired(required = false)
    private OriginalBilder originalBilder;
    // Fehlt (Tests ohne Kontext): Inhaber nie Pflicht, wie heute.
    @Autowired(required = false)
    private AgbService agb;

    public EinrichtungService(ShopRepository shops, CardRepository karten, Geocoder geocoder) {
        this.shops = shops;
        this.karten = karten;
        this.geocoder = geocoder;
    }

    /** Ergebnis von "Adresse speichern". anzeige = was die Ortssuche gefunden hat. */
    public record AdressErgebnis(String adresse, boolean standortGefunden, String anzeige, String inhaber) {}

    /** Eingaben des Assistenten fuer die Karte. null = nicht aendern. */
    public record KartenWunsch(String branche, Integer rewardThreshold, String rewardText,
                               String colorBackground, String colorForeground, String colorLabel,
                               Boolean logoUebernehmen) {}

    // ── Stand ───────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Map<String, Object> stand(String shopId) {
        Shop shop = laden(shopId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("selbstAngemeldet", shop.getSelbstAngemeldetAm() != null);
        m.put("selbstAngemeldetAm", shop.getSelbstAngemeldetAm() != null ? shop.getSelbstAngemeldetAm().toString() : null);
        m.put("assistentOffen", shop.isAssistentOffen());
        m.put("adresse", shop.getAdresse());
        m.put("inhaber", shop.getInhaber());
        // Inhaber Pflicht erst, wenn die Zustimmung scharf ist (AGB_VERSION und
        // AVV_VERSION gesetzt). Vorher fragt der Assistent ihn nicht ab.
        m.put("inhaberPflicht", inhaberPflicht());
        m.put("branche", shop.getBranche());
        m.put("standortGesetzt", StandortPflicht.hatStandort(shop));
        m.put("logoUrl", shop.getLogoUrl() != null ? shop.getLogoUrl() : "");
        m.put("karte", assistentenKarte(shop).map(EinrichtungService::karteAlsMap).orElse(null));
        List<Map<String, Object>> vorlagen = new ArrayList<>();
        for (KartenVorlage v : KartenVorlage.values()) vorlagen.add(vorlageAlsMap(v));
        m.put("vorlagen", vorlagen);
        return m;
    }

    // ── Schritt 1: Adresse ──────────────────────────────────────────────

    /** Ohne Inhaber: wie eine aeltere App, die das Feld noch nicht kennt. */
    public AdressErgebnis adresse(String shopId, String strasse, String plz, String ort, Instant jetzt) {
        return adresse(shopId, strasse, plz, ort, null, jetzt);
    }

    /**
     * Schritt 1. Der Inhaber steht hier, weil der AVV den Laden mit Inhaber
     * und Anschrift bestimmen muss, und zwar vor der ersten Karte
     * (Rechtspruefung Frage 3). Leer = nicht aendern: eine aeltere App
     * schickt ihn nicht, und die soll den Schritt nicht verlieren.
     */
    @Transactional
    public AdressErgebnis adresse(String shopId, String strasse, String plz, String ort, String inhaber, Instant jetzt) {
        String adresse = LadenAngaben.adresse(strasse, plz, ort);
        String name = LadenAngaben.sauber(inhaber).isEmpty() ? null : LadenAngaben.inhaber(inhaber);
        Shop shop = laden(shopId);
        pruefeOffen(shop);
        try {
            suchenJeLaden.pruefe(shopId, jetzt);
        } catch (IllegalArgumentException e) {
            // 429 statt 400: das Frontend sagt dann "warte ein paar Minuten"
            // statt "Das hat nicht geklappt".
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, Drossel.TEXT);
        }

        shop.setAdresse(adresse);
        if (name != null) shop.setInhaber(name);
        Optional<Geocoder.Punkt> punkt = geocoder.suche(adresse);
        // Nicht gefunden: einen schon gesetzten Standort NICHT loeschen.
        punkt.ifPresent(pt -> shop.updateLockScreen(null, pt.latitude(), pt.longitude()));
        shops.save(shop);
        log.info("[EINRICHTUNG] Laden {} Adresse gespeichert, Standort gefunden={}", shopId, punkt.isPresent());
        return new AdressErgebnis(adresse, punkt.isPresent(), punkt.map(Geocoder.Punkt::anzeige).orElse(null),
                shop.getInhaber());
    }

    // ── Schritte 2 bis 6: Karte ─────────────────────────────────────────

    /**
     * Karte des Assistenten anlegen oder aendern. Neue Branche = Vorlage neu
     * anwenden. Farben gehen auch an den Laden (Mails, spaetere Karten).
     */
    @Transactional
    public Map<String, Object> karte(String shopId, KartenWunsch w) {
        KartenVorlage neueBranche = null;
        if (w.branche() != null && !w.branche().isBlank()) {
            neueBranche = KartenVorlage.von(w.branche());
            if (neueBranche == null) throw new IllegalArgumentException("Unbekannte Branche");
        }
        if (w.rewardThreshold() != null
                && (w.rewardThreshold() < STEMPEL_MIN || w.rewardThreshold() > STEMPEL_MAX)) {
            throw new IllegalArgumentException("Stempelzahl muss zwischen " + STEMPEL_MIN + " und " + STEMPEL_MAX + " liegen");
        }
        String praemie = null;
        if (w.rewardText() != null) {
            praemie = w.rewardText().replaceAll("\\p{Cntrl}", " ").strip();
            if (praemie.isEmpty() || praemie.length() > PRAEMIE_MAX) {
                throw new IllegalArgumentException("Die Prämie muss 1 bis " + PRAEMIE_MAX + " Zeichen haben");
            }
        }
        for (String f : new String[]{w.colorBackground(), w.colorForeground(), w.colorLabel()}) {
            if (f != null && !f.strip().matches(FARBE)) {
                throw new IllegalArgumentException("Farbe muss im Format #RRGGBB sein");
            }
        }

        // Mit Zeilensperre am Laden: zwei gleichzeitige PUT /karte (Doppelklick,
        // zwei Tabs) sahen sonst beide "noch keine Karte" und legten zwei an.
        // Der zweite wartet jetzt und findet die Karte des ersten.
        Shop shop = mitSperre(shopId);
        pruefeOffen(shop);
        Optional<Card> vorhanden = assistentenKarte(shop);
        Card karte;
        if (neueBranche != null) shop.setBranche(neueBranche.name());
        if (vorhanden.isEmpty()) {
            KartenVorlage v = vorlageVon(shop);
            karte = neueKarte(shop, v);
        } else {
            karte = vorhanden.get();
            if (neueBranche != null) vorlageAnwenden(karte, shop, neueBranche);
        }

        if (w.rewardThreshold() != null) karte.setRewardThreshold(w.rewardThreshold());
        if (praemie != null) karte.setRewardText(praemie);
        String bg = strip(w.colorBackground());
        String fg = strip(w.colorForeground());
        String label = strip(w.colorLabel());
        karte.updateColors(bg, fg, label);
        shop.update(null, null, bg, fg, label);
        String logoOriginalAlt = karte.getLogoOriginalUrl();
        if (Boolean.TRUE.equals(w.logoUebernehmen()) && shop.getLogoUrl() != null && !shop.getLogoUrl().isBlank()) {
            karte.setLogoUrl(shop.getLogoUrl());
            karte.setLogoOriginalUrl(shop.getLogoOriginalUrl());
        }
        shops.save(shop);
        karten.save(karte);
        // Hatte die Karte ein eigenes Original, braucht es jetzt keiner mehr.
        if (originalBilder != null) originalBilder.aufraeumen(shop, logoOriginalAlt);
        if (vorhanden.isPresent() && googleWallet != null) {
            // Wie im Karten-Editor: gespeicherte Android-Karten zeigen sonst den alten Stand.
            googleWallet.refreshClassForCard(karte);
        }
        return karteAlsMap(karte);
    }

    // ── Abschluss ───────────────────────────────────────────────────────

    /**
     * Assistent fertig oder uebersprungen. Ohne Adresse nicht: die ist Pflicht.
     * Schon fertig: nichts zu tun (Doppelklick). Nie selbst angemeldet: 409.
     *
     * <p>Fehlt die Karte noch, entsteht sie hier aus der Vorlage. Mit
     * derselben Sperre wie karte(): zwei Klicks auf "Fertig" oder ein noch
     * laufendes PUT /karte legen sonst zwei Karten an.
     */
    @Transactional
    public void fertig(String shopId, Instant jetzt) {
        Shop shop = mitSperre(shopId);
        if (shop.getEinrichtungFertigAm() != null) return;
        pruefeOffen(shop);
        if (shop.getAdresse() == null || shop.getAdresse().isBlank()) {
            throw new IllegalArgumentException("Bitte trag zuerst die Adresse deines Ladens ein.");
        }
        // Erst mit scharfer Zustimmung: die App-Store-Version hat kein
        // Inhaber-Feld und darf neue Laeden heute nicht blockieren.
        if (inhaberPflicht() && (shop.getInhaber() == null || shop.getInhaber().isBlank())) {
            throw new IllegalArgumentException("Bitte trag zuerst den Inhaber deines Ladens ein (Vor- und Nachname).");
        }
        boolean karteFehlt = assistentenKarte(shop).isEmpty();
        if (karteFehlt) karten.save(neueKarte(shop, vorlageVon(shop)));
        shop.setEinrichtungFertigAm(jetzt);
        shops.save(shop);
        log.info("[EINRICHTUNG] Laden {} Assistent abgeschlossen, Karte angelegt={}", shopId, karteFehlt);
    }

    // ── intern ──────────────────────────────────────────────────────────

    /** Inhaber Pflicht? Nur wenn beide Fassungen (AGB_VERSION, AVV_VERSION) gesetzt sind. */
    boolean inhaberPflicht() {
        return agb != null && agb.fassungenGesetzt();
    }

    private static void pruefeOffen(Shop shop) {
        if (!shop.isAssistentOffen()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Die Einrichtung ist schon abgeschlossen. Ändern kannst du alles im Dashboard.");
        }
    }

    private Shop laden(String shopId) {
        return shops.findById(shopId).orElseThrow(() -> new NoSuchElementException("Shop nicht gefunden"));
    }

    private Shop mitSperre(String shopId) {
        return shops.ladeMitSperre(shopId).orElseThrow(() -> new NoSuchElementException("Shop nicht gefunden"));
    }

    /** Erste aktive Stempelkarte (aelteste zuerst). */
    Optional<Card> assistentenKarte(Shop shop) {
        return karten.findByShopAndActiveTrue(shop).stream()
                .filter(Card::isStamp)
                .min(Comparator.comparing(Card::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())));
    }

    /** Vorlage der gespeicherten Branche, ohne Branche die neutrale. */
    private static KartenVorlage vorlageVon(Shop shop) {
        KartenVorlage v = KartenVorlage.von(shop.getBranche());
        return v != null ? v : KartenVorlage.SONSTIGES;
    }

    private static Card neueKarte(Shop shop, KartenVorlage v) {
        Card karte = Card.create(shop, v.kartenName, v.kartenName, v.stempel, v.praemie);
        vorlageAnwenden(karte, shop, v);
        return karte;
    }

    private static void vorlageAnwenden(Card karte, Shop shop, KartenVorlage v) {
        karte.setName(v.kartenName);
        karte.setRewardThreshold(v.stempel);
        karte.setRewardText(v.praemie);
        karte.updateColors(v.hintergrund, v.schrift, v.akzent);
        // "grid": nur dann sind die Stempel ueberhaupt auf der Karte zu sehen,
        // sonst steht da eine Zahl und das Symbol bleibt unsichtbar.
        // Ein eigenes Stempelbild bleibt beim Wechsel der Branche, wie das Logo.
        karte.updateDesign("grid", hatEigenesStempelbild(karte) ? null : "preset", v.stempelSymbol, v.stempelFarbe, null);
        shop.update(null, null, v.hintergrund, v.schrift, v.akzent);
    }

    private static boolean hatEigenesStempelbild(Card karte) {
        return "upload".equals(karte.getStampIconType()) && !karte.getStampIconListe().isEmpty();
    }

    private static String strip(String s) {
        return s == null ? null : s.strip();
    }

    static Map<String, Object> vorlageAlsMap(KartenVorlage v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("branche", v.name());
        m.put("name", v.kartenName);
        m.put("rewardThreshold", v.stempel);
        m.put("rewardText", v.praemie);
        m.put("colorBackground", v.hintergrund);
        m.put("colorForeground", v.schrift);
        m.put("colorLabel", v.akzent);
        m.put("stampPreset", v.stempelSymbol);
        return m;
    }

    static Map<String, Object> karteAlsMap(Card c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.getId());
        m.put("name", c.getName());
        m.put("rewardThreshold", c.getRewardThreshold());
        m.put("rewardText", c.getRewardText());
        m.put("colorBackground", c.getColorBackground());
        m.put("colorForeground", c.getColorForeground());
        m.put("colorLabel", c.getColorLabel());
        // Eigenes Stempelbild: ohne diese Felder zeigt die Vorschau nach dem
        // Neuladen wieder das Symbol.
        m.put("stampIconType", c.getStampIconType());
        m.put("stampIconUrl", c.getStampIconUrl() != null ? c.getStampIconUrl() : "");
        m.put("stampIconUrls", c.getStampIconListe());
        m.put("stampPreset", c.getStampPreset());
        m.put("stampColor", c.getStampColor());
        m.put("walletStyle", c.getWalletStyle());
        m.put("emptyStampStyle", c.getEmptyStampStyle());
        m.put("logoUrl", c.getLogoUrl() != null ? c.getLogoUrl() : "");
        return m;
    }
}
