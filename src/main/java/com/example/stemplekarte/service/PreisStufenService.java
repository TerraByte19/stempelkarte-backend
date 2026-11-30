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
 * ohne Mail, solange noch eine Testmail mit dem Preis folgt (Stufe vor
 * "vorbei"); in der Schonfrist gilt die normale Mail.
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
    private final boolean aktiv;
    private final String profilUrl;

    /**
     * aktiv (PREIS_STUFE_AKTIV, Standard aus): Schalter nur fuer den
     * geplanten Lauf. Bestehende zahlende Laeden mit mehr als 200 Karten
     * bekaemen sonst die Preis-Mail mit dem hoeheren Preis. Erst muss der
     * Admin bei ihnen den festen Preis eintragen, danach PREIS_STUFE_AKTIV=true
     * bei Render setzen.
     */
    public PreisStufenService(ShopRepository shopRepo, CustomerCardRepository kartenRepo, EmailService emailService,
                              @Value("${PREIS_STUFE_AKTIV:false}") boolean aktiv,
                              @Value("${FRONTEND_URL:https://stempelkarte-frontend.vercel.app}") String frontendUrl) {
        this.shopRepo = shopRepo;
        this.kartenRepo = kartenRepo;
        this.emailService = emailService;
        this.aktiv = aktiv;
        // FRONTEND_URL kann eine Liste sein (CORS); die erste ist die App.
        String erste = frontendUrl.split(",")[0].trim();
        this.profilUrl = (erste.endsWith("/") ? erste.substring(0, erste.length() - 1) : erste) + "/profil";
    }

    @Scheduled(fixedDelay = 6 * 60 * 60_000, initialDelay = 9 * 60_000)
    public void lauf() {
        if (!aktiv) {
            log.info("[PREIS] Lauf aus (PREIS_STUFE_AKTIV nicht gesetzt)");
            return;
        }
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
            try {
                if (pruefe(shop, jetzt, ab)) gesetzt++;
            } catch (Exception e) {
                log.warn("[PREIS] Laden {} uebersprungen: {}", shop.getId(), e.getMessage());
            }
        }
        return gesetzt;
    }

    /** true, wenn dem Laden ein Datum gesetzt wurde. */
    private boolean pruefe(Shop shop, Instant jetzt, LocalDate ab) {
        if (!shop.isActive() || shop.isDemo()) return false;
        if (shop.getPreisHoeherAb() != null || shop.getFesterPreisCent() != null) return false;
        if (shop.getMaxOrte() > 0 || shop.getTarif() == Tarif.KETTE) return false;
        long karten = kartenRepo.countByCard_Shop(shop);
        if (karten <= Preis.KARTEN_GRENZE) return false;
        // Ohne Mail nur, solange noch eine Testmail mit dem Preis kommt
        // (vor der "vorbei"-Mail, Laden noch nicht gesperrt).
        boolean preisMailFolgt = shop.getTestBis() != null && !TarifPruefung.testVorbei(shop, jetzt)
                && TestphaseErinnerungService.rang(shop.getTestMailStufe())
                        < TestphaseErinnerungService.rang(TestphaseErinnerungService.STUFE_VORBEI);
        if (!preisMailFolgt) {
            if (shop.getEmail() == null || shop.getEmail().isBlank()) return false;
            if (!emailService.sendPreisStufeMail(shop, ab, karten, profilUrl)) return false;
        }
        shop.setPreisHoeherAb(ab);
        shopRepo.save(shop);
        log.info("[PREIS] Laden {} hat {} Karten, hoeherer Preis ab {}{}", shop.getId(), karten, ab,
                preisMailFolgt ? " (Testphase, Preis steht in der Testmail)" : "");
        return true;
    }
}
