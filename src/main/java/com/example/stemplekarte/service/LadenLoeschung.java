package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Kampagne;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/**
 * Loescht einen Laden mit allem, was daran haengt. Frueher im
 * AdminController (DELETE /api/admin/shops/{id}); hier, damit auch
 * LoeschAufraeumer (Konto loeschen, nach 30 Tagen) dieselbe Reihenfolge nutzt.
 *
 * Bleibt bewusst: ShopPayment (Zahlungsbelege, Aufbewahrungspflicht) und
 * AdminZugriff (Protokoll der Support-Zugriffe).
 */
@Service
public class LadenLoeschung {

    private static final Logger log = LoggerFactory.getLogger(LadenLoeschung.class);

    private final ShopRepository shopRepo;
    private final CardRepository cardRepo;
    private final CustomerCardRepository customerCardRepo;
    private final CustomerRepository customerRepo;
    private final StaffTokenRepository staffTokenRepo;
    private final AppleDeviceRepository appleDeviceRepo;
    private final SentNewsletterRepository sentNewsletters;
    private final KampagneRepository kampagnen;
    private final KampagneEmpfaengerRepository kampagneEmpfaenger;
    private final RewardRepository rewards;
    private final ShopOrtRepository shopOrte;
    private final RueckmeldungRepository rueckmeldungen;
    private final AutoNachrichtRepository autoNachrichten;
    private final ApiKeyRepository apiKeys;
    private final WebhookEreignisRepository webhookEreignisse;
    private final AutomationRepository automationen;
    private final FilialZugangRepository filialZugaenge;
    private final KorrekturLogRepository korrekturLogs;
    private final StimmeRepository stimmen;
    private final ScanLogRepository scanLogs;
    private final PointsBookingRepository buchungen;
    private final GeoVorfallRepository geoVorfaelle;
    private final ScannerMessungRepository messungen;

    // NFC-Karten der Filialen: optional wie im AdminController.
    @Autowired(required = false)
    private NfcTagRepository nfcTags;

    public LadenLoeschung(ShopRepository shopRepo, CardRepository cardRepo,
                          CustomerCardRepository customerCardRepo, CustomerRepository customerRepo,
                          StaffTokenRepository staffTokenRepo, AppleDeviceRepository appleDeviceRepo,
                          SentNewsletterRepository sentNewsletters, KampagneRepository kampagnen,
                          KampagneEmpfaengerRepository kampagneEmpfaenger, RewardRepository rewards,
                          ShopOrtRepository shopOrte, RueckmeldungRepository rueckmeldungen,
                          AutoNachrichtRepository autoNachrichten, ApiKeyRepository apiKeys,
                          WebhookEreignisRepository webhookEreignisse, AutomationRepository automationen,
                          FilialZugangRepository filialZugaenge, KorrekturLogRepository korrekturLogs,
                          StimmeRepository stimmen, ScanLogRepository scanLogs,
                          PointsBookingRepository buchungen, GeoVorfallRepository geoVorfaelle,
                          ScannerMessungRepository messungen) {
        this.shopRepo = shopRepo;
        this.cardRepo = cardRepo;
        this.customerCardRepo = customerCardRepo;
        this.customerRepo = customerRepo;
        this.staffTokenRepo = staffTokenRepo;
        this.appleDeviceRepo = appleDeviceRepo;
        this.sentNewsletters = sentNewsletters;
        this.kampagnen = kampagnen;
        this.kampagneEmpfaenger = kampagneEmpfaenger;
        this.rewards = rewards;
        this.shopOrte = shopOrte;
        this.rueckmeldungen = rueckmeldungen;
        this.autoNachrichten = autoNachrichten;
        this.apiKeys = apiKeys;
        this.webhookEreignisse = webhookEreignisse;
        this.automationen = automationen;
        this.filialZugaenge = filialZugaenge;
        this.korrekturLogs = korrekturLogs;
        this.stimmen = stimmen;
        this.scanLogs = scanLogs;
        this.buchungen = buchungen;
        this.geoVorfaelle = geoVorfaelle;
        this.messungen = messungen;
    }

