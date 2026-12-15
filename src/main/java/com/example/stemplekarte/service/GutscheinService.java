package com.example.stemplekarte.service;

import com.example.stemplekarte.config.KundenLink;
import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Gutschein;
import com.example.stemplekarte.model.GutscheinStatus;
import com.example.stemplekarte.model.GuthabenBuchung;
import com.example.stemplekarte.model.GuthabenKonto;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.GuthabenBuchungRepository;
import com.example.stemplekarte.repository.GutscheinRepository;
import com.example.stemplekarte.service.GuthabenService.Kasse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

/**
 * Geschenk-Gutschein: an der Kasse verkauft, vom Kaeufer selbst genommen
 * oder verschenkt, am Ende eine Guthabenkarte (Zustaende: GutscheinStatus).
 *
 * Regeln, an denen nichts vorbei darf:
 * - Die ansehen-Methoden aendern nie etwas. WhatsApp und Browser laden Links
 *   vorab - ein GET, das einloest, verbraeuchte das Geschenk beim Verschicken.
 * - Jeder Wechsel sperrt die Zeile und prueft den Zustand danach noch einmal.
 *   Von zwei gleichzeitigen gewinnt genau einer.
 * - Geld verschwindet nie: ein toter oder verlorener Link laesst sich immer
 *   durch einen neuen Code ersetzen, solange nicht eingeloest wurde.
 * - Tokens stehen nur in der Antwort, nie im Log und nie in der Datenbank.
 *
 * Nichts ausser dem Ausstellen fragt nach Schalter oder Testphase.
 */
@Service
public class GutscheinService {

    private static final Logger log = LoggerFactory.getLogger(GutscheinService.class);

    /** Warum ein Link nicht (mehr) geht: 410 mit diesem Namen als code. */
    public enum Grund {
        VERWENDET("Dieser Link wurde schon verwendet."),
        GESPERRT("Dieser Link wurde gesperrt."),
        ABGELAUFEN("Dieser Link ist abgelaufen.");

        private final String text;
        Grund(String text) { this.text = text; }
    }

    /** 410 (GlobalExceptionHandler). */
    public static class Vorbei extends RuntimeException {
        private final Grund grund;
        public Vorbei(Grund grund) {
            super(grund.text);
            this.grund = grund;
        }
        public Grund getGrund() { return grund; }
    }

    private final GutscheinRepository gutscheine;
    private final GuthabenBuchungRepository buchungen;
    private final CardRepository karten;
    private final CustomerRepository kunden;
    private final CustomerCardRepository kundenkarten;
    private final GuthabenService guthaben;
    private final GuthabenSchalter schalter;
    private final GuthabenTx tx;

    @Autowired(required = false)
    private WebhookService webhooks;

    @Value("${stempelkarte.base-url:}")
    private String baseUrl;

    public GutscheinService(GutscheinRepository gutscheine, GuthabenBuchungRepository buchungen,
                            CardRepository karten, CustomerRepository kunden, CustomerCardRepository kundenkarten,
                            GuthabenService guthaben, GuthabenSchalter schalter, GuthabenTx tx) {
        this.gutscheine = gutscheine;
        this.buchungen = buchungen;
        this.karten = karten;
        this.kunden = kunden;
        this.kundenkarten = kundenkarten;
        this.guthaben = guthaben;
        this.schalter = schalter;
        this.tx = tx;
    }

    // ── Ansichten, ohne JPA-Entitaeten ──────────────────────────────────

    /** url traegt den Kassen-Code, nur in dieser Antwort. */
    public record Ausgestellt(String id, String url, long betragCents, Instant codeBis) {}

    public record StatusAntwort(String id, String status) {}

    /** Ohne Nachricht und Namen: die sind privat. customerCardId erst nach dem Einloesen. */
    public record GutscheinZeile(String id, Instant createdAt, long betragCents, String status, LocalDate gueltigBis,
                                 String staffLabel, String ortId, Instant verschenktAm, Instant eingeloestAm,
                                 Instant gesperrtAm, String customerCardId) {}

