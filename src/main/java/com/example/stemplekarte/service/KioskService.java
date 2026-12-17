package com.example.stemplekarte.service;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.ScanLog;
import com.example.stemplekarte.model.ScanResult;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.ScanLogRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.NoSuchElementException;
import java.util.Optional;

/**
 * Selbst-Stempeln am Tablet (Zugang mit Rolle KIOSK): der Kunde haelt seine
 * Karte vor die Kamera, ohne Personal. Damit das kein Stempel-Automat wird,
 * prueft dieser Dienst VOR dem Stempel:
 *
 * - nur Stempelkarten (Punkte, Mitglied, 10er: beim Personal)
 * - Willkommensgeschenk offen: erst beim Personal einloesen
 * - Karte voll: nicht stempeln, denn ein Scan auf einer vollen Karte wuerde
 *   die Praemie einloesen - die gibt das Personal. Ausser der Zugang hat den
 *   Schalter "Darf Prämien einlösen" (StaffToken.selbstEinloesen): dann loest
 *   der Scan die Praemie ein, genau wie beim Personal (processScan), sofort:
 *   die Sperrzeit gilt nur fuer Stempel, "ein Code, ein Scan" auch fuers Einloesen
 * - Sperrzeit: nach einem Stempel (egal von wem) so viele Stunden Pause, wie
 *   der Laden eingestellt hat (Shop.kioskSperreStunden, Standard 2; 0 = keine).
 *   Am Scan-Display gibt ein Code einer Karte immer nur einen Stempel
 *
 * stempeln() macht Pruefung und Stempel in EINER Transaktion mit Zeilensperre,
 * damit zwei Tablets mit derselben Karte im selben Moment nicht beide durch
 * die Pruefung kommen.
 *
 * Die Meldungen gehen an den Kunden, deshalb in seiner Sprache.
 * Ablehnung = 400 mit Klartext, der Kiosk zeigt sie an. Ist der Kunde nicht
 * bekannt (kein Code von uns, Karte eines anderen Ladens), gibt es keine
 * Sprache: dann kommt ein code mit, und das Tablet nimmt seine eigene.
 */
@Service
public class KioskService {

    /** Kein Code einer Stempelkarte (Webseite, Produkt, kaputt). */
    public static final String UNLESBAR = "KIOSK_UNLESBAR";
    /** Karte unbekannt, geloescht oder von einem anderen Laden. */
    public static final String FREMD = "KIOSK_FREMD";
    /** Kette: die Karte gilt nicht in der Filiale dieses Tablets. */
    public static final String FILIALE = "KIOSK_FILIALE";

    /** Der Kunde bekommt keinen Stempel. code ist null, wenn der Text schon in seiner Sprache ist. */
    public static class Ablehnung extends IllegalArgumentException {
        private final String code;

        public Ablehnung(String text, String code) {
            super(text);
            this.code = code;
        }

        public String getCode() { return code; }

        static Ablehnung ohneKunde(String key, String code) {
            return new Ablehnung(Texts.t(Texts.STANDARD, key), code);
        }
    }

    /** Fuer den ScanController: KartenGeltung hat die Karte fuer diese Filiale abgelehnt. */
    public static Ablehnung filialeGiltNicht() {
        return Ablehnung.ohneKunde("kiosk.branch", FILIALE);
    }

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final DateTimeFormatter UHR = DateTimeFormatter.ofPattern("HH:mm");

    private final CustomerCardRepository customerCardRepo;
    private final CardRepository cardRepo;
    private final ScanLogRepository scanLogRepo;
    private final CustomerService customerService;

    public KioskService(CustomerCardRepository customerCardRepo, CardRepository cardRepo,
                        ScanLogRepository scanLogRepo, CustomerService customerService) {
        this.customerCardRepo = customerCardRepo;
        this.cardRepo = cardRepo;
        this.scanLogRepo = scanLogRepo;
        this.customerService = customerService;
    }

