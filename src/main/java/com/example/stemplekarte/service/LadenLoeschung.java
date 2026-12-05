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

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * Loescht einen Laden mit allem, was an ihm haengt. Ein Weg fuer beide
 * Ausloeser: "Laden loeschen" im Admin-Panel und die Loeschung 30 Tage nach
 * Vertragsende (LadenLoeschService).
 *
 * <p>Geloescht werden: Karten, Kundenkarten, Apple-Registrierungen,
 * Praemien, Scanner-Zugaenge, Filial-Logins, Orte, NFC-Karten, Newsletter-
 * und Kampagnen-Verlauf, Rueckmeldungen, Auto-Nachrichten, Automationen,
 * API-Schluessel, Webhook-Ausgang, Korrektur-Protokoll, Scan-Protokoll,
 * Punkte-Buchungen, Geo-Vorfaelle, Scanner-Messungen, die Stimme fuer die
 * Startseite, und Kunden, die danach bei keinem Laden mehr eine Karte haben.
 * Nach der Transaktion die Bilder bei Cloudinary (bilderLoeschen).
 *
 * <p>Bewusst NICHT geloescht: Zahlungen (shop_payments, Aufbewahrungspflicht
 * fuer Buchungsbelege), Betreiber-Hinweise und das Protokoll der
 * Admin-Zugriffe (enthalten nur Laden-ID und Ladennamen).
 */
@Service
public class LadenLoeschung {

    private static final Logger log = LoggerFactory.getLogger(LadenLoeschung.class);

    /** Was geloescht wurde. bilder: URLs fuer bilderLoeschen, nach dem Commit. */
    public record Ergebnis(String shopId, String name, int karten, int kundenkarten, int kunden,
                           int scans, List<String> bilder) {}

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

    // Optional, damit Tests ohne diese Teile bauen koennen.
    @Autowired(required = false)
    private NfcTagRepository nfcTags;
    @Autowired(required = false)
    private CloudinaryService cloudinary;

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
                          ScannerMessungRepository scannerMessungen, StimmeRepository stimmen) {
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
    }

    void nfcTags(NfcTagRepository r) { this.nfcTags = r; }
    void cloudinary(CloudinaryService c) { this.cloudinary = c; }

    /** Laden nach ID loeschen (Admin-Panel). */
    @Transactional
    public Ergebnis loesche(String shopId) {
        Shop shop = shops.findById(shopId).orElseThrow(() -> new NoSuchElementException("Shop nicht gefunden"));
        return loesche(shop);
    }

    /**
     * Loescht den Laden. Laeuft in der Transaktion des Aufrufers (der
     * LadenLoeschService haelt dort die Zeilensperre und prueft vorher).
     */
    @Transactional
    public Ergebnis loesche(Shop shop) {
        String shopId = shop.getId();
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
            for (CustomerCard cc : ccs) {
                // serialNumber der Apple-Registrierung == CustomerCard-ID
                appleDevices.deleteBySerialNumber(cc.getId());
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

        shops.delete(shop);
        shops.flush();
        log.info("[LOESCHUNG] Laden {} geloescht: karten={} kundenkarten={} kunden={} scans={} bilder={}",
                shopId, alleKarten.size(), kundenkarten, kunden, scans, bilder.size());
        return new Ergebnis(shopId, shop.getName(), alleKarten.size(), kundenkarten, kunden, scans, List.copyOf(bilder));
    }

    /** Kundenkarten des Ladens - fuer Trockenlauf und Bericht. */
    @Transactional(readOnly = true)
    public int kundenkarten(Shop shop) {
        return customerCards.countByCard_Shop(shop);
    }

    /**
     * Bilder bei Cloudinary loeschen. Erst NACH der Transaktion aufrufen: rollt
     * die zurueck, sollen die Bilder noch da sein. Wirft nie. Gibt die Zahl
     * der geloeschten zurueck.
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

    private static boolean gehoertZu(String url, Shop shop, List<Card> karten) {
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
