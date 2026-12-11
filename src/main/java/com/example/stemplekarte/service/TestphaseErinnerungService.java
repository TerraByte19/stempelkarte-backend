package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;

/**
 * Erinnert den Laden per Mail an das Ende der Gratis-Testphase: 7 Tage
 * vorher, 1 Tag vorher, am Ende (Schonfrist laeuft) und wenn gesperrt ist.
 *
 * Shop.testMailStufe merkt sich die letzte Mail. Die Zahlen 1 und 2 stammen
 * aus der Zeit mit zwei Mails und bleiben gueltig, deshalb vergleicht rang()
 * und nicht die Zahl selbst. Verpasste Mails werden nicht nachgeholt. Nur
 * eine Mail, die der Mailserver angenommen hat, zaehlt. Verlaengert der
 * Admin, setzt Shop.setTestBis die Stufe zurueck. Verschickt wird nur
 * tagsueber (9 bis 20 Uhr Berlin).
 */
@Service
public class TestphaseErinnerungService {

    private static final Logger log = LoggerFactory.getLogger(TestphaseErinnerungService.class);
    static final int WOCHE_TAGE = 7;
    static final int STUFE_WOCHE = 1;      // frueher "endet bald"
    static final int STUFE_VORBEI = 2;     // frueher "vorbei"
    static final int STUFE_GESPERRT = 3;
    static final int STUFE_MORGEN = 4;     // neu, zeitlich zwischen 1 und 2
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    /** Zeitliche Reihenfolge der Stufen. */
    static int rang(int stufe) {
        return switch (stufe) {
            case STUFE_WOCHE -> 1;
            case STUFE_MORGEN -> 2;
            case STUFE_VORBEI -> 3;
            case STUFE_GESPERRT -> 4;
            default -> 0;
        };
    }

    /** "49 € im Monat"; leer, wenn es keinen Listenpreis gibt (auf Anfrage). */
    static String preisText(Shop shop) {
        Preis.Ergebnis p = Preis.fuer(shop);
        return p.cent() == null ? "" : Preis.euro(p.cent()) + " im Monat";
    }

    private final ShopRepository shopRepo;
    private final EmailService emailService;
    private final String dashboardUrl;
    // Kann der Laden die Zahlung selbst einrichten, fuehrt die Mail dorthin.
    private final String preisUrl;
    private final ZahlungService zahlung;

    /** Ohne Zahlung ueber Stripe - fuer Tests. */
    TestphaseErinnerungService(ShopRepository shopRepo, EmailService emailService, String frontendUrl) {
        this(shopRepo, emailService, frontendUrl, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public TestphaseErinnerungService(ShopRepository shopRepo, EmailService emailService,
                                      @Value("${FRONTEND_URL:https://stempelkarte-frontend.vercel.app}") String frontendUrl,
                                      ZahlungService zahlung) {
        this.zahlung = zahlung;
        this.shopRepo = shopRepo;
        this.emailService = emailService;
        // FRONTEND_URL kann eine Liste sein (CORS); die erste ist die App.
        String erste = frontendUrl.split(",")[0].trim();
        String basis = erste.endsWith("/") ? erste.substring(0, erste.length() - 1) : erste;
        this.dashboardUrl = basis + "/dashboard";
        this.preisUrl = basis + EmailService.PREIS_PFAD;
    }

    @Scheduled(fixedDelay = 30 * 60_000, initialDelay = 6 * 60_000)
    public void lauf() {
        try {
            lauf(Instant.now());
        } catch (Exception e) {
            log.warn("[TEST] Erinnerung abgebrochen: {}", e.getMessage());
        }
    }

    /** Gibt die Zahl der verschickten Mails zurueck. */
    public int lauf(Instant jetzt) {
        int stunde = jetzt.atZone(BERLIN).getHour();
        if (stunde < 9 || stunde >= 20) return 0;
        int gesendet = 0;
        for (Shop shop : shopRepo.findByTestBisNotNull()) {
            if (!shop.isActive() || shop.getEmail() == null || shop.getEmail().isBlank()) continue;
            // Zahlung ist eingerichtet: nach dem Gratis-Monat wird abgebucht, nichts mehr zu erinnern.
            if (shop.hatLaufendesAbo()) continue;
            // Konto loeschen beantragt: das Abo ist dann sofort gekuendigt, die
            // Pruefung oben greift nicht mehr. Ohne diese Zeile bekaeme der Laden
            // weiter "Testphase endet" / "jetzt zahlen".
            if (shop.getLoeschungBeantragtAm() != null) continue;
            // Sonderpreis 0 Euro: es gibt nichts zu zahlen und keine Sperre.
            if (shop.isKostenlos()) continue;
            Integer tage = shop.testTageUebrig(jetzt);
            if (tage == null) continue;
            int ziel;
            EmailService.TestMail art;
            if (tage == 0) {
                boolean gesperrt = TarifPruefung.testVorbei(shop, jetzt);
                ziel = gesperrt ? STUFE_GESPERRT : STUFE_VORBEI;
                art = gesperrt ? EmailService.TestMail.GESPERRT : EmailService.TestMail.VORBEI;
            } else if (tage <= 1) {
                ziel = STUFE_MORGEN;
                art = EmailService.TestMail.MORGEN;
            } else if (tage <= WOCHE_TAGE) {
                ziel = STUFE_WOCHE;
                art = EmailService.TestMail.WOCHE;
            } else {
                continue;
            }
            if (rang(shop.getTestMailStufe()) >= rang(ziel)) continue;
            boolean selbst = zahlung != null && zahlung.moeglich(shop);
            if (emailService.sendTestphaseMail(shop, shop.getTestBis(), art, preisText(shop),
                    selbst ? preisUrl : dashboardUrl, selbst)) {
                shop.setTestMailStufe(ziel);
                shopRepo.save(shop);
                gesendet++;
                log.info("[TEST] Erinnerung '{}' an Laden {}", art, shop.getId());
            }
        }
        return gesendet;
    }
}
