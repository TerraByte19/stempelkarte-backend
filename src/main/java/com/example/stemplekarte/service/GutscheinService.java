package com.example.stemplekarte.service;

import com.example.stemplekarte.config.KundenLink;
import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.GeschenkAnlass;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Gutschein;
import com.example.stemplekarte.model.GutscheinStatus;
import com.example.stemplekarte.model.GuthabenBuchung;
import com.example.stemplekarte.model.GuthabenEreignis;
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
import java.util.ArrayList;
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
 * - Ging die Antwort verloren, bekommt derselbe Browser mit seinem
 *   Wiederhol-Schluessel dasselbe Ergebnis noch einmal (siehe Wiederholung).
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

    /** Dieser Name geht nicht (GeschenkText): 400 mit code NAME, den Text setzt die Seite. */
    public static class NameUngueltig extends IllegalArgumentException {
        NameUngueltig(String text) { super(text); }
    }

    /**
     * Name des Kunden beim Verkauf fehlt oder geht nicht (GeschenkText.kundenName):
     * 400 mit code NAME_FEHLT, NAME_ZU_LANG oder NAME_UNGUELTIG.
     */
    public static class KundenNameUngueltig extends IllegalArgumentException {
        public static final String FEHLT = "NAME_FEHLT", ZU_LANG = "NAME_ZU_LANG", UNGUELTIG = "NAME_UNGUELTIG";
        private final String code;
        KundenNameUngueltig(String code, String text) {
            super(text);
            this.code = code;
        }
        public String getCode() { return code; }
    }

    /**
     * Stornieren geht nur, solange niemand den Gutschein abgeholt hat: 409
     * (GlobalExceptionHandler), code = der Status, der im Weg steht.
     */
    public static class NichtStornierbar extends RuntimeException {
        private final GutscheinStatus status;
        NichtStornierbar(GutscheinStatus status) {
            super(switch (status) {
                case VERSCHENKT -> "Dieser Gutschein wurde schon verschenkt und lässt sich nicht mehr stornieren.";
                case GESPERRT -> "Der Kunde hat diesen Gutschein gesperrt, sein Geld ist noch da. "
                        + "Stornieren geht nicht mehr.";
                default -> "Dieser Gutschein wurde schon eingelöst und lässt sich nicht mehr stornieren.";
            });
            this.status = status;
        }
        public GutscheinStatus getStatus() { return status; }
    }

    private final GutscheinRepository gutscheine;
    private final GuthabenBuchungRepository buchungen;
    private final CardRepository karten;
    private final CustomerRepository kunden;
    private final CustomerCardRepository kundenkarten;
    private final GuthabenService guthaben;
    private final GuthabenSchalter schalter;
    private final GuthabenTagesgrenze tagesgrenze;
    private final GuthabenVerlauf verlauf;
    private final GuthabenTx tx;

    @Autowired(required = false)
    private WebhookService webhooks;

    @Value("${stempelkarte.base-url:}")
    private String baseUrl;

    public GutscheinService(GutscheinRepository gutscheine, GuthabenBuchungRepository buchungen,
                            CardRepository karten, CustomerRepository kunden, CustomerCardRepository kundenkarten,
                            GuthabenService guthaben, GuthabenSchalter schalter, GuthabenTagesgrenze tagesgrenze,
                            GuthabenVerlauf verlauf, GuthabenTx tx) {
        this.gutscheine = gutscheine;
        this.buchungen = buchungen;
        this.karten = karten;
        this.kunden = kunden;
        this.kundenkarten = kundenkarten;
        this.guthaben = guthaben;
        this.schalter = schalter;
        this.tagesgrenze = tagesgrenze;
        this.verlauf = verlauf;
        this.tx = tx;
    }

    // ── Ansichten, ohne JPA-Entitaeten ──────────────────────────────────

    /** url traegt den Kassen-Code, nur in dieser Antwort. */
    public record Ausgestellt(String id, String url, long betragCents, Instant codeBis) {}

    public record StatusAntwort(String id, String status) {}

    public record Storniert(String id, String status, long betragCents) {}

    /**
     * Ohne Nachricht und Namen: die sind privat. customerCardId erst nach dem
     * Einloesen. verschenktAm und gesperrtAm sind Verlauf und bleiben auch nach
     * einem neuen Code stehen, was gilt, sagt status. neuausstellungen: jeder
     * neue Code, aelteste zuerst. auffaellig: RUECKNAHME (Geraet in
     * storniertVon) und NEUER_CODE (Geraet in neuausstellungen), sonst leer.
     */
    public record GutscheinZeile(String id, Instant createdAt, long betragCents, String status, LocalDate gueltigBis,
                                 String staffLabel, String ortId, Instant verschenktAm, Instant eingeloestAm,
                                 Instant gesperrtAm, String customerCardId, Instant kassenCodeBis,
                                 Instant storniertAm, String storniertVon,
                                 List<GuthabenVerlauf.Neuausstellung> neuausstellungen, List<String> auffaellig,
                                 boolean idVerborgen) {
        /** Support-Zugang: wie GuthabenService.BuchungZeile. Offene Gutscheine haben noch keine Karte. */
        GutscheinZeile ohneId() {
            return new GutscheinZeile(id, createdAt, betragCents, status, gueltigBis, staffLabel, ortId, verschenktAm,
                    eingeloestAm, gesperrtAm, null, kassenCodeBis, storniertAm, storniertVon, neuausstellungen,
                    auffaellig, true);
        }
    }

    public record GutscheinSeite(List<GutscheinZeile> items, int page, int totalPages, long totalItems) {
        public GutscheinSeite fuerSupport() {
            return new GutscheinSeite(items.stream().map(GutscheinZeile::ohneId).toList(), page, totalPages, totalItems);
        }
    }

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

    /**
     * GET /geschenk/{token}. vonName und nachricht sind Fremdtext: immer escapen. Null, sobald grund gesetzt ist.
     * feier = welche Animation nach dem Auspacken laeuft (GeschenkAnlass.feier), nur aus der festen Liste.
     */
    public record GeschenkAnsicht(Grund grund, long betragCents, LocalDate gueltigBis, String vonName,
                                  String nachricht, LadenAnsicht laden, String feier) {}

    /** GET /g/verwalten/{token}: Seite des Kaeufers. status nie OFFEN. */
    public record VerwaltungAnsicht(GutscheinStatus status, boolean abgelaufen, long betragCents,
                                    LocalDate gueltigBis, String vonName, String nachricht, Instant verschenktAm,
                                    Instant eingeloestAm, Instant gesperrtAm, LadenAnsicht laden) {}

    /** url = Kartenseite, als Pfad auf dieser Adresse ("/g/karte/..."). Traegt den Seitencode: nie loggen. */
    public record Eingeloest(String url) {
        @Override
        public String toString() { return "Eingeloest[***]"; }
    }

    public record Verschenkt(String geschenkUrl, String verwaltungsUrl) {}

    public record NeuerLink(String geschenkUrl) {}

    /**
     * Ausweis fuer den Fall, dass die Antwort verloren geht: 32 Byte Zufall,
     * die der Browser VOR dem Senden erzeugt und sich merkt. Ohne ihn waere
     * der Gutschein verbraucht, und der Kunde kaeme nur ueber den Laden an
     * sein Geld.
     *
     * versuch zaehlt mit: eine abgebrochene Anfrage kann den Server erst nach
     * ihrer Wiederholung erreichen und darf dann nicht die Links toeten, die
     * der Kunde schon verschickt hat.
     */
    public record Wiederholung(String schluessel, int versuch) {
        public static final Wiederholung KEINE = new Wiederholung(null, 0);

        /** Der Schluessel taucht in keinem Log auf, auch nicht ueber einen Umweg. */
        @Override
        public String toString() { return "Wiederholung[versuch=" + versuch + "]"; }
    }

    static final String DASHBOARD = "Dashboard";
    private static final String FUER_MICH = "fuer-mich";
    private static final String VERSCHENKEN = "verschenken";
    private static final String SELBST = "verwalten-fuer-mich";
    private static final String EINLOESEN = "einloesen";

    // ── Kasse ───────────────────────────────────────────────────────────

    /**
     * Gutschein verkaufen. Derselbe Schluessel noch einmal (Antwort ging
     * verloren): kein zweiter Gutschein, sondern ein neuer Code fuer
     * denselben - der alte steht nur als Hash da und laesst sich nicht noch
     * einmal zeigen. Ist er schon abgeholt, 409. Anderer Betrag oder anderer
     * Name mit demselben Schluessel: 409 wie jeder andere Schluessel-Konflikt.
     *
     * kundenName ist Pflicht: der Verkaeufer fragt danach, beim Geschenk nach
     * dem des Beschenkten. Er wird beim Einloesen der Name auf der Karte.
     */
    public Ausgestellt ausstellen(long betragCents, String kundenName, String idempotencyKey, Kasse kasse) {
        GuthabenService.nichtAushilfe(kasse);
        String key = GuthabenRegeln.pruefeKey(idempotencyKey);
        if (betragCents < GuthabenRegeln.GUTSCHEIN_MIN_CENTS || betragCents > GuthabenRegeln.GUTSCHEIN_MAX_CENTS) {
            throw new IllegalArgumentException("Ein Gutschein geht von " + Geld.text(GuthabenRegeln.GUTSCHEIN_MIN_CENTS)
                    + " bis " + Geld.text(GuthabenRegeln.GUTSCHEIN_MAX_CENTS) + ".");
        }
        String name = GeschenkText.kundenName(kundenName);
        return guthaben.mitTagesgrenze(kasse, () -> {
            Shop shop = guthaben.sperreLaden(kasse.shop().getId());
            String alteId = gutscheine.sperrePerKey(shop.getId(), key).orElse(null);
            if (alteId != null) {
                Gutschein alt = gutscheine.findById(alteId).orElseThrow(GutscheinService::unbekannt);
                if (alt.getBetragCents() != betragCents) throw GuthabenService.keyKonflikt();
                // Null: Gutschein von vor dem Namen, oder storniert - dann sagt der Status, was los ist.
                if (alt.getKundenName() != null && !alt.getKundenName().equals(name)) {
                    throw GuthabenService.keyKonflikt();
                }
                if (alt.getStatus() == GutscheinStatus.STORNIERT) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Dieser Gutschein wurde inzwischen storniert. "
                            + "Bitte einen neuen verkaufen.");
                }
                if (alt.getStatus() != GutscheinStatus.OFFEN) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Dieser Gutschein wurde schon abgeholt.");
                }
                // Auch das ist ein neuer Code fuer einen bezahlten Gutschein: dieselben Regeln.
                amGeraetErlaubt(alt, kasse);
                return GuthabenTx.Ergebnis.von(neuAusgeben(alt, kasse.label(), kasse.ortId()));
            }
            if (buchungen.existsByShopIdAndIdempotenzKey(shop.getId(), key)) throw GuthabenService.keyKonflikt();

            schalter.pruefeVerkauf(shop);
            Card card = guthaben.aktiveKarte(shop).orElseThrow(() -> new IllegalArgumentException(
                    "Bitte zuerst im Dashboard eine Guthabenkarte anlegen."));
            if (!GuthabenService.giltHier(card, kasse, shop)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, KartenGeltung.GILT_NICHT);
            }
            Instant jetzt = jetzt();
            tagesgrenze.pruefe(shop, kasse, betragCents, jetzt);
            Gutschein g = Gutschein.ausstellen(card, betragCents, name, GuthabenRegeln.gueltigBis(jetzt),
                    kasse.label(), kasse.geraet(), kasse.ortId(), key, jetzt);
            Ausgestellt out = neuerCode(g);
            log.info("[GUTSCHEIN] ausgestellt id={} laden={} betrag={}", g.getId(), shop.getId(), betragCents);
            webhook(shop, "voucher.created", WebhookService.daten("voucherId", g.getId(), "cardId", card.getId(),
                    "amountCents", betragCents, "validUntil", g.getGueltigBis().toString(),
                    "staff", kasse.label(), "locationId", kasse.ortId()));
            return GuthabenTx.Ergebnis.von(out);
        });
    }

    /**
     * Neuer Code vom Scanner, nicht fuer Aushilfen: nur direkt nach dem Verkauf.
     * Wer einen verschenkten Gutschein neu ausstellt, macht den Link des Kunden
     * tot und koennte das Geld selbst einloesen - das darf nur der Inhaber.
     */
    public Ausgestellt neuerCode(String id, Kasse kasse) {
        GuthabenService.nichtAushilfe(kasse);
        return neuAusstellen(id, kasse.shop().getId(), kasse, kasse.label(), kasse.ortId());
    }

    /** Neuer Code aus dem Dashboard (Inhaber). */
    public Ausgestellt neuerCodeLaden(String id, Shop shop) {
        return neuAusstellen(id, shop.getId(), null, DASHBOARD, null);
    }

    static final String NUR_VERKAUFSGERAET = "Einen neuen Code gibt es am Scanner nur 30 Minuten nach dem Verkauf "
            + "und nur an dem Gerät, das den Gutschein verkauft hat. Danach beim Inhaber im Dashboard.";

    /**
     * Am Geraet nur ein Gutschein, den noch nie ein Kunde hatte, nur am Geraet,
     * das ihn verkauft hat, und nur in den ersten 30 Minuten. Ein neuer Code
     * macht den alten tot: ein anderes Geraet oder ein spaeterer Griff zum
     * Scanner koennte so einen bezahlten Gutschein an sich ziehen. verschenktAm
     * zaehlt mit: hat der Inhaber einen verschenkten neu ausgestellt, ist er
     * zwar wieder OFFEN, gehoert aber weiter dem Kunden. Geraet = Zaehlnummer,
     * die bleibt bei einem neuen Schluessel fuer dasselbe Geraet gleich. Alte
     * Gutscheine ohne Geraet: nur der Inhaber.
     */
    private void amGeraetErlaubt(Gutschein g, Kasse kasse) {
        if (g.getStatus() != GutscheinStatus.OFFEN || g.getVerschenktAm() != null) {
            throw new NurInhaber("Dieser Gutschein wurde schon verschenkt. Einen neuen Code gibt es nur beim Inhaber "
                    + "im Dashboard.");
        }
        boolean selbesGeraet = g.getGeraet() != null && g.getGeraet().equals(kasse.geraet());
        if (!selbesGeraet || jetzt().isAfter(g.getCreatedAt().plus(GuthabenRegeln.NEUER_CODE_FRIST))) {
            throw new NurInhaber(NUR_VERKAUFSGERAET);
        }
    }

    /** kasse null = Inhaber im Dashboard, ohne Geraete- und Zeitgrenze. */
    private Ausgestellt neuAusstellen(String id, String shopId, Kasse kasse, String wer, String ortId) {
        return tx.schreiben(() -> {
            Gutschein g = gutscheine.sperrePerId(id).flatMap(gutscheine::findById)
                    .filter(x -> x.getShopId().equals(shopId)).orElseThrow(GutscheinService::unbekannt);
            GutscheinStatus vorher = g.getStatus();
            if (vorher == GutscheinStatus.EINGELOEST) {
                throw new IllegalArgumentException("Dieser Gutschein wurde schon eingelöst.");
            }
            if (vorher == GutscheinStatus.STORNIERT) {
                throw new IllegalArgumentException("Dieser Gutschein wurde storniert. Bitte einen neuen verkaufen.");
            }
            if (kasse != null) amGeraetErlaubt(g, kasse);
            if (g.abgelaufen(heute())) {
                throw new IllegalArgumentException("Dieser Gutschein war bis "
                        + GuthabenRegeln.DATUM.format(g.getGueltigBis()) + " gültig.");
            }
            return GuthabenTx.Ergebnis.von(neuAusgeben(g, wer, ortId));
        });
    }

    /** Neuer Code fuer einen Gutschein, den es schon gab: immer mit Eintrag im Verlauf und Webhook. */
    private Ausgestellt neuAusgeben(Gutschein g, String wer, String ortId) {
        GutscheinStatus vorher = g.getStatus();
        verlauf.merke(GuthabenEreignis.neuerCode(g, wer, ortId, jetzt()));
        Ausgestellt out = neuerCode(g);
        log.info("[GUTSCHEIN] neuer Code id={} laden={} vorher={} von={}", g.getId(), g.getShopId(), vorher, wer);
        Card card = karten.findById(g.getCardId()).orElseThrow(GutscheinService::unbekannt);
        webhook(card.getShop(), "voucher.reissued", WebhookService.daten("voucherId", g.getId(), "cardId", g.getCardId(),
                "amountCents", g.getBetragCents(), "previousStatus", vorher.name(), "staff", wer, "locationId", ortId));
        return out;
    }

    /**
     * Versehentlich verkauft: vom Scanner, nicht fuer Aushilfen, hoechstens
     * 24 Stunden nach dem Verkauf. Fragt nicht nach dem Schalter - es kommt
     * kein neues Geld dazu.
     */
    public Storniert stornieren(String id, Kasse kasse) {
        GuthabenService.nichtAushilfe(kasse);
        return stornieren(id, kasse.shop().getId(), kasse.label(), kasse.ortId(), true);
    }

    /** Der Inhaber im Dashboard, ohne Zeitgrenze: auch Gutscheine, die nie jemand abgeholt hat. */
    public Storniert stornierenLaden(String id, Shop shop) {
        return stornieren(id, shop.getId(), DASHBOARD, null, false);
    }

    private Storniert stornieren(String id, String shopId, String wer, String ortId, boolean mitFrist) {
        return tx.schreiben(() -> {
            // Dieselbe Zeilensperre wie "Fuer mich" und "Verschenken": hat der
            // Kunde den Code eben abgeholt, steht hier schon sein Status.
            Gutschein g = gutscheine.sperrePerId(id).flatMap(gutscheine::findById)
                    .filter(x -> x.getShopId().equals(shopId)).orElseThrow(GutscheinService::unbekannt);
            if (g.getStatus() == GutscheinStatus.STORNIERT) return GuthabenTx.Ergebnis.von(storniert(g));
            if (g.getStatus() != GutscheinStatus.OFFEN) throw new NichtStornierbar(g.getStatus());
            if (mitFrist && jetzt().isAfter(g.getCreatedAt().plus(GuthabenRegeln.STORNO_FRIST))) {
                throw new IllegalArgumentException("Am Scanner geht das nur 24 Stunden lang. "
                        + "Der Inhaber kann den Gutschein im Dashboard stornieren.");
            }
            g.stornieren(wer, jetzt());
            gutscheine.saveAndFlush(g);
            log.info("[GUTSCHEIN] storniert id={} laden={} betrag={} von={}", id, shopId, g.getBetragCents(), wer);
            Card card = karten.findById(g.getCardId()).orElseThrow(GutscheinService::unbekannt);
            webhook(card.getShop(), "voucher.cancelled", WebhookService.daten("voucherId", g.getId(),
                    "cardId", g.getCardId(), "amountCents", g.getBetragCents(), "staff", wer, "locationId", ortId));
            return GuthabenTx.Ergebnis.von(storniert(g));
        });
    }

    private static Storniert storniert(Gutschein g) {
        return new Storniert(g.getId(), g.getStatus().name(), g.getBetragCents());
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
            var neu = verlauf.neuausstellungen(p.getContent().stream().map(Gutschein::getId).toList());
            return new GutscheinSeite(p.getContent().stream().map(g -> new GutscheinZeile(g.getId(), g.getCreatedAt(),
                    g.getBetragCents(), g.getStatus().name(), g.getGueltigBis(), g.getStaffLabel(), g.getOrtId(),
                    g.getVerschenktAm(), g.getEingeloestAm(), g.getGesperrtAm(), g.getCustomerCardId(),
                    g.getKassenCodeBis(), g.getStorniertAm(), g.getStorniertVon(),
                    neu.getOrDefault(g.getId(), List.of()), auffaellig(g, neu.containsKey(g.getId())), false)).toList(),
                    p.getNumber(), p.getTotalPages(), p.getTotalElements());
        });
    }

    private static List<String> auffaellig(Gutschein g, boolean neuAusgestellt) {
        List<String> out = new ArrayList<>();
        if (g.getStatus() == GutscheinStatus.STORNIERT) out.add(GuthabenAuffaellig.RUECKNAHME);
        if (neuAusgestellt) out.add(GuthabenAuffaellig.NEUER_CODE);
        return out;
    }

    /**
     * Kartenseite zu einem eingeloesten Gutschein. Fuer den Fall, dass beim
     * Einloesen die Antwort verloren ging: der Link ist verbraucht, die Karte
     * gibt es, aber niemand kennt ihre Adresse. Nur fuer den Inhaber.
     */
    public String kartenlink(String id, Shop shop) {
        return tx.lesen(() -> gutscheine.findById(id).filter(g -> g.getShopId().equals(shop.getId()))
                .map(Gutschein::getCustomerCardId).map(guthaben::kartenseite)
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
                    offen ? g.getVonName() : null, offen ? g.getNachricht() : null, laden(g),
                    offen ? GeschenkAnlass.feier(g.getAnlass(), heute()) : null);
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
        return fuerMich(kassenToken, language, Wiederholung.KEINE);
    }

    public Eingeloest fuerMich(String kassenToken, String language, Wiederholung w) {
        String wh = GutscheinToken.wiederholHash(FUER_MICH, w.schluessel());
        return tx.schreiben(() -> {
            Gutschein g = gesperrt(gutscheine.sperrePerKassenHash(GutscheinToken.hash(kassenToken)));
            Eingeloest schon = schonEingeloest(g, wh);
            if (schon != null) return GuthabenTx.Ergebnis.von(schon);
            pruefe(grundKasse(g));
            return einloesen(g, language, g.getKundenName(), null, null, wh);
        });
    }

    /** Verbraucht den Kassen-Code und erzeugt Geschenk-Link und Verwaltungs-Link. */
    public Verschenkt verschenken(String kassenToken, String vonName, String nachricht) {
        return verschenken(kassenToken, vonName, nachricht, null, Wiederholung.KEINE);
    }

    public Verschenkt verschenken(String kassenToken, String vonName, String nachricht, Wiederholung w) {
        return verschenken(kassenToken, vonName, nachricht, null, w);
    }

    /**
     * Wiederholt: neue Links, weil von den alten nur Hashes da sind. Nur
     * solange das Geschenk noch da liegt, und mit Name, Nachricht und
     * Anlass vom ersten Mal.
     *
     * anlass: Name aus GeschenkAnlass, leer = Automatisch, alles andere 400.
     */
    public Verschenkt verschenken(String kassenToken, String vonName, String nachricht, String anlass,
                                  Wiederholung w) {
        String wh = GutscheinToken.wiederholHash(VERSCHENKEN, w.schluessel());
        String von = GeschenkText.name(vonName);
        String text = GeschenkText.nachricht(nachricht);
        GeschenkAnlass anl = GeschenkAnlass.aus(anlass);
        return tx.schreiben(() -> {
            Gutschein g = gesperrt(gutscheine.sperrePerKassenHash(GutscheinToken.hash(kassenToken)));
            boolean nochmal = g.getStatus() == GutscheinStatus.VERSCHENKT && !g.abgelaufen(heute())
                    && darfWiederholen(g, wh, g.getVerschenktAm()) && w.versuch() >= g.getWiederholVersuch();
            if (!nochmal) pruefe(grundKasse(g));
            String geschenk = GutscheinToken.neu();
            String verwaltung = GutscheinToken.neu();
            if (nochmal) {
                g.linksErneut(GutscheinToken.hash(geschenk), GutscheinToken.hash(verwaltung), w.versuch());
            } else {
                g.verschenken(GutscheinToken.hash(geschenk), GutscheinToken.hash(verwaltung), von, text, anl,
                        jetzt(), wh, w.versuch());
            }
            gutscheine.saveAndFlush(g);
            log.info("[GUTSCHEIN] {} id={} laden={}", nochmal ? "verschenkt, Antwort wiederholt" : "verschenkt",
                    g.getId(), g.getShopId());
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
     * Der Kaeufer nimmt das Geschenk doch selbst. Ohne Nachricht und Namen,
     * auch ohne den aus dem Verkauf: die waren fuer jemand anderen gedacht.
     */
    public Eingeloest verwaltungFuerMich(String verwaltungsToken, String language) {
        return verwaltungFuerMich(verwaltungsToken, language, Wiederholung.KEINE);
    }

    public Eingeloest verwaltungFuerMich(String verwaltungsToken, String language, Wiederholung w) {
        String wh = GutscheinToken.wiederholHash(SELBST, w.schluessel());
        return tx.schreiben(() -> {
            Gutschein g = gesperrt(gutscheine.sperrePerVerwaltungsHash(GutscheinToken.hash(verwaltungsToken)));
            Eingeloest schon = schonEingeloest(g, wh);
            if (schon != null) return GuthabenTx.Ergebnis.von(schon);
            pruefe(grundVerwalten(g));
            if (g.abgelaufen(heute())) throw new Vorbei(Grund.ABGELAUFEN);
            return einloesen(g, language, null, null, null, wh);
        });
    }

    /** "Pack mich in dein Wallet". */
    public Eingeloest einloesen(String geschenkToken, String language) {
        return einloesen(geschenkToken, language, Wiederholung.KEINE);
    }

    public Eingeloest einloesen(String geschenkToken, String language, Wiederholung w) {
        String wh = GutscheinToken.wiederholHash(EINLOESEN, w.schluessel());
        return tx.schreiben(() -> {
            Gutschein g = gesperrt(gutscheine.sperrePerGeschenkHash(GutscheinToken.hash(geschenkToken)));
            Eingeloest schon = schonEingeloest(g, wh);
            if (schon != null) return GuthabenTx.Ergebnis.von(schon);
            pruefe(grundGeschenk(g));
            return einloesen(g, language, g.getKundenName(), g.getNachricht(), g.getVonName(), wh);
        });
    }

    /**
     * Aus dem Gutschein wird eine Karte: eigener Kunde ohne Mail, Kundenkarte,
     * Konto und Buchung in EINER Transaktion. Unabhaengig davon, ob der Laden
     * Karten ohne Anmeldung ausgibt - das Geld ist bezahlt. Kein
     * Willkommensgeschenk, keine Werbe-Einwilligung, kein "Kunde wirbt Kunde".
     *
     * kundenName: wie der Verkaeufer ihn eingetragen hat, bei "Fuer mich" und
     * beim Geschenk. Nimmt der Kaeufer ein Geschenk doch selbst, nicht: der
     * Name war dann meist der des Beschenkten. Null = Kunde ohne Namen wie
     * bisher, auch bei Gutscheinen von vor dem Namen. Der Name des
     * Schenkenden (von) ist etwas anderes, er steht nur hinten bei der Nachricht.
     */
    private GuthabenTx.Ergebnis<Eingeloest> einloesen(Gutschein g, String language, String kundenName,
                                                      String nachricht, String von, String wiederholHash) {
        Card card = karten.findById(g.getCardId()).orElseThrow(GutscheinService::unbekannt);
        Customer kunde = Customer.createOhneMail(kundenName);
        String sprache = Texts.gewaehlt(language);
        if (sprache != null) kunde.setLanguage(sprache);
        kunde = kunden.save(kunde);
        CustomerCard cc = kundenkarten.save(CustomerCard.create(kunde, card));
        GuthabenBuchung b = guthaben.eroeffnen(cc, g, nachricht, von);
        g.eingeloest(cc.getId(), b.getCreatedAt(), wiederholHash);
        gutscheine.saveAndFlush(g);
        log.info("[GUTSCHEIN] eingeloest id={} laden={} karte={}", g.getId(), g.getShopId(), cc.getId());
        webhook(card.getShop(), "voucher.redeemed", WebhookService.daten("voucherId", g.getId(),
                "customerId", kunde.getId(), "cardId", card.getId(), "customerCardId", cc.getId(),
                "bookingId", b.getId(), "amountCents", g.getBetragCents(), "balanceCents", b.getStandDanachCents()));
        return new GuthabenTx.Ergebnis<>(kartenadresse(cc.getId()), () -> guthaben.melden(b));
    }

    // ── Helfer ──────────────────────────────────────────────────────────

    private Eingeloest kartenadresse(String customerCardId) {
        return new Eingeloest(guthaben.kartenpfad(customerCardId));
    }

    /**
     * Dieselbe Karte noch einmal, wenn dieser Browser sie eben selbst geholt
     * hat. Schreibt nichts: keine zweite Karte, keine Buchung, kein Push.
     * Null = keine Wiederholung, dann gilt, was immer gilt.
     */
    private Eingeloest schonEingeloest(Gutschein g, String wiederholHash) {
        if (g.getStatus() != GutscheinStatus.EINGELOEST || g.getCustomerCardId() == null
                || !darfWiederholen(g, wiederholHash, g.getEingeloestAm())) return null;
        if (!kundenkarten.existsById(g.getCustomerCardId())) return null;
        log.info("[GUTSCHEIN] eingeloest, Antwort wiederholt id={} laden={}", g.getId(), g.getShopId());
        return kartenadresse(g.getCustomerCardId());
    }

    private boolean darfWiederholen(Gutschein g, String wiederholHash, Instant seit) {
        return GutscheinToken.gleich(g.getWiederholHash(), wiederholHash)
                && !jetzt().isAfter(seit.plus(GuthabenRegeln.WIEDERHOL_FRIST));
    }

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

    private static Grund grundVerwalten(Gutschein g) {
        return g.getStatus() == GutscheinStatus.EINGELOEST ? Grund.VERWENDET : null;
    }

    private static void pruefe(Grund grund) {
        if (grund != null) throw new Vorbei(grund);
    }

    private Gutschein zumVerwalten(String token) {
        Gutschein g = gesperrt(gutscheine.sperrePerVerwaltungsHash(GutscheinToken.hash(token)));
        pruefe(grundVerwalten(g));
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

    /** Anfang aller Links, die hier entstehen. Die Seiten nehmen nur Geschenk-Links an, die so beginnen. */
    public String basis() { return KundenLink.basis(baseUrl); }

    private String geschenkUrl(String token) { return basis() + "/geschenk/" + token; }

    private Instant jetzt() { return guthaben.jetzt().truncatedTo(ChronoUnit.MICROS); }

    private LocalDate heute() { return GuthabenRegeln.tag(guthaben.jetzt()); }

    private void webhook(Shop shop, String typ, java.util.Map<String, Object> daten) {
        if (webhooks != null) webhooks.melde(shop, typ, daten);
    }
}