    /** Loescht den Laden. Rueckgabe: sein Name (fuer Meldung und Protokoll). */
    @Transactional
    public String loeschen(String shopId) {
        Shop shop = shopRepo.findById(shopId)
                .orElseThrow(() -> new NoSuchElementException("Laden nicht gefunden: " + shopId));
        allesLoeschen(shop);
        return shop.getName();
    }

    /**
     * LoeschAufraeumer: loescht nur, wenn der Antrag noch steht und vor der
     * Grenze liegt. Der Aufraeumer laedt seine Liste einmal am Anfang; nimmt
     * der Admin waehrend des Laufs (03:30) eine Loeschung zurueck, war der
     * Laden vorher trotzdem weg. Mit Zeilensperre wie zuruecknehmen, damit
     * beide nacheinander laufen und hier der frische Stand gilt.
     * Rueckgabe: true = geloescht, false = nicht (mehr) faellig, nichts getan.
     */
    @Transactional
    public boolean loeschenWennFaellig(String shopId, Instant grenze) {
        Shop shop = shopRepo.ladeMitSperre(shopId).orElse(null);
        if (shop == null || shop.getLoeschungBeantragtAm() == null
                || !shop.getLoeschungBeantragtAm().isBefore(grenze)) {
            log.info("Laden {} nicht mehr zur Loeschung faellig, bleibt", shopId);
            return false;
        }
        allesLoeschen(shop);
        return true;
    }

    private void allesLoeschen(Shop shop) {
        String shopId = shop.getId();
        // Kunden merken: wer danach bei keinem Laden mehr eine Karte hat,
        // wird mitgeloescht (sonst bleiben Name und Mail ohne Zweck liegen).
        Map<String, Customer> kunden = new LinkedHashMap<>();
        List<Card> allCards = cardRepo.findByShop(shop);
        for (Card card : allCards) {
            List<CustomerCard> customerCards = customerCardRepo.findByCard(card);
            for (CustomerCard cc : customerCards) {
                appleDeviceRepo.deleteBySerialNumber(cc.getId());
                kunden.put(cc.getCustomer().getId(), cc.getCustomer());
            }
            customerCardRepo.deleteAll(customerCards);
            // Praemien-Katalog haengt per Fremdschluessel an der Karte.
            rewards.deleteByCard(card);
        }
        cardRepo.deleteAll(allCards);

        staffTokenRepo.deleteAll(staffTokenRepo.findByShop(shop));

        // Newsletter-Verlauf und Kampagnen haengen per Fremdschluessel am
        // Shop. Ohne das brach das Loeschen bei jedem Laden ab, der je einen
        // Newsletter verschickt hatte.
        sentNewsletters.deleteByShop(shop);
        for (Kampagne k : kampagnen.findByShop(shop)) {
            kampagneEmpfaenger.deleteByKampagneId(k.getId());
        }
        kampagnen.deleteByShop(shop);
        shopOrte.deleteByShop(shop);
        // Logins der Filialen (Tarif Kette) haengen am Laden.
        filialZugaenge.deleteByShop(shop);
        korrekturLogs.deleteByShopId(shop.getId());
        if (nfcTags != null) nfcTags.deleteByShopId(shop.getId());
        rueckmeldungen.deleteByShop(shop);
        autoNachrichten.deleteByShop(shop);
        automationen.deleteByShop(shop);
        apiKeys.deleteByShop(shop);
        webhookEreignisse.deleteByShopId(shop.getId());

        // Neu (Konto loeschen): Stimme haengt per Fremdschluessel am Laden,
        // der Rest nur ueber shop_id, enthaelt aber Kunden-IDs und Orte.
        stimmen.findByShop(shop).ifPresent(stimmen::delete);
        scanLogs.deleteByShopId(shop.getId());
        buchungen.deleteByShopId(shop.getId());
        geoVorfaelle.deleteByShopId(shop.getId());
        messungen.deleteByShopId(shop.getId());

        customerCardRepo.flush();
        for (Customer c : kunden.values()) {
            if (customerCardRepo.findByCustomer(c).isEmpty()) customerRepo.delete(c);
        }

        shopRepo.delete(shop);
        log.info("Laden {} ({}) vollstaendig geloescht", shop.getName(), shopId);
    }
}