    /**
     * Der Kiosk-Stempel: Zeile sperren, pruefen, genau einen Stempel geben,
     * alles in einer Transaktion.
     *
     * Vorher lief pruefe() ohne Transaktion und processScan() danach in
     * einer eigenen. Zwei Tablets, die dieselbe Karte im selben Moment sahen,
     * kamen beide durch die Pruefung und gaben zwei Stempel. Jetzt wartet das
     * zweite an der Sperre, bis das erste fertig ist, sieht dessen Scan im
     * Protokoll und meldet die Sperrzeit.
     *
     * Die Sperre kommt VOR jedem Laden, auch vor QrPayload.parse mit
     * Datenbank: alles, was danach gelesen wird, zeigt den Stand nach dem
     * anderen Tablet. processScan laeuft in derselben Transaktion mit.
     */
    @Transactional
    public ScanResult stempeln(Shop shop, String qrPayload, Instant jetzt, String staffLabel, String ortId) {
        return stempeln(shop, qrPayload, jetzt, staffLabel, ortId, false);
    }

    /** einloesen: Schalter "Darf Prämien einlösen" des Zugangs (StaffToken.selbstEinloesen). */
    @Transactional
    public ScanResult stempeln(Shop shop, String qrPayload, Instant jetzt, String staffLabel, String ortId,
                               boolean einloesen) {
        return stempelnProCode(shop, qrPayload, jetzt, staffLabel, ortId, null, einloesen);
    }

    /**
     * Wie stempeln, fuer das Scan-Display: codeSeit ist der Anfang des
     * gescannten Codes. Hat die Karte seitdem schon einen Stempel, gibt es
     * keinen zweiten - auch ohne Sperrzeit bringt Neuladen der Seite nichts.
     */
    @Transactional
    public ScanResult stempelnProCode(Shop shop, String qrPayload, Instant jetzt, String staffLabel,
                                      String ortId, Instant codeSeit) {
        return stempelnProCode(shop, qrPayload, jetzt, staffLabel, ortId, codeSeit, false);
    }

    /**
     * einloesen = true: auf einer vollen Karte loest der Scan die Praemie ein
     * (processScan mit einem Stempel, wie am Scanner des Personals). Unter
     * derselben Zeilensperre: zwei gleichzeitige Scans sehen nacheinander die
     * Karte, der zweite findet sie nicht mehr voll und haengt an der Sperrzeit.
     */
    @Transactional
    public ScanResult stempelnProCode(Shop shop, String qrPayload, Instant jetzt, String staffLabel,
                                      String ortId, Instant codeSeit, boolean einloesen) {
        sperren(qrPayload);
        pruefe(shop, qrPayload, jetzt, codeSeit, einloesen);
        try {
            return customerService.processScan(qrPayload, shop, 1, staffLabel, ortId);
        } catch (NoSuchElementException e) {
            // Alter, langer QR-Code eines geloeschten Kunden.
            throw Ablehnung.ohneKunde("kiosk.foreign", FREMD);
        }
    }

    /** Kurzer QR: ueber die Kundenkarten-ID. Langer QR: ueber Kunde und Karte. Beides ohne Laden. */
    private void sperren(String qrPayload) {
        // Ohne Sprache des Kunden: wer es ist, darf der Zahlcode hier nicht verraten.
        if (QrPayload.istGuthaben(qrPayload)) {
            throw new Ablehnung(Texts.t(Texts.STANDARD, "kiosk.not_stamp"), null);
        }
        String id;
        QrPayload qr = null;
        try {
            id = QrPayload.kurzeId(qrPayload);
            if (id == null) qr = QrPayload.parse(qrPayload == null ? "" : qrPayload.trim());
        } catch (IllegalArgumentException e) {
            // Der Text von QrPayload ist fuers Personal (mit Fehler des JSON-Lesers).
            throw Ablehnung.ohneKunde("kiosk.unreadable", UNLESBAR);
        }
        if (id != null) customerCardRepo.sperrePerId(id);
        else customerCardRepo.sperrePerKundeUndKarte(qr.customerId(), qr.cardId());
    }

    /** Wirft, wenn der Kiosk NICHT stempeln darf. Sonst passiert nichts. */
    public void pruefe(Shop shop, String qrPayload, Instant jetzt) {
        pruefe(shop, qrPayload, jetzt, null, false);
    }

