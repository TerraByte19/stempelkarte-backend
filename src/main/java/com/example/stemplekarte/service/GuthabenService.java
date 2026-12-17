package com.example.stemplekarte.service;

import com.example.stemplekarte.config.KundenLink;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Farbe;
import com.example.stemplekarte.model.GuthabenArt;
import com.example.stemplekarte.model.GuthabenBuchung;
import com.example.stemplekarte.model.GuthabenEreignis;
import com.example.stemplekarte.model.GuthabenEreignisArt;
import com.example.stemplekarte.model.GuthabenKonto;
import com.example.stemplekarte.model.Gutschein;
import com.example.stemplekarte.model.ScanLog;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.GuthabenBuchungRepository;
import com.example.stemplekarte.repository.GuthabenEreignisRepository;
import com.example.stemplekarte.repository.GuthabenErsetzungRepository;
import com.example.stemplekarte.repository.GuthabenKontoRepository;
import com.example.stemplekarte.repository.GutscheinRepository;
import com.example.stemplekarte.repository.ScanLogRepository;
import com.example.stemplekarte.repository.ShopRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Geld auf Guthabenkarten: Stand, aufladen, abbuchen, zuruecknehmen. Die
 * einzige Stelle, die GuthabenKonto schreibt (auch der GutscheinService geht
 * hier durch).
 *
 * Jede Buchung laeuft gleich ab: Karte und Laden pruefen, Zeile des Kontos
 * sperren, Vorgangs-Schluessel nachschlagen, Grenzen pruefen, Buchung und
 * Stand zusammen schreiben. Nach dem Commit kommen Wallet-Push und
 * Besuchs-Protokoll. Die Reihenfolge ist Absicht:
 * - Erst sperren, dann laden: sonst rechnet die zweite Kasse mit dem Stand
 *   von vor der ersten.
 * - Der Schluessel kommt VOR Schalter, Testphase und Grenzen: ging nur die
 *   Antwort verloren, muss die Wiederholung das Ergebnis zeigen und nicht
 *   "gesperrt" - sonst glaubt die Kasse, es sei nicht gebucht.
 *
 * Wo neues Geld entsteht oder zurueckkommt (aufladen, zuruecknehmen), wird
 * vorher die Zeile des Ladens gesperrt. Das Loeschen des Ladens und das
 * Loeschen der Karte halten dieselbe Sperre, waehrend sie "offenes
 * Guthaben = 0" pruefen - ohne sie rutschte eine Aufladung dazwischen.
 * Reihenfolge immer Laden, Gutschein, Konto, Kundenkarte.
 *
 * Keine @Transactional hier, siehe GuthabenTx.
 */
@Service
public class GuthabenService {

    private static final Logger log = LoggerFactory.getLogger(GuthabenService.class);
    static final int SEITE = 50;
    private static final int VERLAUF = 10;

    private final CustomerCardRepository kundenkarten;
    private final CustomerRepository kunden;
    private final CardRepository karten;
    private final ShopRepository laeden;
    private final GuthabenKontoRepository konten;
    private final GuthabenBuchungRepository buchungen;
    private final GutscheinRepository gutscheine;
    private final GuthabenErsetzungRepository ersetzungen;
    private final ScanLogRepository scanLogs;
    private final GuthabenSchalter schalter;
    private final GuthabenTagesgrenze tagesgrenze;
    private final GuthabenVerlauf verlauf;
    private final GuthabenAuffaellig auffaellig;
    private final GuthabenEreignisRepository ereignisse;
    private final GuthabenTx tx;
    // Erst beim Melden aufgeloest: die Wallet-Dienste lesen ihrerseits den Stand hier.
    private final ObjectProvider<GuthabenMeldung> meldungen;

    @Autowired(required = false)
    private WebhookService webhooks;

    @Value("${stempelkarte.base-url:}")
    private String baseUrl;

    // Geratene Zahlcodes. 2^256 Moeglichkeiten erraet keiner, aber ein Geraet,
    // das es versucht, soll nicht unbegrenzt fragen duerfen. Je Geraet und
    // nicht je IP: im Laden teilen sich alle eine Adresse.
    private final Drossel falscheCodes = new Drossel(20, Duration.ofMinutes(10));

    private Clock uhr = Clock.systemUTC();

    public GuthabenService(CustomerCardRepository kundenkarten, CustomerRepository kunden, CardRepository karten,
                           ShopRepository laeden, GuthabenKontoRepository konten,
                           GuthabenBuchungRepository buchungen, GutscheinRepository gutscheine,
                           GuthabenErsetzungRepository ersetzungen,
                           ScanLogRepository scanLogs, GuthabenSchalter schalter,
                           GuthabenTagesgrenze tagesgrenze, GuthabenVerlauf verlauf, GuthabenAuffaellig auffaellig,
                           GuthabenEreignisRepository ereignisse, GuthabenTx tx,
                           ObjectProvider<GuthabenMeldung> meldungen) {
        this.kundenkarten = kundenkarten;
        this.kunden = kunden;
        this.karten = karten;
        this.laeden = laeden;
        this.konten = konten;
        this.buchungen = buchungen;
        this.gutscheine = gutscheine;
        this.ersetzungen = ersetzungen;
        this.scanLogs = scanLogs;
        this.schalter = schalter;
        this.tagesgrenze = tagesgrenze;
        this.verlauf = verlauf;
        this.auffaellig = auffaellig;
        this.ereignisse = ereignisse;
        this.tx = tx;
        this.meldungen = meldungen;
    }

    /** Fuer Tests: Monatsgrenze, 24-Stunden-Fristen, Ablauf. */
    void uhr(Clock uhr) { this.uhr = uhr; }

    Instant jetzt() { return uhr.instant(); }

    // ── Ein- und Ausgabe, bewusst ohne JPA-Entitaeten (siehe PointsService) ──

    /**
     * Wer an welchem Geraet bucht. label = Name des Zugangs, nie das Token.
     * ortId: fuers Protokoll, notfalls aus dem GPS geraten. filialeId: die
     * feste Filiale des Geraets; nur sie entscheidet, ob die Karte hier gilt
     * (wie KartenGeltung). Beide null = Hauptstandort. geraet: Nummer fuer die
     * Tagesgrenze (StaffToken.getZaehlNummer).
     */
    public record Kasse(Shop shop, String label, String ortId, String filialeId, boolean aushilfe, String geraet) {}

    public record LetzteBuchung(String id, String art, long deltaCents, Instant createdAt, boolean stornierbar) {}

