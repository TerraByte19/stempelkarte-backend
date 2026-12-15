package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.*;
import com.example.stemplekarte.wallet.CloudinaryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Function;

/**
 * Loescht einen Laden mit allem, was an ihm haengt. Ein Weg fuer alle
 * Ausloeser: "Laden loeschen" im Admin-Panel, die Loeschung 30 Tage nach
 * Vertragsende (LadenLoeschService) und "Konto loeschen" durch den Inhaber
 * 30 Tage nach dem Antrag (LoeschAufraeumer, loeschenWennFaellig).
 *
 * <p>Geloescht werden: Karten, Kundenkarten, Apple-Registrierungen (die
 * von Karten mit iPhone erst nach der Grabstein-Frist, siehe
 * wallet.WalletEntwertung),
 * Praemien, Scanner-Zugaenge, Filial-Logins, Orte, NFC-Karten, Newsletter-
 * und Kampagnen-Verlauf, Rueckmeldungen, Auto-Nachrichten, Automationen,
 * API-Schluessel, Webhook-Ausgang, Korrektur-Protokoll, Scan-Protokoll,
 * Punkte-Buchungen, Geo-Vorfaelle, Scanner-Messungen, die Stimme fuer die
 * Startseite, an diesen Laden gerichtete Mitteilungen des Betreibers, und
 * Kunden, die danach bei keinem Laden mehr eine Karte haben. Nach der
 * Transaktion die Bilder bei Cloudinary (bilderLoeschen).
 *
 * <p>Geschrieben wird der Gratis-Monat-Merker (ShopService.gratisMonatMerken,
 * HMAC der E-Mail): wer den Laden neu anlegt, bekommt keinen zweiten.
 *
 * <p>Bewusst NICHT geloescht:
 * <ul>
 *   <li>Zahlungen (shop_payments) und weitergegebene Ruecklastschrift-
 *       Gebuehren (stripe_gebuehren): Buchungsbelege, Aufbewahrungspflicht
 *       (§ 147 AO, § 257 HGB). Enthalten nur Laden-ID, Betrag und die
 *       Kennung bei Stripe, keine Daten der Endkunden. Ausserdem braucht
 *       RuecklastschriftGebuehr den Eintrag, damit eine Gebuehr nicht doppelt
 *       berechnet wird, falls Stripe spaeter noch etwas meldet.</li>
 *   <li>Gratis-Monat-Merker (gratis_monate): wird hier gerade geschrieben,
 *       raeumt GratisMonatAufraeumen nach der Aufbewahrungsfrist ab.</li>
 *   <li>Mitteilungen an alle Laeden (shopId null).</li>
 *   <li>Betreiber-Hinweise und das Protokoll der Admin-Zugriffe (nur
 *       Laden-ID und Ladenname).</li>
 *   <li>Nachweise der Zustimmung zu AGB und AVV (zustimmung_nachweis):
 *       bekommen hier laden_geloescht_am, ZustimmungNachweisLoeschService
 *       loescht sie mit Ablauf des dritten Kalenderjahres danach (§§ 195, 199 BGB).</li>
 * </ul>
 */
@Service
public class LadenLoeschung {

    private static final Logger log = LoggerFactory.getLogger(LadenLoeschung.class);

    /**
     * Was geloescht wurde. Fuer bilderLoeschen, nach dem Commit: bilder = die
     * gespeicherten URLs, vielleicht = Originale, deren Adresse vergessen sein
     * koennte (OriginalBilder.moegliche).
     */
    public record Ergebnis(String shopId, String name, int karten, int kundenkarten, int kunden,
                           int scans, List<String> bilder, List<String> vielleicht) {
        public Ergebnis(String shopId, String name, int karten, int kundenkarten, int kunden,
                        int scans, List<String> bilder) {
            this(shopId, name, karten, kundenkarten, kunden, scans, bilder, List.of());
        }
    }