    public record GutscheinSeite(List<GutscheinZeile> items, int page, int totalPages, long totalItems) {}

    /** Farben und Bilder der Guthabenkarte, Name und Sprache des Ladens. */
    public record LadenAnsicht(String name, String kartenName, String logoUrl, String heroImageUrl,
                               String colorBackground, String colorForeground, String colorLabel, String language,
                               String nameColor) {

        /** Logo und Farbe der Karte, sonst die des Ladens - wie auf den anderen Kundenseiten. */
        public static LadenAnsicht von(Card c) {
            Shop s = c.getShop();
            return new LadenAnsicht(s.getName(), c.getName(), sonst(c.getLogoUrl(), s.getLogoUrl()),
                    c.getHeroImageUrl(), sonst(c.getColorBackground(), s.getColorBackground()),
                    c.getColorForeground(), c.getColorLabel(), Texts.sprache(s), s.getNameColor());
        }

        private static String sonst(String wert, String ersatz) {
            return wert != null && !wert.isBlank() ? wert : ersatz;
        }
    }

    /** GET /g/{kassenToken}. grund null = Auswahl zeigen, sonst nur den Grund (Betrag ist dann 0). */
    public record KassenAnsicht(Grund grund, long betragCents, LocalDate gueltigBis, Instant codeBis,
                                LadenAnsicht laden) {}

    /** GET /geschenk/{token}. vonName und nachricht sind Fremdtext: immer escapen. Null, sobald grund gesetzt ist. */
    public record GeschenkAnsicht(Grund grund, long betragCents, LocalDate gueltigBis, String vonName,
                                  String nachricht, LadenAnsicht laden) {}

    /** GET /g/verwalten/{token}: Seite des Kaeufers. status nie OFFEN. */
    public record VerwaltungAnsicht(GutscheinStatus status, boolean abgelaufen, long betragCents,
                                    LocalDate gueltigBis, String vonName, String nachricht, Instant verschenktAm,
                                    Instant eingeloestAm, Instant gesperrtAm, LadenAnsicht laden) {}

    /** url = Kartenseite, als Pfad auf dieser Adresse ("/karte/CUST-.../CARD-..."). */
    public record Eingeloest(String url) {}

    public record Verschenkt(String geschenkUrl, String verwaltungsUrl) {}

    public record NeuerLink(String geschenkUrl) {}

    // ── Kasse ───────────────────────────────────────────────────────────

