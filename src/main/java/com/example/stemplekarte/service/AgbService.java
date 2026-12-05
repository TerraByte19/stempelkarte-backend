package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;

/**
 * AGB-Zustimmung des Inhabers beim Anmelden.
 *
 * <p>Schalter AGB_PFLICHT (Standard aus) und Fassung AGB_VERSION. Die Pflicht
 * greift nur, wenn BEIDES gesetzt ist: ohne Fassung gibt es nichts, dem man
 * zustimmen koennte. Wird AGB_VERSION spaeter geaendert, gilt die alte
 * Zustimmung nicht mehr und der Laden muss neu zustimmen.
 *
 * <p>Bewusst KEINE Sperre: fehlt die Zustimmung, laufen API, Scanner und
 * Dashboard weiter. Das Frontend zeigt nur den Dialog. Filial-Logins
 * (/api/filiale) und Scanner (Staff-Token) werden nie gefragt - zustimmen
 * muss nur der Inhaber, und er tut es fuer den ganzen Laden.
 */
@Service
public class AgbService {

    private static final Logger log = LoggerFactory.getLogger(AgbService.class);

    /** Laenge der Spalte shops.agb_version. */
    static final int MAX_VERSION_LAENGE = 40;

    private final boolean pflichtSchalter;
    private final String version;
    private final ShopRepository shopRepo;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public AgbService(@Value("${stempelkarte.agb.pflicht:false}") boolean pflichtSchalter,
                      @Value("${stempelkarte.agb.version:}") String version,
                      ShopRepository shopRepo) {
        this(pflichtSchalter, version, shopRepo, Clock.systemUTC());
    }

    AgbService(boolean pflichtSchalter, String version, ShopRepository shopRepo, Clock clock) {
        String v = version == null ? "" : version.trim();
        // Die Spalte agb_version fasst 40 Zeichen. Eine laengere Kennung
        // liesse sich nicht speichern - dann lieber aus und laut im Log.
        if (v.length() > MAX_VERSION_LAENGE) {
            log.error("AGB_VERSION ist laenger als {} Zeichen ({}) - die AGB-Zustimmung bleibt aus.",
                    MAX_VERSION_LAENGE, v.length());
            v = "";
        } else if (pflichtSchalter && v.isEmpty()) {
            log.warn("AGB_PFLICHT ist an, aber AGB_VERSION ist leer - die AGB-Zustimmung bleibt aus.");
        }
        this.pflichtSchalter = pflichtSchalter;
        this.version = v;
        this.shopRepo = shopRepo;
        this.clock = clock;
    }

    /** Pflicht wirklich an: Schalter an UND eine Fassung gesetzt. */
    public boolean pflicht() {
        return pflichtSchalter && !version.isEmpty();
    }

    /** Aktuelle Fassung, leer = keine gesetzt. */
    public String version() {
        return version;
    }

    /**
     * Stand fuer das Dashboard (steckt in GET /api/shop/me unter "agb").
     *
     * @param zustimmungNoetig true = das Frontend zeigt den Dialog. Nur bei
     *                         eingeschalteter Pflicht und fehlender oder
     *                         veralteter Zustimmung.
     */
    public record Stand(boolean pflicht, String version, boolean akzeptiert,
                        String akzeptierteVersion, String akzeptiertAm,
                        boolean zustimmungNoetig) {}

    public Stand stand(Shop shop) {
        boolean akzeptiert = shop.hatAgbAkzeptiert(version);
        return new Stand(pflicht(), version, akzeptiert,
                shop.getAgbVersion(),
                shop.getAgbAkzeptiertAm() != null ? shop.getAgbAkzeptiertAm().toString() : null,
                pflicht() && !akzeptiert);
    }

    /** Oeffentlich (Seite /agb, Footer): nur Schalter und Fassung. */
    public record Oeffentlich(boolean inKraft, String version) {}

    public Oeffentlich oeffentlich() {
        return new Oeffentlich(pflicht(), pflicht() ? version : null);
    }

    /**
     * Der Inhaber stimmt der aktuellen Fassung zu.
     *
     * @param gezeigteVersion die Fassung, die der Dialog gezeigt hat. Weicht
     *                        sie ab (AGB_VERSION wurde inzwischen geaendert),
     *                        gibt es 409 und der Dialog laedt neu.
     * @param login           E-Mail des Inhaber-Logins
     */
    @Transactional
    public Stand akzeptieren(String shopId, String gezeigteVersion, String login) {
        if (!pflicht()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Die AGB-Zustimmung ist noch nicht eingeschaltet.");
        }
        if (gezeigteVersion == null || !version.equals(gezeigteVersion.trim())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Die AGB wurden inzwischen geändert. Bitte lade die Seite neu.");
        }
        Shop shop = shopRepo.findById(shopId)
                .orElseThrow(() -> new java.util.NoSuchElementException("Laden nicht gefunden"));
        if (!shop.hatAgbAkzeptiert(version)) {
            shop.agbAkzeptieren(version, login, Instant.now(clock));
            shopRepo.save(shop);
            log.info("AGB {} akzeptiert: Laden {} durch {}", version, shopId, login);
        }
        return stand(shop);
    }
}