    private final ShopRepository shops;
    private final CardRepository cards;
    private final CustomerCardRepository customerCards;
    private final CustomerRepository customers;
    private final AppleDeviceRepository appleDevices;
    private final RewardRepository rewards;
    private final StaffTokenRepository staffTokens;
    private final SentNewsletterRepository sentNewsletters;
    private final KampagneRepository kampagnen;
    private final KampagneEmpfaengerRepository kampagneEmpfaenger;
    private final ShopOrtRepository shopOrte;
    private final FilialZugangRepository filialZugaenge;
    private final KorrekturLogRepository korrekturLogs;
    private final RueckmeldungRepository rueckmeldungen;
    private final AutoNachrichtRepository autoNachrichten;
    private final AutomationRepository automationen;
    private final ApiKeyRepository apiKeys;
    private final WebhookEreignisRepository webhookEreignisse;
    private final ScanLogRepository scanLogs;
    private final PointsBookingRepository punkteBuchungen;
    private final GeoVorfallRepository geoVorfaelle;
    private final ScannerMessungRepository scannerMessungen;
    private final StimmeRepository stimmen;
    private final LadenMitteilungRepository mitteilungen;
    private final ZustimmungNachweisRepository nachweise;

    // Optional, damit Tests ohne diese Teile bauen koennen.
    @Autowired(required = false)
    private NfcTagRepository nfcTags;
    @Autowired(required = false)
    private CloudinaryService cloudinary;
    // Gratis-Monat-Merker schreiben. Optional nur fuer Tests ohne ShopService.
    @Autowired(required = false)
    private ShopService shopService;
    // Wallet-Paesse als ungueltig markieren. Optional nur fuer Tests ohne
    // Wallet - dann wie frueher: Registrierungen weg, Pass bleibt wie er war.
    @Autowired(required = false)
    private com.example.stemplekarte.wallet.WalletEntwertung entwertung;

    public LadenLoeschung(ShopRepository shops, CardRepository cards, CustomerCardRepository customerCards,
                          CustomerRepository customers, AppleDeviceRepository appleDevices,
                          RewardRepository rewards, StaffTokenRepository staffTokens,
                          SentNewsletterRepository sentNewsletters, KampagneRepository kampagnen,
                          KampagneEmpfaengerRepository kampagneEmpfaenger, ShopOrtRepository shopOrte,
                          FilialZugangRepository filialZugaenge, KorrekturLogRepository korrekturLogs,
                          RueckmeldungRepository rueckmeldungen, AutoNachrichtRepository autoNachrichten,
                          AutomationRepository automationen, ApiKeyRepository apiKeys,
                          WebhookEreignisRepository webhookEreignisse, ScanLogRepository scanLogs,
                          PointsBookingRepository punkteBuchungen, GeoVorfallRepository geoVorfaelle,
                          ScannerMessungRepository scannerMessungen, StimmeRepository stimmen,
                          LadenMitteilungRepository mitteilungen, ZustimmungNachweisRepository nachweise) {
        this.shops = shops;
        this.cards = cards;
        this.customerCards = customerCards;
        this.customers = customers;
        this.appleDevices = appleDevices;
        this.rewards = rewards;
        this.staffTokens = staffTokens;
        this.sentNewsletters = sentNewsletters;
        this.kampagnen = kampagnen;
        this.kampagneEmpfaenger = kampagneEmpfaenger;
        this.shopOrte = shopOrte;
        this.filialZugaenge = filialZugaenge;
        this.korrekturLogs = korrekturLogs;
        this.rueckmeldungen = rueckmeldungen;
        this.autoNachrichten = autoNachrichten;
        this.automationen = automationen;
        this.apiKeys = apiKeys;
        this.webhookEreignisse = webhookEreignisse;
        this.scanLogs = scanLogs;
        this.punkteBuchungen = punkteBuchungen;
        this.geoVorfaelle = geoVorfaelle;
        this.scannerMessungen = scannerMessungen;
        this.stimmen = stimmen;
        this.mitteilungen = mitteilungen;
        this.nachweise = nachweise;
    }