    /**
     * Antwort auf jeden Aufruf am Scanner. hinweis: nach einer Buchung die
     * Erinnerung an die Kasse. tagesRestCents: was dieses Geraet heute noch
     * verkaufen darf, in aufladbarCents schon eingerechnet.
     */
    public record GuthabenAntwort(String customerCardId, String customerName, String cardId, String cardName,
                                  long standCents, LocalDate gueltigBis, boolean abgelaufen,
                                  long aufladbarCents, boolean darfAufladen, String hinweis,
                                  LetzteBuchung letzteBuchung, long tagesRestCents) {}

    /** rechte: was dieser Zugang nach seiner Rolle darf, unabhaengig davon, ob der Verkauf gerade an ist. */
    public record Info(boolean aktiv, String cardId, String cardName, long minCents, long maxCents,
                       long tagesRestCents, Rechte rechte) {}

    /** Aushilfe: nur ansehen und abbuchen. */
    public record Rechte(boolean abbuchen, boolean aufladen, boolean verkaufen, boolean zuruecknehmen,
                         boolean neuerCode, boolean kartenlink) {
        static Rechte von(Kasse kasse) {
            boolean m = !kasse.aushilfe();
            return new Rechte(true, m, m, m, m, m);
        }
    }

    /**
     * Monat = Kalendermonat in Berlin, ohne Storniertes. aufgeladen: nur
     * Aufladungen. verkauft: alles Guthaben, das der Laden kassiert hat, also
     * dazu die in diesem Monat verkauften Gutscheine. auffaellig: Ruecknahmen,
     * neue Codes, Kartenlinks, ersetzte Karten und Abmeldungen je Geraet seit auffaelligAb (Berlin, bis jetzt).
     */
    public record Uebersicht(boolean aktiv, long offenCents, long karten, long aufgeladenMonatCents,
                             long abgebuchtMonatCents, long gutscheineOffenCents, long gutscheineOffen,
                             long verkauftMonatCents, long tagesgrenzeCents, long tagesgrenzeLadenCents,
                             long verkauftHeuteCents, List<GuthabenAuffaellig.Geraet> auffaellig,
                             LocalDate auffaelligAb) {}

    /**
     * auffaellig: RUECKNAHME (das Geraet steht in staffLabel) oder NEUER_CODE,
     * wenn der eingeloeste Gutschein vorher neu ausgestellt wurde (neuerCodeVon
     * = zuletzt von wem). Sonst leer.
     */
    public record BuchungZeile(String id, Instant createdAt, String art, long deltaCents, long standDanachCents,
                               String customerCardId, String customerName, String staffLabel, String ortId,
                               String gutscheinId, String stornoVonId, Instant storniertAm, String cardName,
                               List<String> auffaellig, String neuerCodeVon, boolean idVerborgen) {
        /** Support-Zugang: keine Kennung der Guthabenkarte. */
        BuchungZeile ohneId() {
            return new BuchungZeile(id, createdAt, art, deltaCents, standDanachCents, null, customerName, staffLabel,
                    ortId, gutscheinId, stornoVonId, storniertAm, cardName, auffaellig, neuerCodeVon, true);
        }
    }

    /** Eine Buchung fuer das Personal. deltaCents mit Vorzeichen. */
    public record BuchungKurz(String id, String art, long deltaCents, Instant createdAt, String staffLabel,
                              Instant storniertAm) {}

    public record KartenVerlauf(List<BuchungKurz> buchungen) {}

    /**
     * Was aus einem Vorgangs-Schluessel wurde. art zusaetzlich GUTSCHEIN_VERKAUF, amountCents mit Vorzeichen.
     * gebucht null + code FREMDES_GERAET: keine Auskunft (Aushilfe, Vorgang eines anderen Geraets). Bewusst
     * nicht false: das liest der Scanner als "nicht gebucht" und bietet erneutes Senden an.
     */
    public record Vorgang(Boolean gebucht, String art, String id, Long amountCents, Instant createdAt,
                          Boolean storniert, String code) {
        public static final String FREMDES_GERAET = "FREMDES_GERAET";
        static Vorgang unbekannt() { return new Vorgang(false, null, null, null, null, false, null); }
        static Vorgang fremd() { return new Vorgang(null, null, null, null, null, null, FREMDES_GERAET); }
    }

    /** Seiten wie in der Kundenliste (KundenService.Seite). */
    public record BuchungsSeite(List<BuchungZeile> items, int page, int totalPages, long totalItems) {
        public BuchungsSeite fuerSupport() {
            return new BuchungsSeite(items.stream().map(BuchungZeile::ohneId).toList(), page, totalPages, totalItems);
        }
    }

    public record BuchungAnsicht(GuthabenArt art, long deltaCents, long standDanachCents, Instant createdAt,
                                 boolean storniert) {}

    /**
     * Die zwei geheimen Codes einer Karte (GuthabenKonto). Nur fuer den
     * Wallet-Pass und die Adresse der Kartenseite, nie in einer Antwort, einem
     * Webhook oder einem Log - deshalb fehlen sie in toString.
     */
    public record Codes(String zahlCode, String seitenCode) {
        @Override
        public String toString() { return "Codes[***]"; }
    }

    /** Fuer Kartenseite und Wallet. nachricht ist privat: nur dem Karteninhaber zeigen, immer escapen. */
    public record KartenAnsicht(String customerCardId, long standCents, LocalDate gueltigBis, boolean abgelaufen,
                                String nachricht, String nachrichtVon, List<BuchungAnsicht> buchungen,
                                @com.fasterxml.jackson.annotation.JsonIgnore Codes codes) {
        @Override
        public String toString() {
            return "KartenAnsicht[karte=" + customerCardId + ", standCents=" + standCents + "]";
        }
    }

    public record KartenDesign(String colorBackground, String colorForeground, String colorLabel,
                               String logoUrl, String heroImageUrl) {}

    // ── Karte anlegen und loeschen ──────────────────────────────────────

    /** Hoechstens eine aktive Guthabenkarte je Laden. */
    public Card karteAnlegen(Shop laden, String name, String description, KartenDesign design) {
        return tx.schreiben(() -> {
            Shop shop = sperreLaden(laden.getId());
            schalter.pruefe(shop);
            if (aktiveKarte(shop).isPresent()) {
                throw new IllegalArgumentException("Es gibt schon eine Guthabenkarte. Je Laden geht nur eine.");
            }
            Card card = Card.createBalance(shop, name, description);
            Card vorbild = aeltesteStempelkarte(shop).orElse(null);
            if (vorbild != null && nurVorgabeFarben(design, card)) {
                // Farbe.oder: ein alter kaputter Wert der Stempelkarte darf das Anlegen nicht mit 400 abbrechen.
                card.updateColors(Farbe.oder(vorbild.getColorBackground(), STAMPIT_STANDARD[0]),
                        Farbe.oder(vorbild.getColorForeground(), STAMPIT_STANDARD[1]),
                        Farbe.oder(vorbild.getColorLabel(), STAMPIT_STANDARD[2]));
            } else {
                card.updateColors(design.colorBackground(), design.colorForeground(), design.colorLabel());
            }
            if (vorbild != null && hat(vorbild.getLogoUrl())
                    && (nurVorgabeLogo(design, shop) || design.logoUrl().strip().equals(vorbild.getLogoUrl()))) {
                // Auch das Logo der Stempelkarte selbst (Vorschau im Dashboard) zaehlt als geerbt,
                // damit das Original fuers Neu-Zuschneiden mitkommt.
                card.setLogoUrl(vorbild.getLogoUrl());
                card.setLogoOriginalUrl(vorbild.getLogoOriginalUrl());
            } else if (design.logoUrl() != null) {
                card.setLogoUrl(design.logoUrl());
            }
            if (design.heroImageUrl() != null) card.setHeroImageUrl(design.heroImageUrl());
            return GuthabenTx.Ergebnis.von(karten.save(card));
        });
    }

