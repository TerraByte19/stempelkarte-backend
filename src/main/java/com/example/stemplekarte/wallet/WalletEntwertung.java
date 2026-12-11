package com.example.stemplekarte.wallet;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.WalletGrabstein;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.WalletGrabsteinRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Geloeschte Karten in der Wallet als "ungueltig" markieren.
 *
 * <p>Vorher blieb ein Pass nach dem Loeschen der Karte auf dem iPhone liegen
 * und sah aus wie immer - mit QR-Code, Stempelstand, Sperrbildschirm-Hinweis
 * am Laden. Der Kunde zeigte ihn vor und der Laden konnte nicht stempeln.
 *
 * <p>Drei Wege fuehren hierher:
 * <ul>
 *   <li>Laden geloescht (LadenLoeschung: Admin-Panel und 30 Tage nach
 *       Vertragsende) und DSGVO-Loeschung eines Kunden
 *       (CustomerService#deleteCustomerData): die Kundenkarten verschwinden.
 *       {@link #vorLoeschen} schreibt VOR dem Loeschen einen Grabstein
 *       (WalletGrabstein) fuer jede Karte mit registriertem iPhone und laesst
 *       deren Geraete-Registrierungen stehen.</li>
 *   <li>Karte vom Laden geloescht (CardService#deactivate, endgueltig): die
 *       Kundenkarten bleiben, ApplePassService baut fuer eine inaktive Karte
 *       den ungueltigen Pass. {@link #karteDeaktiviert} hebt updatedAt an.</li>
 * </ul>
 *
 * <p>Warum die Registrierungen stehen bleiben muessen: ein Push sagt dem
 * iPhone nur "frag nach". Es fragt dann GET /devices/{id}/registrations -
 * und das antwortet nur fuer Karten, zu denen das Geraet registriert ist.
 * Waeren die Registrierungen mit der Karte weg, ginge der Push ins Leere.
 * Ausserdem holt sich ein iPhone, das beim Push offline war oder dessen
 * Push Apple wegen des Tageslimits (~3 pro Karte) verworfen hat, den Stand
 * beim naechsten eigenen Abruf - auch dafuer braucht es die Registrierung.
 *
 * <p>Nach dem Commit: ein Push je Karte an ihre Geraete (leise, gedrosselt,
 * eigener Thread) und bei Google das Objekt auf EXPIRED. Beides
 * bestmoeglich: was nicht klappt, holt das iPhone beim naechsten Abruf.
 * Beim Loeschen wird das Google-Objekt zusaetzlich geleert und das so lange
 * wiederholt, bis es klappt (GoogleLoeschungen).
 *
 * <p>Aufraeumen: {@link #aufraeumen} loescht Grabstein und Registrierungen
 * nach {@code stempelkarte.wallet.grabstein-tage} (Standard 90) bei einem
 * geloeschten Laden und nach {@code stempelkarte.wallet.grabstein-tage-dsgvo}
 * (Standard 30) bei einer DSGVO-Loeschung ({@link #vorLoeschenDsgvo}) -
 * Inhaber-Entscheidung: die Registrierung traegt den Push-Token des Geraets
 * eines Menschen, der die Loeschung verlangt hat. Bis dahin hat praktisch
 * jedes iPhone nachgefragt; danach bleibt ein Pass, der den Stand noch nicht
 * geholt hat, eben auf dem alten Stand.
 */
@Service
public class WalletEntwertung {

    private static final Logger log = LoggerFactory.getLogger(WalletEntwertung.class);

    /** Pause zwischen Paketen beim Push: jedes iPhone holt danach seinen Pass. */
    static final int PAKET = 20;
    private static final long PAUSE_STANDARD_MS = 5_000L;
    /** IN-Listen klein halten (Postgres-Grenze fuer Parameter). */
    private static final int ABFRAGE_PAKET = 500;

    private final WalletGrabsteinRepository grabsteine;
    private final AppleDeviceRepository geraete;
    private final CustomerCardRepository kundenkarten;
    private final int tage;
    private final int tageDsgvo;

    // Optional: Tests ohne Wallet bauen den Dienst ohne Push.
    @Autowired(required = false)
    private ApnsPushService apns;
    @Autowired(required = false)
    private GoogleWalletService google;
    @Autowired(required = false)
    private GoogleLoeschungen googleLoeschungen;

    private Executor executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "wallet-entwertung");
        t.setDaemon(true);
        return t;
    });
    private long pauseMs = PAUSE_STANDARD_MS;

    public WalletEntwertung(WalletGrabsteinRepository grabsteine, AppleDeviceRepository geraete,
                            CustomerCardRepository kundenkarten, int tage) {
        this(grabsteine, geraete, kundenkarten, tage, 30);
    }

    @Autowired
    public WalletEntwertung(WalletGrabsteinRepository grabsteine, AppleDeviceRepository geraete,
                            CustomerCardRepository kundenkarten,
                            @Value("${stempelkarte.wallet.grabstein-tage:90}") int tage,
                            @Value("${stempelkarte.wallet.grabstein-tage-dsgvo:30}") int tageDsgvo) {
        this.grabsteine = grabsteine;
        this.geraete = geraete;
        this.kundenkarten = kundenkarten;
        // 0 oder weniger hiesse "sofort wegraeumen" - dann kaeme kein iPhone mehr an.
        this.tage = tage > 0 ? tage : 90;
        this.tageDsgvo = tageDsgvo > 0 ? tageDsgvo : 30;
    }

    // Fuer Tests.
    void executor(Executor e) { this.executor = e; }
    void pauseMs(long ms) { this.pauseMs = ms; }
    void apns(ApnsPushService a) { this.apns = a; }
    void google(GoogleWalletService g) { this.google = g; }
    void googleLoeschungen(GoogleLoeschungen g) { this.googleLoeschungen = g; }
    int tage() { return tage; }
    int tageDsgvo() { return tageDsgvo; }

    /**
     * Im Loeschvorgang aufrufen, BEVOR die Kundenkarten geloescht werden
     * (Laden- und Kundendaten werden hier noch gelesen).
     *
     * @return Seriennummern mit Grabstein. Deren Apple-Registrierungen
     *         duerfen NICHT geloescht werden; alle anderen schon.
     */
    @Transactional
    public Set<String> vorLoeschen(Collection<CustomerCard> karten) {
        return vorLoeschen(karten, false);
    }

    /**
     * Wie {@link #vorLoeschen}, aber fuer die DSGVO-Loeschung eines Kunden:
     * Grabstein und Registrierungen bleiben nur grabstein-tage-dsgvo (30).
     */
    @Transactional
    public Set<String> vorLoeschenDsgvo(Collection<CustomerCard> karten) {
        return vorLoeschen(karten, true);
    }

    private Set<String> vorLoeschen(Collection<CustomerCard> karten, boolean dsgvo) {
        if (karten == null || karten.isEmpty()) return Set.of();
        List<String> alle = new ArrayList<>();
        for (CustomerCard cc : karten) alle.add(cc.getId());
        // Alle Karten, auch die ohne Google-Merker (Grund: GoogleLoeschungen).
        if (googleLoeschungen != null) googleLoeschungen.vormerken(alle);
        Set<String> mitGeraet = mitGeraet(alle);

        Instant jetzt = Instant.now();
        Set<String> geschrieben = new LinkedHashSet<>();
        for (CustomerCard cc : karten) {
            if (!mitGeraet.contains(cc.getId()) || cc.getAuthToken() == null) continue;
            Card card = cc.getCard();
            Shop shop = card != null ? card.getShop() : null;
            grabsteine.save(WalletGrabstein.create(cc.getId(), cc.getAuthToken(),
                    Texts.sprache(cc.getCustomer(), shop),
                    // Name wie im lebenden Pass (eigener Wallet-Name, sonst Laden).
                    card != null ? card.walletNameOderLaden() : shop != null ? shop.getName() : null,
                    card != null ? card.getName() : null,
                    jetzt, dsgvo));
            geschrieben.add(cc.getId());
        }
        log.info("[WALLET] ENTWERTUNG-VORGEMERKT kundenkarten={} grabsteine={} dsgvo={}",
                alle.size(), geschrieben.size(), dsgvo);
        List<String> grabsteinSerials = new ArrayList<>(geschrieben);
        nachCommit(() -> {
            versende(grabsteinSerials, List.of());
            if (googleLoeschungen != null) googleLoeschungen.sofort(alle);
        }, grabsteinSerials);
        return geschrieben;
    }

    /**
     * Karte vom Laden deaktiviert (= geloescht, es gibt kein Zurueck). Hebt
     * updatedAt aller Kundenkarten an, damit die Poll-Liste sie meldet und
     * der Pass-Cache neu baut, und schickt nach dem Commit die Pushes.
     */
    @Transactional
    public void karteDeaktiviert(Card card) {
        int angehoben = kundenkarten.passAuffrischenFuerKarte(card, Instant.now());
        List<String> alle = kundenkarten.idsVonKarte(card);
        List<String> apple = new ArrayList<>(mitGeraet(alle));
        log.info("[WALLET] ENTWERTUNG-KARTE card={} kundenkarten={} mitIphone={} angehoben={}",
                card.getId(), alle.size(), apple.size(), angehoben);
        List<String> googleIds = kundenkarten.idsVonKarteFuerGoogle(card);
        nachCommit(() -> versende(apple, googleIds), List.of());
    }

    public Optional<WalletGrabstein> grabstein(String serial) {
        if (serial == null) return Optional.empty();
        return grabsteine.findById(serial);
    }

    /** Taeglich nachts: abgelaufene Grabsteine samt Registrierungen weg. */
    @Scheduled(cron = "0 45 3 * * *", zone = "Europe/Berlin")
    @Transactional
    public void aufraeumen() {
        try {
            aufraeumen(Instant.now());
        } catch (Exception e) {
            log.warn("[WALLET] GRABSTEIN-AUFRAEUMEN abgebrochen: {}", e.getMessage());
        }
    }

    /** Gibt die Zahl der geloeschten Grabsteine zurueck. */
    @Transactional
    public int aufraeumen(Instant jetzt) {
        Instant grenze = jetzt.minus(Duration.ofDays(tage));
        Instant grenzeDsgvo = jetzt.minus(Duration.ofDays(tageDsgvo));
        int regs = grabsteine.loescheRegistrierungenAelterAls(grenze, grenzeDsgvo);
        int weg = grabsteine.loescheAelterAls(grenze, grenzeDsgvo);
        if (weg > 0 || regs > 0) {
            log.info("[WALLET] GRABSTEIN-AUFRAEUMEN grabsteine={} registrierungen={} nachTagen={} dsgvoNachTagen={}",
                    weg, regs, tage, tageDsgvo);
        }
        return weg;
    }

    private Set<String> mitGeraet(List<String> serials) {
        Set<String> out = new LinkedHashSet<>();
        for (int i = 0; i < serials.size(); i += ABFRAGE_PAKET) {
            out.addAll(geraete.findSerialsMitGeraet(serials.subList(i, Math.min(i + ABFRAGE_PAKET, serials.size()))));
        }
        return out;
    }

    /**
     * Push und Google erst nach dem Commit: vorher findet das iPhone beim
     * Nachfragen noch die alte Karte (oder keinen Grabstein), und bei einem
     * Rollback waere die Karte ungueltig markiert, obwohl es sie noch gibt.
     */
    private void nachCommit(Runnable auftrag, List<String> grabsteinSerials) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() {
                    loeschzeitNachCommit(grabsteinSerials);
                    executor.execute(auftrag);
                }
            });
        } else {
            executor.execute(auftrag);
        }
    }

    /**
     * Loeschzeit der Grabsteine auf "jetzt, nach dem Commit" setzen.
     *
     * <p>Warum: geloeschtAm wurde mitten in der Loeschung gesetzt, sichtbar
     * wird der Grabstein aber erst mit dem Commit (bei einem grossen Laden
     * Sekunden spaeter). Fragte das iPhone dazwischen und bekam wegen einer
     * anderen Karte einen Stand NACH dieser Loeschzeit zurueck, meldete die
     * Poll-Liste den Grabstein danach nie (geloeschtAm > passesUpdatedSince
     * war schon vorbei) - der Pass blieb gueltig aussehend liegen. Mit der
     * Zeit nach dem Commit liegt die Loeschzeit hinter jedem Stand, den ein
     * iPhone vor dem Commit bekommen haben kann.
     *
     * <p>Eigene Transaktion (REQUIRES_NEW am Repository): die alte ist schon
     * committet. Klappt es nicht, bleibt die alte Loeschzeit - wie vorher.
     */
    void loeschzeitNachCommit(List<String> serials) {
        if (serials.isEmpty()) return;
        try {
            Instant jetzt = Instant.now();
            int gesetzt = 0;
            for (int i = 0; i < serials.size(); i += ABFRAGE_PAKET) {
                gesetzt += grabsteine.loeschzeitSetzen(
                        serials.subList(i, Math.min(i + ABFRAGE_PAKET, serials.size())), jetzt);
            }
            log.info("[WALLET] GRABSTEIN-LOESCHZEIT nachCommit={} gesetzt={}", serials.size(), gesetzt);
        } catch (RuntimeException e) {
            log.warn("[WALLET] GRABSTEIN-LOESCHZEIT nicht gesetzt: {}", e.getMessage());
        }
    }

    void versende(List<String> apple, List<String> googleIds) {
        int gesendet = 0, fehler = 0;
        ApnsPushService a = apns;
        if (a != null && a.aktiv()) {
            for (int i = 0; i < apple.size(); i++) {
                if (i > 0 && i % PAKET == 0 && pauseMs > 0) {
                    try {
                        Thread.sleep(pauseMs);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                try {
                    ApnsPushService.PushErgebnis p = a.pushAnGeraete(apple.get(i), true);
                    gesendet += p.gesendet();
                    fehler += p.fehler();
                } catch (ApnsPushService.SchluesselFehler e) {
                    // Gilt fuer jede weitere Karte genauso. Die iPhones holen den
                    // ungueltigen Pass dann beim naechsten eigenen Abruf.
                    log.error("[WALLET] ENTWERTUNG-PUSH-ABBRUCH grund={}", e.getMessage());
                    break;
                } catch (RuntimeException e) {
                    fehler++;
                    log.warn("[WALLET] ENTWERTUNG-PUSH-FEHLER serial={} grund={}", apple.get(i), e.getMessage());
                }
            }
        } else if (!apple.isEmpty()) {
            log.warn("[WALLET] ENTWERTUNG-OHNE-PUSH karten={} grund=APNS_AUS -> iPhones holen den "
                    + "ungueltigen Pass erst beim naechsten eigenen Abruf", apple.size());
        }

        int googleOk = 0;
        GoogleWalletService g = google;
        if (g != null) {
            for (String id : googleIds) {
                if (g.entwerteObjekt(id)) googleOk++;
            }
        }
        log.info("[WALLET] ENTWERTUNG-VERSAND iphoneKarten={} gesendet={} fehler={} googleKarten={} googleAbgelaufen={}",
                apple.size(), gesendet, fehler, googleIds.size(), googleOk);
    }
}