    void nfcTags(NfcTagRepository r) { this.nfcTags = r; }
    void cloudinary(CloudinaryService c) { this.cloudinary = c; }
    void shopService(ShopService s) { this.shopService = s; }
    void entwertung(com.example.stemplekarte.wallet.WalletEntwertung e) { this.entwertung = e; }

    // Guthaben der Kunden. Optional nur fuer Tests, die den Dienst von Hand bauen.
    @Autowired(required = false)
    private GuthabenService guthaben;

    void guthaben(GuthabenService g) { this.guthaben = g; }

    /** Laden nach ID loeschen. Mit offenem Guthaben der Kunden: GuthabenOffen, nichts passiert. */
    @Transactional
    public Ergebnis loesche(String shopId) {
        return loesche(shopId, null);
    }

    /**
     * Von Hand im Admin-Panel. guthabenCents: der Betrag, den der Betreiber im
     * Dialog bestaetigt hat. Mit Zeilensperre wie die automatischen Wege: bis
     * zum Commit kommt kein neues Guthaben dazu (GuthabenService#aufladen).
     */
    @Transactional
    public Ergebnis loesche(String shopId, Long guthabenCents) {
        Shop shop = shops.ladeMitSperre(shopId).orElseThrow(() -> new NoSuchElementException("Shop nicht gefunden"));
        return loesche(shop, guthabenCents);
    }

    /**
     * LoeschAufraeumer: loescht nur, wenn der Antrag noch steht und vor der
     * Grenze liegt. Der Aufraeumer laedt seine Liste einmal am Anfang; nimmt
     * der Admin waehrend des Laufs (03:30) eine Loeschung zurueck, war der
     * Laden vorher trotzdem weg. Mit Zeilensperre wie zuruecknehmen, damit
     * beide nacheinander laufen und hier der frische Stand gilt.
     * schutz: die festen Sicherungen (LadenLoeschService.festerSchutz) noch
     * einmal auf dem frischen Stand - verschiebt der Admin den Laden waehrend
     * des Laufs nach "Intern", bleibt er. Gibt schutz einen Grund, wird nicht
     * geloescht.
     * Rueckgabe: das Ergebnis (Bilder danach mit bilderLoeschen), null = nicht
     * (mehr) faellig, nichts getan.
     */
    @Transactional
    public Ergebnis loeschenWennFaellig(String shopId, Instant grenze, Function<Shop, String> schutz) {
        Shop shop = shops.ladeMitSperre(shopId).orElse(null);
        if (shop == null || shop.getLoeschungBeantragtAm() == null
                || !shop.getLoeschungBeantragtAm().isBefore(grenze)) {
            log.info("[LOESCHUNG] Laden {} nicht mehr zur Loeschung faellig, bleibt", shopId);
            return null;
        }
        String grund = schutz.apply(shop);
        if (grund != null) {
            log.warn("[LOESCHUNG] Laden {} doch nicht geloescht (Konto loeschen): {}", shopId, grund);
            return null;
        }
        return loesche(shop);
    }

    /**
     * Loescht den Laden. Laeuft in der Transaktion des Aufrufers (der
     * LadenLoeschService haelt dort die Zeilensperre und prueft vorher).
     */
    @Transactional
    public Ergebnis loesche(Shop shop) {
        return loesche(shop, null);
    }

