package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.ShopRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Hat ein Laden mehr als Preis.KARTEN_GRENZE Kundenkarten, gilt ab dem
 * Ersten des Folgemonats der hoehere Preis (Shop.preisHoeherAb). Der Laden
 * bekommt dazu einmal eine Mail; das Datum wird nur gesetzt, wenn der
 * Mailserver sie angenommen hat. Laeden in der Testphase bekommen das Datum
 * ohne Mail (der Preis steht in ihren Test-Mails).
 *
 * Kein Zurueck von selbst: sinkt die Kartenzahl wieder, bleibt das Datum.
 * Ausgenommen: fester Preis, Filialen, Kette, Demo-Laden, gesperrte Laeden.
 * Verschickt wird nur tagsueber (9 bis 20 Uhr Berlin).
 */
@Service
public class PreisStufenService {

    private static final Logger log = LoggerFactory.getLogger(PreisStufenService.class);
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    private final ShopRepository shopRepo;
    private final CustomerCardRepository kartenRepo;
    private final EmailService emailService;
    private final String profilUrl;

    public PreisStufenService(ShopRepository shopRepo, CustomerCardRepository kartenRepo, EmailService emailService,
                              @Value("${FRONTEND_URL:https://stempelkarte-frontend.vercel.app}") String frontendUrl) {
        this.shopRepo = shopRepo;
        this.kartenRepo = kartenRepo;
        this.emailService = emailService;
        // FRONTEND_URL kann eine Liste sein (CORS); die erste ist die App.
        String erste = frontendUrl.split(",")[0].trim();
        this.profilUrl = (erste.endsWith("/") ? erste.substring(0, erste.length() - 1) : erste) + "/profil";
    }

    @Scheduled(fixedDelay = 6 * 60 * 60_000, initialDelay = 9 * 60_000)
    public void lauf() {
        try {
            lauf(Instant.now());
        } catch (Exception e) {
            log.warn("[PREIS] Lauf abgebrochen: {}", e.getMessage());
        }
    }

    /** Gibt zurueck, wie viele Laeden ein Datum bekommen haben. */
    public int lauf(Instant jetzt) {
        int stunde = jetzt.atZone(BERLIN).getHour();
        if (stunde < 9 || stunde >= 20) return 0;
        LocalDate ab = Preis.ersterDesFolgemonats(jetzt.atZone(BERLIN).toLocalDate());
        int gesetzt = 0;
        for (Shop shop : shopRepo.findAll()) {
            if (!shop.isActive() || shop.isDemo()) continue;
            if (shop.getPreisHoeherAb() != null || shop.getFesterPreisCent() != null) continue;
            if (shop.getMaxOrte() > 0 || shop.getTarif() == Tarif.KETTE) continue;
            long karten = kartenRepo.countByCard_Shop(shop);
            if (karten <= Preis.KARTEN_GRENZE) continue;
            boolean imTest = shop.getTestBis() != null;
            if (!imTest) {
                if (shop.getEmail() == null || shop.getEmail().isBlank()) continue;
                if (!emailService.sendPreisStufeMail(shop, ab, karten, profilUrl)) continue;
            }
            shop.setPreisHoeherAb(ab);
            shopRepo.save(shop);
            gesetzt++;
            log.info("[PREIS] Laden {} hat {} Karten, hoeherer Preis ab {}{}", shop.getId(), karten, ab,
                    imTest ? " (Testphase, ohne Mail)" : "");
        }
        return gesetzt;
    }
}