    /**
     * Gutschein verkaufen. Derselbe Schluessel noch einmal (Antwort ging
     * verloren): kein zweiter Gutschein, sondern ein neuer Code fuer
     * denselben - der alte steht nur als Hash da und laesst sich nicht noch
     * einmal zeigen. Ist er schon abgeholt, 409.
     */
    public Ausgestellt ausstellen(long betragCents, String idempotencyKey, Kasse kasse) {
        String key = GuthabenRegeln.pruefeKey(idempotencyKey);
        if (betragCents < GuthabenRegeln.GUTSCHEIN_MIN_CENTS || betragCents > GuthabenRegeln.GUTSCHEIN_MAX_CENTS) {
            throw new IllegalArgumentException("Ein Gutschein geht von " + Geld.text(GuthabenRegeln.GUTSCHEIN_MIN_CENTS)
                    + " bis " + Geld.text(GuthabenRegeln.GUTSCHEIN_MAX_CENTS) + ".");
        }
        return tx.schreiben(() -> {
            Shop shop = guthaben.sperreLaden(kasse.shop().getId());
            String alteId = gutscheine.sperrePerKey(shop.getId(), key).orElse(null);
            if (alteId != null) {
                Gutschein alt = gutscheine.findById(alteId).orElseThrow(GutscheinService::unbekannt);
                if (alt.getBetragCents() != betragCents) throw GuthabenService.keyKonflikt();
                if (alt.getStatus() != GutscheinStatus.OFFEN) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Dieser Gutschein wurde schon abgeholt.");
                }
                return GuthabenTx.Ergebnis.von(neuerCode(alt));
            }
            if (buchungen.existsByShopIdAndIdempotenzKey(shop.getId(), key)) throw GuthabenService.keyKonflikt();

            schalter.pruefe(shop);
            TarifPruefung.pruefeTestphase(shop);
            Card card = guthaben.aktiveKarte(shop).orElseThrow(() -> new IllegalArgumentException(
                    "Bitte zuerst im Dashboard eine Guthabenkarte anlegen."));
            if (!GuthabenService.giltHier(card, shop, kasse.ortId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, KartenGeltung.GILT_NICHT);
            }
            Instant jetzt = jetzt();
            Gutschein g = Gutschein.ausstellen(card, betragCents, GuthabenRegeln.gueltigBis(jetzt), kasse.label(),
                    kasse.ortId(), key, jetzt);
            Ausgestellt out = neuerCode(g);
            log.info("[GUTSCHEIN] ausgestellt id={} laden={} betrag={}", g.getId(), shop.getId(), betragCents);
            webhook(shop, "voucher.created", WebhookService.daten("voucherId", g.getId(), "cardId", card.getId(),
                    "amountCents", betragCents, "validUntil", g.getGueltigBis().toString(),
                    "staff", kasse.label(), "locationId", kasse.ortId()));
            return GuthabenTx.Ergebnis.von(out);
        });
    }

    /**
     * Neuer Code vom Scanner. Jeder im Team, solange der Gutschein OFFEN ist;
     * einen verschenkten oder gesperrten neu auszustellen macht den Link eines
     * Kunden tot und ist deshalb nichts fuer Aushilfen.
     */
    public Ausgestellt neuerCode(String id, Kasse kasse) {
        return neuAusstellen(id, kasse.shop().getId(), !kasse.aushilfe(), kasse.label());
    }

    /** Neuer Code aus dem Dashboard (Inhaber). */
    public Ausgestellt neuerCodeLaden(String id, Shop shop) {
        return neuAusstellen(id, shop.getId(), true, "Dashboard");
    }

    private Ausgestellt neuAusstellen(String id, String shopId, boolean auchVergebene, String wer) {
        return tx.schreiben(() -> {
            Gutschein g = gutscheine.sperrePerId(id).flatMap(gutscheine::findById)
                    .filter(x -> x.getShopId().equals(shopId)).orElseThrow(GutscheinService::unbekannt);
            GutscheinStatus vorher = g.getStatus();
            if (vorher == GutscheinStatus.EINGELOEST) {
                throw new IllegalArgumentException("Dieser Gutschein wurde schon eingelöst.");
            }
            if (vorher != GutscheinStatus.OFFEN && !auchVergebene) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        com.example.stemplekarte.model.StaffToken.NUR_MITARBEITER_TEXT);
            }
            if (g.abgelaufen(heute())) {
                throw new IllegalArgumentException("Dieser Gutschein war bis "
                        + GuthabenRegeln.DATUM.format(g.getGueltigBis()) + " gültig.");
            }
            Ausgestellt out = neuerCode(g);
            log.info("[GUTSCHEIN] neuer Code id={} laden={} vorher={} von={}", id, shopId, vorher, wer);
            return GuthabenTx.Ergebnis.von(out);
        });
    }

    private Ausgestellt neuerCode(Gutschein g) {
        String token = GutscheinToken.neu();
        g.neuerKassenCode(GutscheinToken.hash(token), jetzt().plus(GuthabenRegeln.KASSEN_CODE_FRIST));
        gutscheine.saveAndFlush(g);
        return new Ausgestellt(g.getId(), basis() + "/g/" + token, g.getBetragCents(), g.getKassenCodeBis());
    }

    /** Der Scanner fragt alle zwei Sekunden, ob der Kunde den Code schon geholt hat. */
    public StatusAntwort status(String id, Shop shop) {
        return tx.lesen(() -> gutscheine.findById(id).filter(g -> g.getShopId().equals(shop.getId()))
                .map(g -> new StatusAntwort(g.getId(), g.getStatus().name()))
                .orElseThrow(GutscheinService::unbekannt));
    }

    public GutscheinSeite liste(Shop shop, int seite) {
        return tx.lesen(() -> {
            Page<Gutschein> p = gutscheine.findByShopIdOrderByCreatedAtDescIdDesc(shop.getId(),
                    PageRequest.of(Math.max(0, seite), GuthabenService.SEITE));
            return new GutscheinSeite(p.getContent().stream().map(g -> new GutscheinZeile(g.getId(), g.getCreatedAt(),
                    g.getBetragCents(), g.getStatus().name(), g.getGueltigBis(), g.getStaffLabel(), g.getOrtId(),
                    g.getVerschenktAm(), g.getEingeloestAm(), g.getGesperrtAm(), g.getCustomerCardId())).toList(),
                    p.getNumber(), p.getTotalPages(), p.getTotalElements());
        });
    }

    /**
     * Kartenseite zu einem eingeloesten Gutschein. Fuer den Fall, dass beim
     * Einloesen die Antwort verloren ging: der Link ist verbraucht, die Karte
     * gibt es, aber niemand kennt ihre Adresse. Nur fuer den Inhaber.
     */
    public String kartenlink(String id, Shop shop) {
        return tx.lesen(() -> gutscheine.findById(id).filter(g -> g.getShopId().equals(shop.getId()))
                .map(Gutschein::getCustomerCardId).flatMap(kundenkarten::findById)
                .map(guthaben::kartenseite)
                .orElseThrow(() -> new NoSuchElementException("Zu diesem Gutschein gibt es keine Karte.")));
    }

    // ── Kunde: ansehen (aendert nie etwas) ──────────────────────────────

    public KassenAnsicht ansehenKasse(String token) {
        String hash = GutscheinToken.hash(token);
        return tx.lesen(() -> {
            Gutschein g = gutscheine.findByKassenHash(hash).orElseThrow(GutscheinToken::unbekannt);
            Grund grund = grundKasse(g);
            return new KassenAnsicht(grund, grund == null ? g.getBetragCents() : 0, g.getGueltigBis(),
                    g.getKassenCodeBis(), laden(g));
        });
    }

    public GeschenkAnsicht ansehenGeschenk(String token) {
        String hash = GutscheinToken.hash(token);
        return tx.lesen(() -> {
            Gutschein g = gutscheine.findByGeschenkHash(hash).orElseThrow(GutscheinToken::unbekannt);
            Grund grund = grundGeschenk(g);
            boolean offen = grund == null;
            return new GeschenkAnsicht(grund, offen ? g.getBetragCents() : 0, g.getGueltigBis(),
                    offen ? g.getVonName() : null, offen ? g.getNachricht() : null, laden(g));
        });
    }

    public VerwaltungAnsicht ansehenVerwaltung(String token) {
        String hash = GutscheinToken.hash(token);
        return tx.lesen(() -> verwaltung(gutscheine.findByVerwaltungsHash(hash)
                .orElseThrow(GutscheinToken::unbekannt)));
    }

    private VerwaltungAnsicht verwaltung(Gutschein g) {
        return new VerwaltungAnsicht(g.getStatus(), g.abgelaufen(heute()), g.getBetragCents(), g.getGueltigBis(),
                g.getVonName(), g.getNachricht(), g.getVerschenktAm(), g.getEingeloestAm(), g.getGesperrtAm(),
                laden(g));
    }

    // ── Kunde: aendern ──────────────────────────────────────────────────

    /** Der Kaeufer behaelt den Gutschein selbst. */
    public Eingeloest fuerMich(String kassenToken, String language) {
        return tx.schreiben(() -> {
            Gutschein g = gesperrt(gutscheine.sperrePerKassenHash(GutscheinToken.hash(kassenToken)));
            pruefe(grundKasse(g));
            return einloesen(g, language, null, null);
        });
    }

    /** Verbraucht den Kassen-Code und erzeugt Geschenk-Link und Verwaltungs-Link. */
    public Verschenkt verschenken(String kassenToken, String vonName, String nachricht) {
        String von = sauber(vonName, GuthabenKonto.VON_MAX, "Der Name", false);
        String text = sauber(nachricht, GuthabenKonto.NACHRICHT_MAX, "Die Nachricht", true);
        return tx.schreiben(() -> {
            Gutschein g = gesperrt(gutscheine.sperrePerKassenHash(GutscheinToken.hash(kassenToken)));
            pruefe(grundKasse(g));
            String geschenk = GutscheinToken.neu();
            String verwaltung = GutscheinToken.neu();
            g.verschenken(GutscheinToken.hash(geschenk), GutscheinToken.hash(verwaltung), von, text, jetzt());
            gutscheine.saveAndFlush(g);
            log.info("[GUTSCHEIN] verschenkt id={} laden={}", g.getId(), g.getShopId());
            return GuthabenTx.Ergebnis.von(new Verschenkt(geschenkUrl(geschenk),
                    basis() + "/g/verwalten/" + verwaltung));
        });
    }

    /** Nur der Link stirbt, das Geld bleibt. Zweimal sperren ist kein Fehler. */
    public VerwaltungAnsicht sperren(String verwaltungsToken) {
        return tx.schreiben(() -> {
            Gutschein g = zumVerwalten(verwaltungsToken);
            if (g.getStatus() != GutscheinStatus.GESPERRT) {
                g.sperren(jetzt());
                gutscheine.saveAndFlush(g);
                log.info("[GUTSCHEIN] gesperrt id={} laden={}", g.getId(), g.getShopId());
            }
            return GuthabenTx.Ergebnis.von(verwaltung(g));
        });
    }

    /** Link verloren oder gesperrt: ein neuer, der alte ist tot. */
    public NeuerLink neuerLink(String verwaltungsToken) {
        return tx.schreiben(() -> {
            Gutschein g = zumVerwalten(verwaltungsToken);
            if (g.abgelaufen(heute())) throw new Vorbei(Grund.ABGELAUFEN);
            String geschenk = GutscheinToken.neu();
            g.neuerGeschenkLink(GutscheinToken.hash(geschenk));
            gutscheine.saveAndFlush(g);
            log.info("[GUTSCHEIN] neuer Link id={} laden={}", g.getId(), g.getShopId());
            return GuthabenTx.Ergebnis.von(new NeuerLink(geschenkUrl(geschenk)));
        });
    }

    /**
     * Der Kaeufer nimmt das Geschenk doch selbst. Ohne Nachricht und Namen:
     * die waren fuer jemand anderen gedacht.
     */
    public Eingeloest verwaltungFuerMich(String verwaltungsToken, String language) {
        return tx.schreiben(() -> {
            Gutschein g = zumVerwalten(verwaltungsToken);
            if (g.abgelaufen(heute())) throw new Vorbei(Grund.ABGELAUFEN);
            return einloesen(g, language, null, null);
        });
    }

    /** "Pack mich in dein Wallet". */
    public Eingeloest einloesen(String geschenkToken, String language) {
        return tx.schreiben(() -> {
            Gutschein g = gesperrt(gutscheine.sperrePerGeschenkHash(GutscheinToken.hash(geschenkToken)));
            pruefe(grundGeschenk(g));
            return einloesen(g, language, g.getNachricht(), g.getVonName());
        });
    }

    /**
     * Aus dem Gutschein wird eine Karte: eigener Kunde ohne Mail, Kundenkarte,
     * Konto und Buchung in EINER Transaktion. Unabhaengig davon, ob der Laden
     * Karten ohne Anmeldung ausgibt - das Geld ist bezahlt. Kein
     * Willkommensgeschenk, keine Werbe-Einwilligung, kein "Kunde wirbt Kunde".
     */
    private GuthabenTx.Ergebnis<Eingeloest> einloesen(Gutschein g, String language, String nachricht, String von) {
        Card card = karten.findById(g.getCardId()).orElseThrow(GutscheinService::unbekannt);
        Customer kunde = Customer.createOhneMail();
        String sprache = Texts.gewaehlt(language);
        if (sprache != null) kunde.setLanguage(sprache);
        kunde = kunden.save(kunde);
        CustomerCard cc = kundenkarten.save(CustomerCard.create(kunde, card));
        GuthabenBuchung b = guthaben.eroeffnen(cc, g, nachricht, von);
        g.eingeloest(cc.getId(), b.getCreatedAt());
        gutscheine.saveAndFlush(g);
        log.info("[GUTSCHEIN] eingeloest id={} laden={} karte={}", g.getId(), g.getShopId(), cc.getId());
        webhook(card.getShop(), "voucher.redeemed", WebhookService.daten("voucherId", g.getId(),
                "customerId", kunde.getId(), "cardId", card.getId(), "customerCardId", cc.getId(),
                "bookingId", b.getId(), "amountCents", g.getBetragCents(), "balanceCents", b.getStandDanachCents()));
        return new GuthabenTx.Ergebnis<>(new Eingeloest("/karte/" + kunde.getId() + "/" + card.getId()),
                () -> guthaben.melden(b));
    }

    // ── Helfer ──────────────────────────────────────────────────────────

    /** Der Kassen-Code ist nach "Fuer mich" und nach "Verschenken" verbraucht, egal was danach kommt. */
    private Grund grundKasse(Gutschein g) {
        if (g.getStatus() != GutscheinStatus.OFFEN) return Grund.VERWENDET;
        return g.abgelaufen(heute()) || jetzt().isAfter(g.getKassenCodeBis()) ? Grund.ABGELAUFEN : null;
    }

    private Grund grundGeschenk(Gutschein g) {
        if (g.getStatus() == GutscheinStatus.GESPERRT) return Grund.GESPERRT;
        if (g.getStatus() != GutscheinStatus.VERSCHENKT) return Grund.VERWENDET;
        return g.abgelaufen(heute()) ? Grund.ABGELAUFEN : null;
    }

    private static void pruefe(Grund grund) {
        if (grund != null) throw new Vorbei(grund);
    }

    private Gutschein zumVerwalten(String token) {
        Gutschein g = gesperrt(gutscheine.sperrePerVerwaltungsHash(GutscheinToken.hash(token)));
        if (g.getStatus() == GutscheinStatus.EINGELOEST) throw new Vorbei(Grund.VERWENDET);
        return g;
    }

    /** Erst gesperrt, dann geladen: der Zustand ist der von jetzt, nicht der vor dem Warten. */
    private Gutschein gesperrt(Optional<String> id) {
        return id.flatMap(gutscheine::findById).orElseThrow(GutscheinToken::unbekannt);
    }

    private LadenAnsicht laden(Gutschein g) {
        return LadenAnsicht.von(karten.findById(g.getCardId()).orElseThrow(GutscheinService::unbekannt));
    }

    private static NoSuchElementException unbekannt() {
        return new NoSuchElementException("Gutschein nicht gefunden");
    }

    /**
     * Fremdtext fuer eine andere Person: Steuerzeichen raus (Postgres nimmt
     * kein NUL an) und die unsichtbaren Richtungs-Umschalter, mit denen sich
     * der Rest der Seite umdrehen liesse. Escapen muss trotzdem die Seite.
     */
    static String sauber(String s, int max, String feld, boolean zeilen) {
        if (s == null) return null;
        String t = s.replace("\r\n", "\n").replace('\r', '\n')
                .replaceAll("[\\u202A-\\u202E\\u2066-\\u2069]", "");
        t = t.replaceAll(zeilen ? "[\\p{Cntrl}&&[^\\n]]" : "\\p{Cntrl}", " ").strip();
        if (t.length() > max) {
            throw new IllegalArgumentException(feld + " darf höchstens " + max + " Zeichen haben");
        }
        return t.isEmpty() ? null : t;
    }

    private String basis() { return KundenLink.basis(baseUrl); }

    private String geschenkUrl(String token) { return basis() + "/geschenk/" + token; }

    private Instant jetzt() { return guthaben.jetzt().truncatedTo(ChronoUnit.MICROS); }

    private LocalDate heute() { return GuthabenRegeln.tag(guthaben.jetzt()); }

    private void webhook(Shop shop, String typ, java.util.Map<String, Object> daten) {
        if (webhooks != null) webhooks.melde(shop, typ, daten);
    }
}