    private Ergebnis loesche(Shop shop, Long guthabenCents) {
        String shopId = shop.getId();
        if (guthaben != null) {
            // Letzte Schranke fuer JEDEN Weg, auch fuer einen kuenftigen
            // Loeschdienst, der das Guthaben nicht kennt.
            long offen = guthaben.offenCents(shopId);
            GuthabenOffen.pruefe(offen, guthabenCents);
            if (offen > 0) {
                log.warn("[LOESCHUNG] Laden {} wird mit offenem Guthaben geloescht, bestaetigt: {} Cent", shopId, offen);
            }
            // Konten vor den Kundenkarten, siehe CustomerService#kartenLoeschen.
            guthaben.loescheVonLaden(shopId);
        }
        List<Card> alleKarten = cards.findByShop(shop);
        List<String> bilder = new ArrayList<>(bilderVon(shop, alleKarten));
        // Newsletter-Bilder (nur die mit Laden-ID im Namen, siehe bilderVon).
        for (String url : sentNewsletters.bildUrlsVonLaden(shop)) {
            if (gehoertZu(url, shop, alleKarten)) bilder.add(url);
        }
        List<String> kundenIds = customerCards.kundenIdsVonLaden(shop);

        int kundenkarten = 0;
        for (Card card : alleKarten) {
            List<CustomerCard> ccs = customerCards.findByCard(card);
            // Karten mit iPhone bekommen einen Grabstein und behalten ihre
            // Registrierungen, damit das iPhone den ungueltigen Pass noch
            // holen kann (WalletEntwertung). Weg nach Ablauf der Frist.
            Set<String> behalten = entwertung != null ? entwertung.vorLoeschen(ccs) : Set.of();
            for (CustomerCard cc : ccs) {
                // serialNumber der Apple-Registrierung == CustomerCard-ID
                if (!behalten.contains(cc.getId())) appleDevices.deleteBySerialNumber(cc.getId());
            }
            kundenkarten += ccs.size();
            customerCards.deleteAll(ccs);
            // Praemien-Katalog haengt per Fremdschluessel an der Karte.
            rewards.deleteByCard(card);
        }
        cards.deleteAll(alleKarten);

        staffTokens.deleteAll(staffTokens.findByShop(shop));
        // Newsletter-Verlauf und Kampagnen haengen per Fremdschluessel am Shop.
        sentNewsletters.deleteByShop(shop);
        for (com.example.stemplekarte.model.Kampagne k : kampagnen.findByShop(shop)) {
            kampagneEmpfaenger.deleteByKampagneId(k.getId());
        }
        kampagnen.deleteByShop(shop);
        shopOrte.deleteByShop(shop);
        // Logins der Filialen (Tarif Kette) haengen am Laden.
        filialZugaenge.deleteByShop(shop);
        korrekturLogs.deleteByShopId(shopId);
        if (nfcTags != null) nfcTags.deleteByShopId(shopId);
        rueckmeldungen.deleteByShop(shop);
        autoNachrichten.deleteByShop(shop);
        automationen.deleteByShop(shop);
        apiKeys.deleteByShop(shop);
        webhookEreignisse.deleteByShopId(shopId);
        // Protokolle mit Kunden-IDs, ohne Fremdschluessel - blieben sonst liegen.
        int scans = scanLogs.loescheVonLaden(shopId);
        punkteBuchungen.loescheVonLaden(shopId);
        geoVorfaelle.loescheVonLaden(shopId);
        scannerMessungen.loescheVonLaden(shopId);
        // Stimme fuer die Startseite: Fremdschluessel auf den Laden.
        stimmen.findByShop(shop).ifPresent(stimmen::delete);
        // Mitteilungen des Betreibers an genau diesen Laden (an alle bleiben).
        int mitteilungenWeg = mitteilungen.loescheVonLaden(shopId);
        // Nachweis der Zustimmung bleibt, ab jetzt laeuft die Frist (ZustimmungNachweisLoeschService).
        nachweise.markiereLadenGeloescht(shopId, Instant.now());

        // Kunden, die nur hier eine Karte hatten. Wer noch bei einem anderen
        // Laden eine Karte hat, bleibt.
        customerCards.flush();
        int kunden = 0;
        for (String kundeId : kundenIds) {
            if (customerCards.countByCustomer_Id(kundeId) == 0) {
                customers.deleteById(kundeId);
                kunden++;
            }
        }

        // Die E-Mail merken: ein neu angelegter Laden mit ihr bekommt keinen
        // zweiten Gratis-Monat. Ohne ShopService (nur in Tests) laut im Log.
        if (shopService != null) {
            shopService.gratisMonatMerken(shop);
        } else {
            log.warn("[LOESCHUNG] Laden {}: ohne ShopService, Gratis-Monat-Merker nicht geschrieben", shopId);
        }

        shops.delete(shop);
        shops.flush();
        log.info("[LOESCHUNG] Laden {} geloescht: karten={} kundenkarten={} kunden={} scans={} mitteilungen={} bilder={}",
                shopId, alleKarten.size(), kundenkarten, kunden, scans, mitteilungenWeg, bilder.size());
        return new Ergebnis(shopId, shop.getName(), alleKarten.size(), kundenkarten, kunden, scans, List.copyOf(bilder),
                OriginalBilder.moegliche(shop, alleKarten, bilder));
    }