    private void pruefe(Shop shop, String qrPayload, Instant jetzt, Instant codeSeit, boolean einloesen) {
        QrPayload qr;
        try {
            qr = QrPayload.parse(qrPayload, customerCardRepo);
        } catch (NoSuchElementException e) {
            throw Ablehnung.ohneKunde("kiosk.foreign", FREMD);
        }
        Card card = cardRepo.findById(qr.cardId())
                .filter(k -> k.getShop() != null && k.getShop().getId().equals(shop.getId()))
                .orElseThrow(() -> Ablehnung.ohneKunde("kiosk.foreign", FREMD));
        Optional<CustomerCard> cc = customerCardRepo.findByCustomer_IdAndCard_Id(qr.customerId(), card.getId());
        String lang = Texts.sprache(cc.map(CustomerCard::getCustomer).orElse(null), shop);

        if (!card.isStamp()) {
            throw new Ablehnung(Texts.t(lang, "kiosk.not_stamp"), null);
        }
        if (cc.isEmpty()) return;   // erste Karte: der Stempel legt sie an

        CustomerCard k = cc.get();
        if (k.isWillkommenOffen()) {
            throw new Ablehnung(Texts.t(lang, "kiosk.welcome"), null);
        }
        boolean voll = k.getStamps() >= card.getRewardThreshold();
        if (voll && !einloesen) {
            throw new Ablehnung(Texts.t(lang, "kiosk.full", card.getRewardText()), null);
        }
        // Volle Karte mit Schalter: sofort einloesen, die Sperrzeit gilt nur
        // fuer Stempel - wer gerade den letzten Stempel bekam, will die Praemie
        // jetzt. Am Display gilt weiter "ein Code, ein Scan": Neuladen loest
        // nichts aus Versehen ein.
        String art = voll ? "kiosk.redeem_locked" : "kiosk.locked";
        Duration sperre = Shop.kioskSperreDauer(shop.getKioskSperreStunden());
        scanLogRepo.findTopByShopIdAndCustomerIdAndCardIdOrderByScannedAtDesc(
                        shop.getId(), qr.customerId(), card.getId())
                .map(ScanLog::getScannedAt)
                .ifPresent(letzter -> {
                    if (letzter == null) return;
                    if (!voll && letzter.plus(sperre).isAfter(jetzt)) {
                        throw new Ablehnung(sperrText(lang, letzter.plus(sperre), jetzt, art), null);
                    }
                    // Ein Code, ein Stempel: weiter geht es mit dem naechsten Code des Displays.
                    if (codeSeit != null && !letzter.isBefore(codeSeit)) {
                        throw new Ablehnung(sperrText(lang,
                                codeSeit.plusSeconds(SelbstScanCode.FENSTER), jetzt, art), null);
                    }
                });
    }

    private static final DateTimeFormatter DATUM = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    /**
     * "ab 01:00 Uhr" allein las der Kunde bei 24 Stunden Sperre als "jetzt":
     * die Uhrzeit war die von heute (Kiosk-Test 12.12.). Deshalb mit Tag,
     * sobald der naechste Stempel nicht mehr heute geht: morgen, sonst das
     * Datum. Gezaehlt in der Zeit des Ladens - alle Laeden laufen auf Berlin.
     */
    static String sperrText(String lang, Instant ab, Instant jetzt) {
        return sperrText(lang, ab, jetzt, "kiosk.locked");
    }

    /** art: "kiosk.locked" (naechster Stempel) oder "kiosk.redeem_locked" (Praemie einloesen). */
    static String sperrText(String lang, Instant ab, Instant jetzt, String art) {
        // Auf die volle Minute aufrunden: "ab 14:05" darf nicht vor 14:05:40 liegen.
        java.time.ZonedDateTime abZeit = ab.atZone(BERLIN);
        java.time.ZonedDateTime minute = abZeit.truncatedTo(java.time.temporal.ChronoUnit.MINUTES);
        if (minute.isBefore(abZeit)) abZeit = minute.plusMinutes(1);
        long tage = java.time.temporal.ChronoUnit.DAYS.between(
                jetzt.atZone(BERLIN).toLocalDate(), abZeit.toLocalDate());
        String uhr = UHR.format(abZeit);
        if (tage <= 0) return Texts.t(lang, art, uhr);
        if (tage == 1) return Texts.t(lang, art + "_tomorrow", uhr);
        return Texts.t(lang, art + "_date", DATUM.format(abZeit), uhr);
    }
}