    // ── Design der Stempelkarte uebernehmen ─────────────────────────────
    // Entscheidung des Inhabers: eine Guthabenkarte ohne eigenes Design sieht
    // aus wie die Stempelkarte des Ladens, nicht wie Stampit. Kopiert wird
    // beim Anlegen, nicht zur Laufzeit geerbt: Pass (Apple, Google) und
    // Kundenseiten lesen schon heute nur die Karte, und eine spaeter
    // umgefaerbte Stempelkarte faerbt keine Karte um, die Kunden schon tragen.
    // "Ohne eigenes Design" = nichts geschickt oder genau die Vorbelegung des
    // Dashboards (Ladenfarben, sonst Stampit-Standard; Ladenlogo) - das
    // Formular schickt die Farben immer mit.

    private static final String[] STAMPIT_STANDARD = {"#3C3489", "#FFFFFF", "#FAC875"};

    /** Aelteste aktive Stempelkarte genau dieses Ladens. */
    private Optional<Card> aeltesteStempelkarte(Shop shop) {
        return karten.findByShopAndActiveTrue(shop).stream()
                .filter(Card::isStamp)
                .filter(c -> c.getShop().getId().equals(shop.getId()))
                .min(java.util.Comparator.comparing(Card::getCreatedAt,
                                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder()))
                        .thenComparing(Card::getId));
    }

    /** Alle drei Farben fehlen oder sind die Vorbelegung - Ladenfarben (= Werte der frischen Karte) oder Stampit. */
    private static boolean nurVorgabeFarben(KartenDesign d, Card frisch) {
        String[] geschickt = {d.colorBackground(), d.colorForeground(), d.colorLabel()};
        String[] laden = {Farbe.oder(frisch.getColorBackground(), STAMPIT_STANDARD[0]),
                Farbe.oder(frisch.getColorForeground(), STAMPIT_STANDARD[1]),
                Farbe.oder(frisch.getColorLabel(), STAMPIT_STANDARD[2])};
        return gleichVorgabe(geschickt, laden) || gleichVorgabe(geschickt, STAMPIT_STANDARD);
    }

    private static boolean gleichVorgabe(String[] geschickt, String[] vorgabe) {
        for (int i = 0; i < geschickt.length; i++) {
            if (!hat(geschickt[i])) continue;
            String f;
            try {
                f = Farbe.pruefe(geschickt[i]);
            } catch (IllegalArgumentException e) {
                return false;   // Unsinn: updateColors meldet ihn als 400
            }
            if (!f.equalsIgnoreCase(vorgabe[i])) return false;
        }
        return true;
    }

    /** Kein Logo geschickt oder das Ladenlogo, mit dem das Dashboard vorbelegt. */
    private static boolean nurVorgabeLogo(KartenDesign d, Shop shop) {
        return !hat(d.logoUrl()) || d.logoUrl().strip().equals(shop.getLogoUrl());
    }

    private static boolean hat(String s) { return s != null && !s.isBlank(); }

    /**
     * Vor "Karte loeschen" im Dashboard, in der Transaktion des Aufrufers: mit
     * offenem Guthaben bleibt die Karte. Sperrt den Laden, damit bis zum
     * Commit niemand mehr auflaedt oder einen Gutschein verkauft.
     */
    public void pruefeOhneGuthaben(Card card) {
        sperreLaden(card.getShop().getId());
        long offen = gutscheine.offenVonKarte(card.getId()) + konten.summeVonKarte(card.getId());
        if (offen > 0) {
            throw new IllegalArgumentException("Auf dieser Karte liegen noch " + Geld.text(offen)
                    + " deiner Kunden. Sie lässt sich erst löschen, wenn alles eingelöst ist.");
        }
    }

    // ── Stand ───────────────────────────────────────────────────────────

    public GuthabenAntwort stand(String qrPayload, Kasse kasse) {
        return tx.lesen(() -> {
            CustomerCard cc = ladeKundenkarte(qrPayload, kasse);
            GuthabenKonto konto = konten.findById(cc.getId()).orElseThrow(GuthabenService::keinKonto);
            return antwort(cc, konto, kasse, konto.abgelaufen(heute()) ? abgelaufenText(konto) : null);
        });
    }

    /** Die letzten Buchungen der gescannten Karte, neueste zuerst. */
    /**
     * Die letzten 10 Buchungen, fuer die Aushilfe nur die letzte: damit sie
     * nach einem Verbindungsabbruch sieht, ob ihre Abbuchung durch ist, und
     * nicht doppelt bucht. Mehr braucht sie nicht, und mehr verraet, wann und
     * wofuer der Kunde sonst bezahlt hat.
     */
    public KartenVerlauf verlauf(String qrPayload, Kasse kasse) {
        int wieviele = kasse.aushilfe() ? 1 : VERLAUF;
        return tx.lesen(() -> new KartenVerlauf(buchungen.findByCustomerCardIdOrderByCreatedAtDesc(
                        ladeKundenkarte(qrPayload, kasse).getId(), PageRequest.of(0, wieviele)).stream()
                .map(b -> new BuchungKurz(b.getId(), b.getArt().name(), b.getDeltaCents(), b.getCreatedAt(),
                        b.getStaffLabel(), b.getStorniertAm())).toList()));
    }

    /**
     * Wurde dieser Vorgang gebucht? Fuer ein Geraet, dem die Antwort verloren
     * ging und das nicht blind nachsenden soll. Fragt keine Karte: den
     * Schluessel kennt nur das Geraet, das ihn gewuerfelt hat.
     *
     * nurGeraet gesetzt (Aushilfe): Vorgaenge eines anderen Geraets ohne
     * Inhalt (Vorgang.fremd). Die Aushilfe braucht nur ihre eigene letzte
     * Abbuchung; ein fremder Schluessel soll ihr keine weitere Buchung zeigen,
     * aber auch kein "nicht gebucht" - sonst sendet sie nach. Nachsenden
     * waere zwar harmlos (Schluessel gilt je Laden), aber "keine Auskunft"
     * laesst den Inhaber klaeren. Zaehlnummer, bleibt bei neuem Schluessel
     * fuer dasselbe Geraet gleich.
     */
    public Vorgang vorgang(String idempotencyKey, Shop shop, String nurGeraet) {
        String key = GuthabenRegeln.pruefeKey(idempotencyKey);
        return tx.lesen(() -> {
            var b = buchungen.findByShopIdAndIdempotenzKey(shop.getId(), key).orElse(null);
            if (b != null) {
                if (nurGeraet != null && !nurGeraet.equals(b.getGeraet())) return Vorgang.fremd();
                return new Vorgang(true, b.getArt().name(), b.getId(), b.getDeltaCents(), b.getCreatedAt(),
                        b.istStorniert(), null);
            }
            var g = gutscheine.findByShopIdAndIdempotenzKey(shop.getId(), key).orElse(null);
            if (g != null) {
                if (nurGeraet != null && !nurGeraet.equals(g.getGeraet())) return Vorgang.fremd();
                return new Vorgang(true, "GUTSCHEIN_VERKAUF", g.getId(), g.getBetragCents(), g.getCreatedAt(),
                        g.getStorniertAm() != null, null);
            }
            return Vorgang.unbekannt();
        });
    }

    // ── Buchen ──────────────────────────────────────────────────────────

    public GuthabenAntwort aufladen(String qrPayload, long betragCents, String idempotencyKey, Kasse kasse) {
        nichtAushilfe(kasse);
        String key = GuthabenRegeln.pruefeKey(idempotencyKey);
        pruefeBetrag(betragCents);
        return mitTagesgrenze(kasse, () -> {
            Shop shop = sperreLaden(kasse.shop().getId());
            CustomerCard cc = ladeKundenkarte(qrPayload, kasse);
            GuthabenKonto konto = sperreKonto(cc.getId());
            if (schonGebucht(shop.getId(), key, cc, GuthabenArt.AUFLADUNG, betragCents, null)) {
                return GuthabenTx.Ergebnis.von(antwort(cc, konto, kasse, GuthabenRegeln.KASSEN_HINWEIS));
            }
            schalter.pruefeVerkauf(shop);
            if (!cc.getCard().isActive()) throw new IllegalArgumentException("Diese Karte ist nicht mehr aktiv");

            long platz = GuthabenRegeln.MAX_STAND_CENTS - konto.getStandCents();
            if (betragCents > platz) {
                throw new IllegalArgumentException("Auf eine Karte passen höchstens "
                        + Geld.text(GuthabenRegeln.MAX_STAND_CENTS) + ". Hier gehen noch "
                        + Geld.text(Math.max(0, platz)) + ".");
            }
            long monat = monatsRest(cc.getId());
            if (betragCents > monat) {
                throw new IllegalArgumentException("Im Monat gehen höchstens "
                        + Geld.text(GuthabenRegeln.MAX_MONAT_CENTS) + " Aufladung je Karte. Diesen Monat gehen noch "
                        + Geld.text(monat) + ".");
            }
            tagesgrenze.pruefe(shop, kasse, betragCents, jetzt());

            GuthabenBuchung b = buche(cc, konto, shop, GuthabenArt.AUFLADUNG, betragCents, key, kasse, null, null);
            konto.verlaengern(GuthabenRegeln.gueltigBis(b.getCreatedAt()));
            konten.saveAndFlush(konto);
            kundenkarten.guthabenGeaendert(cc.getId(), b.getCreatedAt());
            webhook(shop, "balance.topup", cc, b);
            return new GuthabenTx.Ergebnis<>(antwort(cc, konto, kasse, GuthabenRegeln.KASSEN_HINWEIS),
                    () -> melden(b));
        });
    }

    /**
     * Fragt bewusst weder Schalter noch Testphase noch "Karte aktiv": das Geld
     * gehoert dem Kunden. Nur der Ablauf zaehlt.
     */
    public GuthabenAntwort abbuchen(String qrPayload, long betragCents, String idempotencyKey, Kasse kasse) {
        String key = GuthabenRegeln.pruefeKey(idempotencyKey);
        pruefeBetrag(betragCents);
        return tx.schreiben(() -> {
            String shopId = kasse.shop().getId();
            CustomerCard cc = ladeKundenkarte(qrPayload, kasse);
            GuthabenKonto konto = sperreKonto(cc.getId());
            if (schonGebucht(shopId, key, cc, GuthabenArt.ABBUCHUNG, -betragCents, null)) {
                return GuthabenTx.Ergebnis.von(antwort(cc, konto, kasse, GuthabenRegeln.KASSEN_HINWEIS));
            }
            if (konto.abgelaufen(heute())) throw new IllegalArgumentException(abgelaufenText(konto));
            if (betragCents > konto.getStandCents()) {
                throw new IllegalArgumentException("Nur noch " + Geld.text(konto.getStandCents()) + " Guthaben");
            }

            Shop shop = cc.getCard().getShop();
            GuthabenBuchung b = buche(cc, konto, shop, GuthabenArt.ABBUCHUNG, -betragCents, key, kasse, null, null);
            konten.saveAndFlush(konto);
            kundenkarten.guthabenBesuch(cc.getId(), b.getCreatedAt());
            webhook(shop, "balance.debited", cc, b);
            return new GuthabenTx.Ergebnis<>(antwort(cc, konto, kasse, GuthabenRegeln.KASSEN_HINWEIS), () -> {
                melden(b);
                besuchProtokollieren(b);
            });
        });
    }

    /**
     * Nimmt die letzte Aufladung oder Abbuchung zurueck. Eine Abbuchung darf
     * immer zurueck, auch ueber Hoechststand und Monatsgrenze: der Kunde
     * bekommt nur, was ihm schon gehoerte.
     */
    public GuthabenAntwort storno(String qrPayload, String buchungId, String idempotencyKey, Kasse kasse) {
        String key = GuthabenRegeln.pruefeKey(idempotencyKey);
        nichtAushilfe(kasse);
        return tx.schreiben(() -> {
            Shop shop = sperreLaden(kasse.shop().getId());
            CustomerCard cc = ladeKundenkarte(qrPayload, kasse);
            GuthabenKonto konto = sperreKonto(cc.getId());
            if (schonGebucht(shop.getId(), key, cc, GuthabenArt.STORNO, null, buchungId)) {
                return GuthabenTx.Ergebnis.von(antwort(cc, konto, kasse, GuthabenRegeln.KASSEN_HINWEIS));
            }
            GuthabenBuchung original = zumStorno(buchungId, cc, shop, konto);

            GuthabenBuchung b = buche(cc, konto, shop, GuthabenArt.STORNO, -original.getDeltaCents(), key,
                    kasse, null, original.getId());
            original.storniert(b.getCreatedAt());
            buchungen.save(original);
            konten.saveAndFlush(konto);
            kundenkarten.guthabenGeaendert(cc.getId(), b.getCreatedAt());
            webhook(shop, "balance.reversed", cc, b);
            return new GuthabenTx.Ergebnis<>(antwort(cc, konto, kasse, GuthabenRegeln.KASSEN_HINWEIS),
                    () -> melden(b));
        });
    }

    private GuthabenBuchung zumStorno(String buchungId, CustomerCard cc, Shop shop, GuthabenKonto konto) {
        GuthabenBuchung original = buchungId == null ? null : buchungen.findById(buchungId)
                .filter(b -> b.getCustomerCardId().equals(cc.getId()) && b.getShopId().equals(shop.getId()))
                .orElse(null);
        if (original == null) throw new NoSuchElementException("Buchung nicht gefunden");
        if (original.istStorniert()) {
            throw new IllegalArgumentException("Diese Buchung wurde schon zurückgenommen.");
        }
        if (original.getArt() != GuthabenArt.AUFLADUNG && original.getArt() != GuthabenArt.ABBUCHUNG) {
            throw new IllegalArgumentException("Diese Buchung lässt sich nicht zurücknehmen.");
        }
        GuthabenBuchung letzte = letzteBuchung(cc.getId());
        if (letzte == null || !letzte.getId().equals(original.getId())) {
            throw new IllegalArgumentException("Nur die letzte Buchung lässt sich zurücknehmen.");
        }
        if (zuAlt(original)) {
            throw new IllegalArgumentException("Eine Buchung lässt sich nur 24 Stunden lang zurücknehmen.");
        }
        if (original.getDeltaCents() > konto.getStandCents()) {
            throw new IllegalArgumentException("Nur noch " + Geld.text(konto.getStandCents())
                    + " Guthaben. Die Aufladung lässt sich nicht mehr zurücknehmen.");
        }
        return original;
    }

    /**
     * Erste Gutschrift beim Einloesen eines Gutscheins, in der Transaktion des
     * GutscheinService. Der Schluessel haengt an der Gutschein-ID: ein zweites
     * Einloesen scheiterte selbst dann an der Unique-Regel, wenn die Sperre
     * auf dem Gutschein einmal fehlte.
     */
    GuthabenBuchung eroeffnen(CustomerCard cc, Gutschein g, String nachricht, String vonName) {
        Shop shop = cc.getCard().getShop();
        GuthabenKonto konto = GuthabenKonto.eroeffnen(cc.getId(), shop.getId(), g.getGueltigBis(), nachricht, vonName,
                ZahlCode.neu(), GutscheinToken.neu());
        GuthabenBuchung b = buche(cc, konto, shop, GuthabenArt.GUTSCHEIN, g.getBetragCents(),
                "gutschein:" + g.getId(), new Kasse(shop, null, g.getOrtId(), null, false, null), g.getId(), null);
        konten.saveAndFlush(konto);
        return b;
    }

    private GuthabenBuchung buche(CustomerCard cc, GuthabenKonto konto, Shop shop, GuthabenArt art, long delta,
                                  String key, Kasse kasse, String gutscheinId, String stornoVon) {
        konto.buche(delta);
        // saveAndFlush: die Unique-Regel soll HIER zuschlagen, nicht erst beim
        // Commit, wenn Webhook und Antwort schon fertig sind.
        GuthabenBuchung b = buchungen.saveAndFlush(GuthabenBuchung.neu(cc, shop.getId(), art, delta,
                        konto.getStandCents(), kasse.label(), kasse.ortId(), key, zeitpunkt(cc.getId()))
                .vonGeraet(kasse.geraet()).zuGutschein(gutscheinId).stornoVon(stornoVon));
        log.info("[GUTHABEN] {} karte={} betrag={} stand={} buchung={}", art, cc.getId(), delta,
                konto.getStandCents(), b.getId());
        return b;
    }

    /**
     * Zeitpunkt der neuen Buchung, immer nach der vorigen dieser Karte. Zwei
     * Buchungen in derselben Mikrosekunde (oder eine zurueckgestellte Uhr)
     * liessen sonst offen, welche die letzte ist - und nur die darf zurueck.
     */
    private Instant zeitpunkt(String customerCardId) {
        Instant t = jetzt().truncatedTo(ChronoUnit.MICROS);
        Instant vorher = buchungen.findFirstByCustomerCardIdOrderByCreatedAtDesc(customerCardId)
                .map(GuthabenBuchung::getCreatedAt).orElse(null);
        return vorher == null || t.isAfter(vorher) ? t : vorher.plus(1, ChronoUnit.MICROS);
    }

    /**
     * Wurde dieser Vorgang schon gebucht? true = ja, dann nur den Stand
     * zeigen. Derselbe Schluessel mit anderer Karte, Aktion oder Betrag: 409,
     * da stimmt etwas am Geraet nicht. delta null = beim Storno zaehlt die
     * zurueckgenommene Buchung statt des Betrags.
     *
     * Inzwischen zurueckgenommen: auch 409. "Gebucht" waere gelogen - hat ein
     * Kollege die Aufladung storniert, ist das Geld nicht auf der Karte.
     */
    private boolean schonGebucht(String shopId, String key, CustomerCard cc, GuthabenArt art, Long delta,
                                 String stornoVon) {
        GuthabenBuchung alt = buchungen.findByShopIdAndIdempotenzKey(shopId, key).orElse(null);
        if (alt == null) {
            if (gutscheine.existsByShopIdAndIdempotenzKey(shopId, key)) throw keyKonflikt();
            return false;
        }
        boolean gleich = alt.getCustomerCardId().equals(cc.getId()) && alt.getArt() == art
                && (delta == null || alt.getDeltaCents() == delta)
                && Objects.equals(alt.getStornoVonId(), stornoVon);
        if (!gleich) throw keyKonflikt();
        if (alt.istStorniert()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Diese Buchung wurde inzwischen zurückgenommen. Bitte neu scannen.");
        }
        return true;
    }

    static ResponseStatusException keyKonflikt() {
        return new ResponseStatusException(HttpStatus.CONFLICT,
                "Dieser Vorgang wurde schon mit anderen Werten gebucht. Bitte neu scannen.");
    }

    // ── Fuer Scanner und Laden ──────────────────────────────────────────

    /**
     * aktiv = hier laesst sich gerade ein Gutschein verkaufen (Schalter an,
     * Laden nicht gesperrt, Karte da, Karte gilt in der Filiale).
     */
    public Info info(Kasse kasse) {
        return tx.lesen(() -> {
            Shop shop = ladeLaden(kasse.shop().getId());
            Card card = aktiveKarte(shop).orElse(null);
            return new Info(schalter.darfVerkaufen(shop) && card != null && giltHier(card, kasse, shop),
                    card != null ? card.getId() : null, card != null ? card.getName() : null,
                    GuthabenRegeln.GUTSCHEIN_MIN_CENTS, GuthabenRegeln.GUTSCHEIN_MAX_CENTS,
                    tagesgrenze.rest(shop, kasse.geraet(), jetzt()), Rechte.von(kasse));
        });
    }

    /**
     * Link zur Kartenseite, falls der Kunde sie verloren hat. Wer ihn hat, hat
     * das Geld: nicht fuer Aushilfen, nur mit dem Zahlcode der Karte (eine
     * Kartennummer reicht nicht), und jedes Mal mit Eintrag im Verlauf.
     */
    public String kartenlink(String qrPayload, Kasse kasse) {
        nichtAushilfe(kasse);
        return tx.schreiben(() -> {
            CustomerCard cc = ladeKundenkarte(qrPayload, kasse);
            GuthabenKonto konto = konten.findById(cc.getId()).orElseThrow(GuthabenService::keinKonto);
            verlauf.merke(GuthabenEreignis.kartenlink(kasse.shop().getId(), cc.getId(), konto.getStandCents(),
                    kasse.label(), kasse.ortId(), jetzt()));
            log.info("[GUTHABEN] Kartenlink gezeigt karte={} laden={} von={}", cc.getId(), kasse.shop().getId(),
                    kasse.label());
            return GuthabenTx.Ergebnis.von(KundenLink.guthabenseite(baseUrl, konto.getSeitenCode()));
        });
    }

    /** Volle Adresse der Kartenseite, mit dem Seitencode der Karte. */
    String kartenseite(String customerCardId) {
        return KundenLink.guthabenseite(baseUrl, seitenCode(customerCardId));
    }

    /** Dasselbe als Pfad auf dieser Adresse, fuer die Seiten des Kunden. */
    String kartenpfad(String customerCardId) { return KundenLink.GUTHABEN_PFAD + seitenCode(customerCardId); }

    private String seitenCode(String customerCardId) {
        return konten.findById(customerCardId).map(GuthabenKonto::getSeitenCode)
                .orElseThrow(GuthabenService::keinKonto);
    }

    /** Kundenkarte zu einem Seitencode, mit Kunde, Karte und Laden. Unbekannt, ersetzt oder unlesbar: 404. */
    public CustomerCard karteZuSeite(String seitenCode) {
        return tx.lesen(() -> Optional.ofNullable(GutscheinToken.form(seitenCode)).flatMap(konten::idZuSeitenCode)
                .flatMap(kundenkarten::findMitAllemById).orElseThrow(GuthabenService::keinKonto));
    }

    public Uebersicht uebersicht(Shop laden) {
        return tx.lesen(() -> {
            Shop shop = ladeLaden(laden.getId());
            String id = shop.getId();
            Instant ab = GuthabenRegeln.monatsanfang(jetzt());
            LocalDate seit = heute().minusDays(GuthabenAuffaellig.TAGE - 1);
            long inGutscheinen = gutscheine.offenVonLaden(id);
            long aufgeladen = buchungen.summeVonLadenSeit(id, GuthabenArt.AUFLADUNG, ab);
            return new Uebersicht(schalter.aktiv(shop), inGutscheinen + konten.summeVonLaden(id),
                    konten.countByShopId(id),
                    aufgeladen,
                    Math.abs(buchungen.summeVonLadenSeit(id, GuthabenArt.ABBUCHUNG, ab)),
                    inGutscheinen, gutscheine.anzahlOffenVonLaden(id),
                    aufgeladen + gutscheine.verkauftVonLadenSeit(id, ab), shop.getGuthabenTagesgrenzeCents(),
                    shop.getGuthabenLadengrenzeCents(), tagesgrenze.heuteVerkauft(shop, jetzt()),
                    auffaellig.jeGeraet(id, seit.atStartOfDay(GuthabenRegeln.ZONE).toInstant(),
                            jetzt().plus(1, ChronoUnit.MINUTES)), seit);
        });
    }

    /**
     * Wie viel ein Geraet und der Laden am Tag hoechstens verkaufen, vom
     * Inhaber. Null = nicht anfassen. Gilt sofort, auch fuer heute. Jede
     * Aenderung steht im Verlauf, eine Erhoehung geht zusaetzlich als Mail raus.
     */
    public Uebersicht tagesgrenzeSetzen(Shop laden, Long geraetCents, Long ladenCents) {
        GuthabenTagesgrenze.pruefeEinstellung(geraetCents, ladenCents);
        tx.schreiben(() -> {
            Shop shop = sperreLaden(laden.getId());
            List<GuthabenTagesgrenze.Aenderung> neu = new ArrayList<>();
            if (geraetCents != null && geraetCents != shop.getGuthabenTagesgrenzeCents()) {
                neu.add(new GuthabenTagesgrenze.Aenderung(GuthabenEreignisArt.GRENZE_GERAET,
                        shop.getGuthabenTagesgrenzeCents(), geraetCents));
                shop.setGuthabenTagesgrenzeCents(geraetCents);
            }
            if (ladenCents != null && ladenCents != shop.getGuthabenLadengrenzeCents()) {
                neu.add(new GuthabenTagesgrenze.Aenderung(GuthabenEreignisArt.GRENZE_LADEN,
                        shop.getGuthabenLadengrenzeCents(), ladenCents));
                shop.setGuthabenLadengrenzeCents(ladenCents);
            }
            Instant jetzt = jetzt();
            for (var a : neu) {
                log.info("[GUTHABEN] {} laden={} vorher={} neu={}", a.art(), shop.getId(), a.vorher(), a.nachher());
                verlauf.merke(GuthabenEreignis.grenze(shop.getId(), a.art(), a.vorher(), a.nachher(),
                        GutscheinService.DASHBOARD, jetzt));
            }
            laeden.save(shop);
            return new GuthabenTx.Ergebnis<>(shop, () -> tagesgrenze.erhoeht(shop, neu, jetzt));
        });
        return uebersicht(laden);
    }

    public BuchungsSeite buchungen(Shop shop, int seite) {
        return tx.lesen(() -> {
            Page<GuthabenBuchung> p = buchungen.findByShopIdOrderByCreatedAtDescIdDesc(shop.getId(),
                    PageRequest.of(Math.max(0, seite), SEITE));
            Map<String, String> namen = new HashMap<>();
            kunden.findAllById(p.getContent().stream().map(GuthabenBuchung::getCustomerId)
                            .filter(Objects::nonNull).distinct().toList())
                    .forEach(k -> namen.put(k.getId(), k.getName()));
            Map<String, String> kartenNamen = new HashMap<>();
            karten.findAllById(p.getContent().stream().map(GuthabenBuchung::getCardId).distinct().toList())
                    .forEach(k -> kartenNamen.put(k.getId(), k.getName()));
            var neueCodes = verlauf.neuausstellungen(p.getContent().stream().map(GuthabenBuchung::getGutscheinId)
                    .filter(Objects::nonNull).toList());
            return new BuchungsSeite(p.getContent().stream().map(b -> {
                var neu = b.getGutscheinId() == null ? null : neueCodes.get(b.getGutscheinId());
                return new BuchungZeile(b.getId(), b.getCreatedAt(), b.getArt().name(), b.getDeltaCents(),
                        b.getStandDanachCents(), b.getCustomerCardId(), namen.get(b.getCustomerId()), b.getStaffLabel(),
                        b.getOrtId(), b.getGutscheinId(), b.getStornoVonId(), b.getStorniertAm(),
                        kartenNamen.get(b.getCardId()),
                        b.getArt() == GuthabenArt.STORNO ? List.of(GuthabenAuffaellig.RUECKNAHME)
                                : neu != null ? List.of(GuthabenAuffaellig.NEUER_CODE) : List.of(),
                        neu == null ? null : neu.get(neu.size() - 1).von(), false);
            }).toList(), p.getNumber(), p.getTotalPages(), p.getTotalElements());
        });
    }

    // ── Fuer Kartenseite, Wallet, Kundenliste, Loeschen ─────────────────

    /** Stand einer Karte mit den letzten n Buchungen (0 = keine, fuer den Wallet-Pass). Leer = kein Konto. */
    public Optional<KartenAnsicht> ansicht(String customerCardId, int letzteBuchungen) {
        return tx.lesen(() -> konten.findById(customerCardId).map(k -> new KartenAnsicht(k.getCustomerCardId(),
                k.getStandCents(), k.getGueltigBis(), k.abgelaufen(heute()), k.getNachricht(), k.getNachrichtVon(),
                letzteBuchungen <= 0 ? List.of() : buchungen
                        .findByCustomerCardIdOrderByCreatedAtDesc(customerCardId, PageRequest.of(0, letzteBuchungen))
                        .stream().map(b -> new BuchungAnsicht(b.getArt(), b.getDeltaCents(), b.getStandDanachCents(),
                                b.getCreatedAt(), b.istStorniert())).toList(),
                new Codes(k.getZahlCode(), k.getSeitenCode()))));
    }

    /** Staende vieler Karten in einer Abfrage. Karten ohne Konto fehlen. */
    public Map<String, Long> staende(Collection<String> customerCardIds) {
        if (customerCardIds.isEmpty()) return Map.of();
        Map<String, Long> out = new HashMap<>();
        tx.lesen(() -> konten.findByCustomerCardIdIn(customerCardIds))
                .forEach(k -> out.put(k.getCustomerCardId(), k.getStandCents()));
        return out;
    }

    /**
     * Geld, das der Laden seinen Kunden noch schuldet: Konten (auch
     * abgelaufene) und nicht abgeholte Gutscheine.
     *
     * Erst die Gutscheine, dann die Konten: wird dazwischen einer eingeloest,
     * steht sein Betrag in beiden Summen statt in keiner. Zu viel ist hier
     * harmlos, zu wenig hiesse, einen Laden mit Kundengeld zu loeschen.
     */
    public long offenCents(String shopId) {
        return tx.lesen(() -> gutscheine.offenVonLaden(shopId) + konten.summeVonLaden(shopId));
    }

    /**
     * Alles Guthaben eines Ladens loeschen, in der Transaktion von LadenLoeschung. Prueft nichts.
     *
     * Reihenfolge wie beim Buchen (Gutschein, Konto, Buchung): das Loeschen
     * wartet auf ein Einloesen oder Abbuchen, das gerade laeuft, und sieht
     * danach auch, was es angelegt hat. Andersherum bliebe ein Konto ohne
     * Laden stehen.
     */
    void loescheVonLaden(String shopId) {
        gutscheine.loescheVonLaden(shopId);
        konten.loescheVonLaden(shopId);
        buchungen.loescheVonLaden(shopId);
        ersetzungen.loescheVonLaden(shopId);
        ereignisse.loescheVonLaden(shopId);
    }

    /** Wie offenCents, fuer alle Laeden auf einmal (Admin-Liste). Laeden ohne Guthaben fehlen. */
    public Map<String, Long> offenJeLaden() {
        return tx.lesen(() -> {
            Map<String, Long> out = new HashMap<>();
            for (Object[] z : gutscheine.offenJeLaden()) out.merge((String) z[0], ((Number) z[1]).longValue(), Long::sum);
            for (Object[] z : konten.summeJeLaden()) out.merge((String) z[0], ((Number) z[1]).longValue(), Long::sum);
            out.values().removeIf(v -> v == 0);
            return out;
        });
    }

    /** Was der Kunde verliert, wenn er seine Daten loescht. shopId null = bei allen Laeden. */
    public long guthabenVonKunde(String customerId, String shopId) {
        return tx.lesen(() -> shopId == null ? konten.summeVonKunde(customerId)
                : konten.summeVonKundeBeiLaden(customerId, shopId));
    }

    // ── Helfer ──────────────────────────────────────────────────────────

    private GuthabenAntwort antwort(CustomerCard cc, GuthabenKonto konto, Kasse kasse, String hinweis) {
        Card card = cc.getCard();
        long tagesRest = tagesgrenze.rest(card.getShop(), kasse.geraet(), jetzt());
        long aufladbar = Math.max(0, Math.min(tagesRest,
                Math.min(GuthabenRegeln.MAX_STAND_CENTS - konto.getStandCents(), monatsRest(cc.getId()))));
        boolean darf = !kasse.aushilfe() && card.isActive() && schalter.darfVerkaufen(card.getShop());
        GuthabenBuchung b = letzteBuchung(cc.getId());
        return new GuthabenAntwort(cc.getId(), cc.getCustomer().getName(), card.getId(), card.getName(),
                konto.getStandCents(), konto.getGueltigBis(), konto.abgelaufen(heute()), aufladbar, darf, hinweis,
                b == null ? null : new LetzteBuchung(b.getId(), b.getArt().name(), b.getDeltaCents(),
                        b.getCreatedAt(), stornierbar(b, konto, kasse)), tagesRest);
    }

    /**
     * Ein Verkauf (aufladen, Gutschein). Ist die Tagesgrenze erreicht, geht
     * nach der Transaktion eine Mail an den Inhaber - auch wenn der Verkauf
     * gerade deswegen abgelehnt und zurueckgerollt wurde.
     */
    <T> T mitTagesgrenze(Kasse kasse, Supplier<GuthabenTx.Ergebnis<T>> verkauf) {
        T out;
        try {
            out = tx.schreiben(verkauf);
        } catch (GuthabenTagesgrenze.Erreicht e) {
            tagesgrenze.melden(kasse, e, jetzt());
            throw e;
        }
        tagesgrenze.nachVerkauf(kasse, jetzt());
        return out;
    }

    private boolean stornierbar(GuthabenBuchung b, GuthabenKonto konto, Kasse kasse) {
        return !kasse.aushilfe() && (b.getArt() == GuthabenArt.AUFLADUNG || b.getArt() == GuthabenArt.ABBUCHUNG)
                && !zuAlt(b) && b.getDeltaCents() <= konto.getStandCents();
    }

    private boolean zuAlt(GuthabenBuchung b) {
        return jetzt().isAfter(b.getCreatedAt().plus(GuthabenRegeln.STORNO_FRIST));
    }

    private GuthabenBuchung letzteBuchung(String customerCardId) {
        return buchungen.findFirstByCustomerCardIdAndStorniertAmIsNullAndArtNotOrderByCreatedAtDesc(
                customerCardId, GuthabenArt.STORNO).orElse(null);
    }

    private long monatsRest(String customerCardId) {
        return Math.max(0, GuthabenRegeln.MAX_MONAT_CENTS
                - buchungen.aufgeladenSeit(customerCardId, GuthabenRegeln.monatsanfang(jetzt())));
    }

    private LocalDate heute() { return GuthabenRegeln.tag(jetzt()); }

    private static String abgelaufenText(GuthabenKonto konto) {
        return "Dieses Guthaben war bis " + GuthabenRegeln.DATUM.format(konto.getGueltigBis()) + " gültig.";
    }

    private static void pruefeBetrag(long cents) {
        if (cents < 1) throw new IllegalArgumentException("Bitte einen Betrag über 0 € eingeben.");
    }

    static void nichtAushilfe(Kasse kasse) {
        if (kasse.aushilfe()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, GuthabenRegeln.NUR_ABBUCHEN_TEXT);
        }
    }

    /** Zeilensperre auf dem Laden, frisch geladen: Schalter und Testphase gelten, wie sie jetzt stehen. */
    Shop sperreLaden(String shopId) {
        return laeden.ladeMitSperre(shopId).orElseThrow(() -> new NoSuchElementException("Laden nicht gefunden"));
    }

    private Shop ladeLaden(String shopId) {
        return laeden.findById(shopId).orElseThrow(() -> new NoSuchElementException("Laden nicht gefunden"));
    }

    Optional<Card> aktiveKarte(Shop shop) {
        return karten.findByShopAndActiveTrue(shop).stream().filter(Card::isBalance).findFirst();
    }

    /** Dieselbe Regel wie KartenGeltung: nur bei einer Kette zaehlt die Filiale. */
    static boolean giltHier(Card card, Kasse kasse, Shop shop) {
        return !OrteService.kette(shop) || card.giltIn(kasse.filialeId());
    }

    private GuthabenKonto sperreKonto(String customerCardId) {
        konten.sperrePerId(customerCardId).orElseThrow(GuthabenService::keinKonto);
        return konten.findById(customerCardId).orElseThrow(GuthabenService::keinKonto);
    }

    private static NoSuchElementException keinKonto() {
        return new NoSuchElementException("Karte nicht gefunden");
    }

    /**
     * Die Karte zum Zahlcode ("SG:..."), geprueft fuer Laden und Filiale. Alles
     * andere ist hier abgelehnt, auch die Kartennummer einer Guthabenkarte: die
     * steht in Listen und Webhooks und darf nicht zum Bezahlen reichen. Die
     * Absage nennt weder Namen noch Stand.
     */
    private CustomerCard ladeKundenkarte(String qrPayload, Kasse kasse) {
        String code = QrPayload.zahlCode(qrPayload);
        if (code == null) throw ohneZahlcode(qrPayload, kasse.shop().getId());
        if (falscheCodes.voll(kasse.geraet(), jetzt())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, Drossel.TEXT);
        }
        CustomerCard cc = konten.idZuZahlCode(code).flatMap(kundenkarten::findById).orElse(null);
        if (cc == null) {
            falscheCodes.merke(kasse.geraet(), jetzt());
            throw keinKonto();
        }
        Card card = cc.getCard();
        if (!card.getShop().getId().equals(kasse.shop().getId())) {
            throw new IllegalArgumentException("Diese Karte gehoert nicht zu deinem Shop");
        }
        if (!giltHier(card, kasse, card.getShop())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, KartenGeltung.GILT_NICHT);
        }
        return cc;
    }

    private RuntimeException ohneZahlcode(String qrPayload, String shopId) {
        QrPayload qr = QrPayload.parse(qrPayload, kundenkarten);
        Card card = karten.findById(qr.cardId()).orElseThrow(GuthabenService::keinKonto);
        if (!card.getShop().getId().equals(shopId)) {
            return new IllegalArgumentException("Diese Karte gehoert nicht zu deinem Shop");
        }
        return new IllegalArgumentException(card.isBalance() ? GuthabenRegeln.KEIN_ZAHLCODE
                : "Das ist keine Guthabenkarte");
    }

    private void webhook(Shop shop, String typ, CustomerCard cc, GuthabenBuchung b) {
        if (webhooks == null) return;
        webhooks.melde(shop, typ, WebhookService.daten(
                "customerId", cc.getCustomer().getId(), "cardId", cc.getCard().getId(), "customerCardId", cc.getId(),
                "bookingId", b.getId(), "amountCents", b.getDeltaCents(), "balanceCents", b.getStandDanachCents(),
                "reversedBookingId", b.getStornoVonId(), "staff", b.getStaffLabel(), "locationId", b.getOrtId()));
    }

    void melden(GuthabenBuchung b) {
        GuthabenMeldung.Aenderung a = new GuthabenMeldung.Aenderung(b.getCustomerCardId(), b.getArt(),
                b.getDeltaCents(), b.getStandDanachCents());
        meldungen.orderedStream().forEach(m -> {
            try {
                m.nachGuthabenAenderung(a);
            } catch (RuntimeException e) {
                log.warn("[GUTHABEN] Meldung zu Karte {} fehlgeschlagen (nicht kritisch): {}",
                        a.customerCardId(), e.toString());
            }
        });
    }

    /**
     * Abbuchen ist ein Besuch: eine Zeile im Scan-Protokoll mit 0 Stempeln,
     * wie bei der Punktekarte. In einer eigenen Transaktion nach der Buchung -
     * ein Fehler hier risse in Postgres sonst die Buchung mit.
     */
    private void besuchProtokollieren(GuthabenBuchung b) {
        scanLogs.save(ScanLog.create(b.getShopId(), b.getCardId(), b.getCustomerId(), 0, 0,
                b.getStaffLabel(), b.getOrtId()));
    }
}
