package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Farbe;
import com.example.stemplekarte.model.Reward;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.service.Drossel;
import com.example.stemplekarte.service.RewardService;
import org.hibernate.Hibernate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * "In meinem Wallet testen" im Karten-Editor: der Laden legt eine
 * Testkarte mit dem AKTUELLEN Design (auch ungespeichert) in sein eigenes
 * Wallet und sieht genau, was seine Kunden sehen.
 *
 * <p>Die Testkarte ist kein Kunde und keine Kundenkarte: nichts davon wird
 * gespeichert (Card#vorschauKopie, CustomerCard#vorschau), sie zaehlt in
 * keiner Statistik und bekommt keine Mitteilung, Kampagne oder Automation -
 * die laufen alle ueber gespeicherte Kundenkarten. Apple: ohne
 * webServiceURL, also ohne Anmeldung und Updates.
 *
 * <p>Ablauf: der Editor schickt das Design mit seinem Login (POST), hier
 * wird geprueft wie beim Speichern, der Pass gebaut und hinter einem
 * zufaelligen Link fuer {@link #GUELTIG} abgelegt. Den Link oeffnet das
 * Handy ohne Login - Safari braucht eine echte Adresse mit dem Typ
 * application/vnd.apple.pkpass, mit einem Blob klappt das auf dem iPhone
 * nicht zuverlaessig. Am Rechner zeigt der Editor denselben Link als
 * QR-Code.
 *
 * <p>Bilder: nur Adressen, die schon an dieser Karte oder diesem Laden
 * haengen. Im Editor wird jedes Bild beim Hochladen sofort gespeichert,
 * ungespeichert kann nur "entfernt" sein. So kann hier niemand den Server
 * eine fremde Adresse abrufen lassen.
 */
@Service
public class WalletVorschau {

    private static final Logger log = LoggerFactory.getLogger(WalletVorschau.class);

    /** So lange gilt der Link (und damit der QR-Code am Rechner). */
    static final Duration GUELTIG = Duration.ofMinutes(10);
    /** Hoechstens so viele Links liegen gleichzeitig im Speicher. */
    static final int MAX_LINKS = 200;
    /** Je Laden, Apple und Google zusammen: ein Pass zu signieren kostet. */
    static final int MAX_JE_MINUTE = 5;
    static final int MAX_JE_STUNDE = 30;

    /** Wie StampDesignController.MAX_NAME (Kartenname beim Speichern). */
    static final int MAX_NAME = 18;
    /** Spalte reward_text (255) - laenger liesse sich auch nicht speichern. */
    static final int MAX_BELOHNUNG = 255;

    public static final String PFAD = "/api/public/wallet-vorschau/";

    // Stil-Werte (walletStyle, stampIconType, stampPreset, emptyStampStyle):
    // beim Speichern ungeprueft; hier wenigstens kurz und nur Buchstaben.
    private static final Pattern STIL = Pattern.compile("[A-Za-z_]{1,20}");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{32}");

    /**
     * Das Design aus dem Editor. null = wie gespeichert. Bilder: "" =
     * entfernt, sonst eine Adresse, die schon an Karte oder Laden haengt.
     * sprache: Sprache der Testkarte (de, en, ar, tr), sonst Deutsch.
     */
    public record Design(String name, String rewardText, Integer rewardThreshold, String walletName,
                         String colorBackground, String colorForeground, String colorLabel,
                         String logoUrl, String heroImageUrl, String stripImageUrl,
                         String walletStyle, String stampIconType, String stampPreset,
                         String stampColor, String emptyStampStyle, List<String> stampIconUrls,
                         String sprache) {}

    /** Adresse fuer das Handy (oder den QR-Code) und bis wann sie gilt. */
    public record Link(String url, Instant gueltigBis) {}

    /** Was hinter einem Link liegt: der fertige Apple-Pass oder die Google-Adresse. */
    public record Abholung(byte[] pkpass, String dateiname, String googleUrl) {}

    private record Eintrag(Abholung abholung, Instant bis) {}

    private final CardService cardService;
    private final RewardService rewardService;
    private final ApplePassService apple;
    private final GoogleWalletService google;
    private final AppProperties props;

    private final Map<String, Eintrag> links = new ConcurrentHashMap<>();
    private final Drossel jeMinute = new Drossel(MAX_JE_MINUTE, Duration.ofMinutes(1));
    private final Drossel jeStunde = new Drossel(MAX_JE_STUNDE, Duration.ofHours(1));
    private final SecureRandom zufall = new SecureRandom();

    public WalletVorschau(CardService cardService, RewardService rewardService,
                          ApplePassService apple, GoogleWalletService google, AppProperties props) {
        this.cardService = cardService;
        this.rewardService = rewardService;
        this.apple = apple;
        this.google = google;
        this.props = props;
    }

    // ── Apple ───────────────────────────────────────────────────────────

    /** Testkarte fuer Apple Wallet bauen und den Link dazu liefern. */
    public Link apple(Shop laden, String cardId, Design design, Instant jetzt) throws Exception {
        Card gespeichert = gespeicherteKarte(laden, cardId);
        Card karte = vorschauKarte(gespeichert, laden, design);
        if (!apple.isReady()) {
            throw new IllegalStateException("Apple Wallet ist auf dem Server gerade nicht eingerichtet.");
        }
        drosseln(laden, jetzt);
        CustomerCard test = testKarte(karte, sprache(design), rewardService.list(gespeichert));
        long t0 = System.nanoTime();
        byte[] pass = apple.generateVorschau(test);
        log.info("[WALLET] VORSCHAU-APPLE laden={} karte={} bytes={} dauerMs={}",
                laden.getId(), gespeichert.getId(), pass.length, (System.nanoTime() - t0) / 1_000_000L);
        return ablegen(new Abholung(pass, dateiname(laden), null), jetzt);
    }

    // ── Google ──────────────────────────────────────────────────────────

    /**
     * Testkarte fuer Google Wallet: eigene Klasse und eigenes Objekt
     * (GoogleWalletService#vorschauSaveUrl), die Laden-Klasse bleibt
     * unberuehrt. Der Link fuehrt per Weiterleitung zu Google - der
     * Google-Link selbst ist fuer einen QR-Code am Rechner viel zu lang.
     */
    public Link google(Shop laden, String cardId, Design design, Instant jetzt) {
        Card gespeichert = gespeicherteKarte(laden, cardId);
        Card karte = vorschauKarte(gespeichert, laden, design);
        if (!google.istBereit()) {
            throw new IllegalStateException("Google Wallet ist auf dem Server gerade nicht eingerichtet.");
        }
        drosseln(laden, jetzt);
        CustomerCard test = testKarte(karte, sprache(design), rewardService.list(gespeichert));
        long t0 = System.nanoTime();
        String url = google.vorschauSaveUrl(test);
        log.info("[WALLET] VORSCHAU-GOOGLE laden={} karte={} dauerMs={}",
                laden.getId(), gespeichert.getId(), (System.nanoTime() - t0) / 1_000_000L);
        return ablegen(new Abholung(null, null, url), jetzt);
    }

    // ── Abholen (ohne Login) ────────────────────────────────────────────

    /** Was hinter dem Link liegt; leer, wenn es ihn nicht (mehr) gibt. */
    public Optional<Abholung> abholen(String token, Instant jetzt) {
        if (token == null || !TOKEN.matcher(token).matches()) return Optional.empty();
        Eintrag e = links.get(token);
        if (e == null) return Optional.empty();
        if (!jetzt.isBefore(e.bis())) {
            links.remove(token, e);
            return Optional.empty();
        }
        return Optional.of(e.abholung());
    }

    Link ablegen(Abholung abholung, Instant jetzt) {
        byte[] roh = new byte[24];
        zufall.nextBytes(roh);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(roh);
        Instant bis = jetzt.plus(GUELTIG);
        // Aufraeumen und Ablegen zusammen: sonst koennten zwei gleichzeitige
        // Aufrufe beide Platz sehen und die Grenze ueberschreiten.
        synchronized (this) {
            aufraeumen(jetzt);
            links.put(token, new Eintrag(abholung, bis));
        }
        return new Link(props.baseUrl() + PFAD + token, bis);
    }

    /** Abgelaufenes weg; ist es dann noch zu voll, faellt der aelteste Link. Nur unter der Sperre. */
    private void aufraeumen(Instant jetzt) {
        links.entrySet().removeIf(e -> !jetzt.isBefore(e.getValue().bis()));
        while (links.size() >= MAX_LINKS) {
            links.entrySet().stream()
                    .min(Comparator.comparing(e -> e.getValue().bis()))
                    .ifPresent(e -> links.remove(e.getKey()));
        }
    }

    /** Fuer Tests. */
    int anzahlLinks() {
        return links.size();
    }

    // ── Pruefen und Bauen ───────────────────────────────────────────────

    private Card gespeicherteKarte(Shop laden, String cardId) {
        Card card = (Card) Hibernate.unproxy(cardService.getByIdAndShop(cardId, laden));
        if (!card.isActive()) throw new NoSuchElementException("Karte nicht gefunden");
        return card;
    }

    /** Hoechstens 5 je Minute und 30 je Stunde und Laden; sonst 429. */
    void drosseln(Shop laden, Instant jetzt) {
        try {
            jeMinute.pruefe(laden.getId(), jetzt);
            jeStunde.pruefe(laden.getId(), jetzt);
        } catch (IllegalArgumentException e) {
            log.warn("[WALLET] VORSCHAU-GEDROSSELT laden={}", laden.getId());
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, Drossel.TEXT);
        }
    }

    static String sprache(Design design) {
        String l = design != null ? Texts.gewaehlt(design.sprache()) : null;
        return l != null ? l : Texts.STANDARD;
    }

    private static String dateiname(Shop laden) {
        return "stampit-test-" + laden.getName().replaceAll("[^a-zA-Z0-9]", "_") + ".pkpass";
    }

    /**
     * Kopie der gespeicherten Karte mit dem Design aus dem Editor. Geprueft
     * wie beim Speichern (StampDesignController): Farben #RRGGBB, Kartenname
     * bis 18 Zeichen, Stempelzahl 1 bis 100, Wallet-Name bis 20 Zeichen.
     * Wirft IllegalArgumentException (400). Die gespeicherte Karte bleibt
     * unberuehrt.
     */
    static Card vorschauKarte(Card gespeichert, Shop laden, Design d) {
        Card k = gespeichert.vorschauKopie(laden);
        if (d == null) return k;

        if (d.name() != null && !d.name().isBlank()) {
            String name = d.name().strip();
            if (name.length() > MAX_NAME) {
                throw new IllegalArgumentException("Kartenname darf hoechstens " + MAX_NAME + " Zeichen haben");
            }
            k.setName(name);
        }
        // Belohnung und Stempelzahl gibt es nur auf der Stempelkarte. Die
        // Paketgroesse der 10er-Karte speichert der Editor sofort.
        if (k.isStamp()) {
            if (d.rewardText() != null && !d.rewardText().isBlank()) {
                String text = d.rewardText().strip();
                if (text.length() > MAX_BELOHNUNG) {
                    throw new IllegalArgumentException("Belohnung darf hoechstens " + MAX_BELOHNUNG + " Zeichen haben");
                }
                k.setRewardText(text);
            }
            if (d.rewardThreshold() != null) {
                int t = d.rewardThreshold();
                if (t < 1 || t > 100) {
                    throw new IllegalArgumentException("Stempelzahl muss zwischen 1 und 100 liegen");
                }
                k.setRewardThreshold(t);
            }
        }
        if (d.walletName() != null) k.updateWalletName(d.walletName());

        k.updateColors(d.colorBackground(), d.colorForeground(), d.colorLabel());
        k.updateDesign(stil(d.walletStyle(), "walletStyle"), stil(d.stampIconType(), "stampIconType"),
                stil(d.stampPreset(), "stampPreset"), Farbe.pruefe(d.stampColor()),
                stil(d.emptyStampStyle(), "emptyStampStyle"));

        Set<String> erlaubt = erlaubteBilder(gespeichert, laden);
        if (d.logoUrl() != null) k.setLogoUrl(bild(d.logoUrl(), erlaubt, "logoUrl"));
        if (d.heroImageUrl() != null) k.setHeroImageUrl(bild(d.heroImageUrl(), erlaubt, "heroImageUrl"));
        if (d.stripImageUrl() != null) k.setStripImageUrl(bild(d.stripImageUrl(), erlaubt, "stripImageUrl"));
        if (d.stampIconUrls() != null) {
            if (d.stampIconUrls().size() > Card.MAX_STEMPEL_BILDER) {
                throw new IllegalArgumentException("Hoechstens " + Card.MAX_STEMPEL_BILDER + " Stempel-Bilder");
            }
            List<String> liste = new ArrayList<>();
            for (String url : d.stampIconUrls()) {
                String b = bild(url, erlaubt, "stampIconUrls");
                if (b != null) liste.add(b);
            }
            k.setStampIconListe(liste);
        }
        return k;
    }

    /** null = unveraendert; sonst nur kurze Woerter aus Buchstaben. */
    private static String stil(String wert, String feld) {
        if (wert == null || wert.isBlank()) return null;
        String w = wert.strip();
        if (!STIL.matcher(w).matches()) {
            throw new IllegalArgumentException("Ungueltiger Wert fuer " + feld);
        }
        return w;
    }

    /** "" = kein Bild (null); sonst nur eine Adresse aus {@code erlaubt}. */
    private static String bild(String url, Set<String> erlaubt, String feld) {
        if (url == null || url.isBlank()) return null;
        String u = url.strip();
        if (!erlaubt.contains(u)) {
            throw new IllegalArgumentException("Bild nicht erlaubt (" + feld
                    + "): nur Bilder, die schon an dieser Karte oder diesem Laden haengen.");
        }
        return u;
    }

    /** Alle Bilder, die schon an der gespeicherten Karte oder am Laden haengen. */
    static Set<String> erlaubteBilder(Card karte, Shop laden) {
        Set<String> s = new LinkedHashSet<>();
        s.add(karte.getLogoUrl());
        s.add(karte.getHeroImageUrl());
        s.add(karte.getStripImageUrl());
        s.add(karte.getWelcomeImageUrl());
        s.addAll(karte.getStampIconListe());
        s.add(laden.getLogoUrl());
        s.add(laden.getHeroImageUrl());
        s.add(laden.getStampIconUrl());
        s.removeIf(u -> u == null || u.isBlank());
        return s;
    }

    /**
     * Der erfundene Stand der Testkarte: ein paar Stempel, damit man sieht,
     * wie sich die Karte fuellt - aber nie voll.
     */
    static CustomerCard testKarte(Card karte, String lang, List<Reward> katalog) {
        Customer kunde = Customer.vorschau(Texts.t(lang, "pass.preview_name"), lang);
        int schwelle = Math.max(1, karte.getRewardThreshold());
        int stempel = karte.isMember() ? 3 : Math.min(3, schwelle - 1);
        // Punkte: die Haelfte der billigsten Praemie (wie die Vorschau im Editor).
        long punkte = katalog == null || katalog.isEmpty() ? 0
                : katalog.stream().mapToLong(Reward::getCostPointsX100).min().orElse(0) / 2;
        int rest = karte.isPackage() ? Math.max(1, schwelle - 3) : 0;
        return CustomerCard.vorschau(kunde, karte, stempel, punkte, rest);
    }
}
