package com.example.stemplekarte.service;

import com.example.stemplekarte.config.KundenLink;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.GuthabenArt;
import com.example.stemplekarte.model.GuthabenBuchung;
import com.example.stemplekarte.model.GuthabenKonto;
import com.example.stemplekarte.model.Gutschein;
import com.example.stemplekarte.model.ScanLog;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.GuthabenBuchungRepository;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;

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

    private final CustomerCardRepository kundenkarten;
    private final CustomerRepository kunden;
    private final CardRepository karten;
    private final ShopRepository laeden;
    private final GuthabenKontoRepository konten;
    private final GuthabenBuchungRepository buchungen;
    private final GutscheinRepository gutscheine;
    private final ScanLogRepository scanLogs;
    private final GuthabenSchalter schalter;
    private final GuthabenTx tx;
    // Erst beim Melden aufgeloest: die Wallet-Dienste lesen ihrerseits den Stand hier.
    private final ObjectProvider<GuthabenMeldung> meldungen;

    @Autowired(required = false)
    private WebhookService webhooks;

    @Value("${stempelkarte.base-url:}")
    private String baseUrl;

    private Clock uhr = Clock.systemUTC();

    public GuthabenService(CustomerCardRepository kundenkarten, CustomerRepository kunden, CardRepository karten,
                           ShopRepository laeden, GuthabenKontoRepository konten,
                           GuthabenBuchungRepository buchungen, GutscheinRepository gutscheine,
                           ScanLogRepository scanLogs, GuthabenSchalter schalter, GuthabenTx tx,
                           ObjectProvider<GuthabenMeldung> meldungen) {
        this.kundenkarten = kundenkarten;
        this.kunden = kunden;
        this.karten = karten;
        this.laeden = laeden;
        this.konten = konten;
        this.buchungen = buchungen;
        this.gutscheine = gutscheine;
        this.scanLogs = scanLogs;
        this.schalter = schalter;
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
     * (wie KartenGeltung). Beide null = Hauptstandort.
     */
    public record Kasse(Shop shop, String label, String ortId, String filialeId, boolean aushilfe) {}

    public record LetzteBuchung(String id, String art, long deltaCents, Instant createdAt, boolean stornierbar) {}

    /** Antwort auf jeden Aufruf am Scanner. hinweis: nach einer Buchung die Erinnerung an die Kasse. */
    public record GuthabenAntwort(String customerCardId, String customerName, String cardId, String cardName,
                                  long standCents, LocalDate gueltigBis, boolean abgelaufen,
                                  long aufladbarCents, boolean darfAufladen, String hinweis,
                                  LetzteBuchung letzteBuchung) {}

    public record Info(boolean aktiv, String cardId, String cardName, long minCents, long maxCents) {}

    /**
     * Monat = Kalendermonat in Berlin, ohne Storniertes. aufgeladen: nur
     * Aufladungen. verkauft: alles Guthaben, das der Laden kassiert hat, also
     * dazu die in diesem Monat verkauften Gutscheine.
     */
    public record Uebersicht(boolean aktiv, long offenCents, long karten, long aufgeladenMonatCents,
                             long abgebuchtMonatCents, long gutscheineOffenCents, long gutscheineOffen,
                             long verkauftMonatCents) {}

    public record BuchungZeile(String id, Instant createdAt, String art, long deltaCents, long standDanachCents,
                               String customerCardId, String customerName, String staffLabel, String ortId,
                               String gutscheinId, String stornoVonId, Instant storniertAm, String cardName,
                               boolean idVerborgen) {
        /** Support-Zugang: die Kundenkarten-ID ist der Inhalt des QR-Codes, mit dem die Kasse abbucht. */
        BuchungZeile ohneId() {
            return new BuchungZeile(id, createdAt, art, deltaCents, standDanachCents, null, customerName, staffLabel,
                    ortId, gutscheinId, stornoVonId, storniertAm, cardName, true);
        }
    }

    /** Seiten wie in der Kundenliste (KundenService.Seite). */
    public record BuchungsSeite(List<BuchungZeile> items, int page, int totalPages, long totalItems) {
        public BuchungsSeite fuerSupport() {
            return new BuchungsSeite(items.stream().map(BuchungZeile::ohneId).toList(), page, totalPages, totalItems);
        }
    }

    public record BuchungAnsicht(GuthabenArt art, long deltaCents, long standDanachCents, Instant createdAt,
                                 boolean storniert) {}

    /** Fuer Kartenseite und Wallet. nachricht ist privat: nur dem Karteninhaber zeigen, immer escapen. */
    public record KartenAnsicht(String customerCardId, long standCents, LocalDate gueltigBis, boolean abgelaufen,
                                String nachricht, String nachrichtVon, List<BuchungAnsicht> buchungen) {}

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
            card.updateColors(design.colorBackground(), design.colorForeground(), design.colorLabel());
            if (design.logoUrl() != null) card.setLogoUrl(design.logoUrl());
            if (design.heroImageUrl() != null) card.setHeroImageUrl(design.heroImageUrl());
            return GuthabenTx.Ergebnis.von(karten.save(card));
        });
    }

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
            CustomerCard cc = ladeKundenkarte(qrPayload, kasse.shop().getId());
            GuthabenKonto konto = konten.findById(cc.getId()).orElseThrow(GuthabenService::keinKonto);
            return antwort(cc, konto, kasse, konto.abgelaufen(heute()) ? abgelaufenText(konto) : null);
        });
    }

    // ── Buchen ──────────────────────────────────────────────────────────

    public GuthabenAntwort aufladen(String qrPayload, long betragCents, String idempotencyKey, Kasse kasse) {
        String key = GuthabenRegeln.pruefeKey(idempotencyKey);
        pruefeBetrag(betragCents);
        return tx.schreiben(() -> {
            Shop shop = sperreLaden(kasse.shop().getId());
            CustomerCard cc = ladeKundenkarte(qrPayload, shop.getId());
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

            GuthabenBuchung b = buche(cc, konto, shop, GuthabenArt.AUFLADUNG, betragCents, key,
                    kasse.label(), kasse.ortId(), null, null);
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
            CustomerCard cc = ladeKundenkarte(qrPayload, shopId);
            GuthabenKonto konto = sperreKonto(cc.getId());
            if (schonGebucht(shopId, key, cc, GuthabenArt.ABBUCHUNG, -betragCents, null)) {
                return GuthabenTx.Ergebnis.von(antwort(cc, konto, kasse, GuthabenRegeln.KASSEN_HINWEIS));
            }
            if (konto.abgelaufen(heute())) throw new IllegalArgumentException(abgelaufenText(konto));
            if (betragCents > konto.getStandCents()) {
                throw new IllegalArgumentException("Nur noch " + Geld.text(konto.getStandCents()) + " Guthaben");
            }

            Shop shop = cc.getCard().getShop();
            GuthabenBuchung b = buche(cc, konto, shop, GuthabenArt.ABBUCHUNG, -betragCents, key,
                    kasse.label(), kasse.ortId(), null, null);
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
            CustomerCard cc = ladeKundenkarte(qrPayload, shop.getId());
            GuthabenKonto konto = sperreKonto(cc.getId());
            if (schonGebucht(shop.getId(), key, cc, GuthabenArt.STORNO, null, buchungId)) {
                return GuthabenTx.Ergebnis.von(antwort(cc, konto, kasse, GuthabenRegeln.KASSEN_HINWEIS));
            }
            GuthabenBuchung original = zumStorno(buchungId, cc, shop, konto);

            GuthabenBuchung b = buche(cc, konto, shop, GuthabenArt.STORNO, -original.getDeltaCents(), key,
                    kasse.label(), kasse.ortId(), null, original.getId());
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
        GuthabenKonto konto = GuthabenKonto.eroeffnen(cc.getId(), shop.getId(), g.getGueltigBis(), nachricht, vonName);
        GuthabenBuchung b = buche(cc, konto, shop, GuthabenArt.GUTSCHEIN, g.getBetragCents(),
                "gutschein:" + g.getId(), null, g.getOrtId(), g.getId(), null);
        konten.saveAndFlush(konto);
        return b;
    }

    private GuthabenBuchung buche(CustomerCard cc, GuthabenKonto konto, Shop shop, GuthabenArt art, long delta,
                                  String key, String label, String ortId, String gutscheinId, String stornoVon) {
        konto.buche(delta);
        // saveAndFlush: die Unique-Regel soll HIER zuschlagen, nicht erst beim
        // Commit, wenn Webhook und Antwort schon fertig sind.
        GuthabenBuchung b = buchungen.saveAndFlush(GuthabenBuchung.neu(cc, shop.getId(), art, delta,
                        konto.getStandCents(), label, ortId, key, zeitpunkt(cc.getId()))
                .zuGutschein(gutscheinId).stornoVon(stornoVon));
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
                    GuthabenRegeln.GUTSCHEIN_MIN_CENTS, GuthabenRegeln.GUTSCHEIN_MAX_CENTS);
        });
    }

    /** Link zur Kartenseite, falls der Kunde sie verloren hat. Wer ihn hat, hat das Geld - nicht fuer Aushilfen. */
    public String kartenlink(String qrPayload, Kasse kasse) {
        nichtAushilfe(kasse);
        return tx.lesen(() -> kartenseite(ladeKundenkarte(qrPayload, kasse.shop().getId())));
    }

    String kartenseite(CustomerCard cc) {
        return KundenLink.kartenseite(baseUrl, cc.getCustomer().getId(), cc.getCard().getId());
    }

    public Uebersicht uebersicht(Shop laden) {
        return tx.lesen(() -> {
            Shop shop = ladeLaden(laden.getId());
            String id = shop.getId();
            Instant ab = GuthabenRegeln.monatsanfang(jetzt());
            long inGutscheinen = gutscheine.offenVonLaden(id);
            long aufgeladen = buchungen.summeVonLadenSeit(id, GuthabenArt.AUFLADUNG, ab);
            return new Uebersicht(schalter.aktiv(shop), inGutscheinen + konten.summeVonLaden(id),
                    konten.countByShopId(id),
                    aufgeladen,
                    Math.abs(buchungen.summeVonLadenSeit(id, GuthabenArt.ABBUCHUNG, ab)),
                    inGutscheinen, gutscheine.anzahlOffenVonLaden(id),
                    aufgeladen + gutscheine.verkauftVonLadenSeit(id, ab));
        });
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
            return new BuchungsSeite(p.getContent().stream().map(b -> new BuchungZeile(b.getId(), b.getCreatedAt(),
                    b.getArt().name(), b.getDeltaCents(), b.getStandDanachCents(), b.getCustomerCardId(),
                    namen.get(b.getCustomerId()), b.getStaffLabel(), b.getOrtId(), b.getGutscheinId(),
                    b.getStornoVonId(), b.getStorniertAm(), kartenNamen.get(b.getCardId()), false)).toList(),
                    p.getNumber(), p.getTotalPages(), p.getTotalElements());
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
                                b.getCreatedAt(), b.istStorniert())).toList())));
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
        long aufladbar = Math.max(0, Math.min(GuthabenRegeln.MAX_STAND_CENTS - konto.getStandCents(),
                monatsRest(cc.getId())));
        boolean darf = card.isActive() && schalter.darfVerkaufen(card.getShop());
        GuthabenBuchung b = letzteBuchung(cc.getId());
        return new GuthabenAntwort(cc.getId(), cc.getCustomer().getName(), card.getId(), card.getName(),
                konto.getStandCents(), konto.getGueltigBis(), konto.abgelaufen(heute()), aufladbar, darf, hinweis,
                b == null ? null : new LetzteBuchung(b.getId(), b.getArt().name(), b.getDeltaCents(),
                        b.getCreatedAt(), stornierbar(b, konto, kasse)));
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
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, StaffToken.NUR_MITARBEITER_TEXT);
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

    private CustomerCard ladeKundenkarte(String qrPayload, String shopId) {
        QrPayload qr = QrPayload.parse(qrPayload, kundenkarten);
        CustomerCard cc = kundenkarten.findByCustomer_IdAndCard_Id(qr.customerId(), qr.cardId())
                .orElseThrow(() -> new NoSuchElementException("Karte nicht gefunden"));
        if (!cc.getCard().getShop().getId().equals(shopId)) {
            throw new IllegalArgumentException("Diese Karte gehoert nicht zu deinem Shop");
        }
        if (!cc.getCard().isBalance()) throw new IllegalArgumentException("Das ist keine Guthabenkarte");
        return cc;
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