    /** Kundenkarten des Ladens - fuer Trockenlauf und Bericht. */
    @Transactional(readOnly = true)
    public int kundenkarten(Shop shop) {
        return customerCards.countByCard_Shop(shop);
    }

    /**
     * Bilder bei Cloudinary loeschen. Erst NACH der Transaktion aufrufen: rollt
     * die zurueck, sollen die Bilder noch da sein. Wirft nie. Gibt die Zahl
     * der geloeschten zurueck (nur die aus e.bilder(), die anderen gibt es
     * meistens gar nicht).
     */
    public int bilderLoeschen(Ergebnis e) {
        if (cloudinary == null || e == null) return 0;
        int ok = 0;
        for (String url : e.bilder()) {
            if (cloudinary.loesche(url)) ok++;
        }
        if (ok < e.bilder().size()) {
            log.warn("[LOESCHUNG] Laden {}: {} von {} Bildern bei Cloudinary nicht geloescht",
                    e.shopId(), e.bilder().size() - ok, e.bilder().size());
        }
        for (String datei : e.vielleicht()) cloudinary.loescheDatei(datei);
        return ok;
    }

    /**
     * Bilder des Ladens und seiner Karten. Nur Bilder, deren Name die
     * Laden-ID oder die ID einer seiner Karten enthaelt (so legt Stampit sie
     * an): ein Bild, das woanders herkommt und vielleicht auch ein anderer
     * Laden nutzt, wird nie geloescht.
     */
    static Set<String> bilderVon(Shop shop, List<Card> karten) {
        Set<String> alle = new LinkedHashSet<>();
        alle.add(shop.getLogoUrl());
        alle.add(shop.getHeroImageUrl());
        alle.add(shop.getLogoOriginalUrl());
        alle.add(shop.getHeroOriginalUrl());
        alle.add(shop.getStampIconUrl());
        alle.add(shop.getStampIconOriginalUrl());
        for (Card c : karten) {
            alle.add(c.getLogoUrl());
            alle.add(c.getHeroImageUrl());
            alle.add(c.getLogoOriginalUrl());
            alle.add(c.getHeroOriginalUrl());
            alle.add(c.getStripImageUrl());
            alle.add(c.getStripOriginalUrl());
            alle.add(c.getStampIconUrl());
            alle.add(c.getStampIconOriginalUrl());
            alle.add(c.getWelcomeImageUrl());
            alle.addAll(c.getStampIconListe());
        }
        Set<String> out = new LinkedHashSet<>();
        for (String url : alle) {
            if (gehoertZu(url, shop, karten)) out.add(url);
        }
        return out;
    }

    static boolean gehoertZu(String url, Shop shop, List<Card> karten) {
        if (url == null || url.isBlank()) return false;
        String datei = url.substring(url.lastIndexOf('/') + 1);
        if (enthaeltId(datei, shop.getId())) return true;
        for (Card c : karten) {
            if (enthaeltId(datei, c.getId())) return true;
        }
        return false;
    }

    private static boolean enthaeltId(String datei, String id) {
        return id != null && id.length() >= 6 && datei.contains(id);
    }
}
