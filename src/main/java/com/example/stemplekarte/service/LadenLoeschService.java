package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopPaymentRepository;
import com.example.stemplekarte.repository.ShopRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Loescht die Daten eines Ladens 30 Tage nach Vertragsende (AGB § 12 Abs. 7).
 * Laeuft einmal am Tag.
 *
 * <p>Ablauf je Laden: Vertragsende aus dem Stand (Shop.vertragEndeAusStand,
 * nur gekuendigtes Abo bei Stripe). 7 Tage vor der Loeschung eine Mail an
 * den Laden. Geloescht wird fruehestens 7 Tage nach dieser Mail, auch wenn
 * die Frist schon vorbei ist (etwa beim ersten Einschalten). Danach ein
 * Betreiber-Hinweis ohne personenbezogene Daten.
 *
 * <p>Schalter LOESCHUNG_AKTIV (Standard aus). Aus = Trockenlauf: es wird nur
 * geloggt, was geloescht wuerde (Laden-ID, Zahl der Kundenkarten). Keine
 * Mail, keine Loeschung.
 *
 * <p>Sicherungen (schutzGrund), vor der Auswahl UND noch einmal mit
 * Zeilensperre direkt vor dem Loeschen: kein laufendes oder bezahltes Abo,
 * kein Gratismonat, keine Sperre wegen Ausfall, kein Sonderpreis 0, kein
 * Demo-Laden, kein geschuetzter Laden (LOESCHUNG_GESCHUETZT, Ordner
 * "Intern"), keine Zahlung nach dem Vertragsende. Sind mehr Laeden faellig
 * als LOESCHUNG_MAX_PRO_LAUF, wird gar nichts geloescht (Notbremse).
 */
@Service
public class LadenLoeschService {

    private static final Logger log = LoggerFactory.getLogger(LadenLoeschService.class);
    static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    static final int MAIL_VORHER_TAGE = 7;
    /** Kleinere Fristen ergeben keinen Sinn (die Mail kaeme vor dem Vertragsende). */
    static final int FRIST_MIN_TAGE = MAIL_VORHER_TAGE + 1;
    static final String ORDNER_INTERN = "intern";
    private static final DateTimeFormatter DATUM = DateTimeFormatter.ofPattern("dd.MM.yyyy").withZone(BERLIN);

    /** Was ein Lauf getan hat (oder im Trockenlauf getan haette): Laden-IDs. */
    public record Bericht(boolean aktiv, List<String> mails, List<String> geloescht,
                          List<String> wuerdeMail, List<String> wuerdeLoeschen, boolean angehalten) {}

    private final ShopRepository shops;
    private final ShopPaymentRepository zahlungen;
    private final LadenLoeschung loeschung;
    private final EmailService mail;
    private final BetreiberHinweisService hinweise;
    private final boolean aktiv;
    private final int fristTage;
    private final int maxProLauf;
    private final Set<String> geschuetzt;
    private final boolean exportInApp;
    private final String dashboardUrl;

    @Autowired(required = false)
    private TransactionTemplate tx;

    public LadenLoeschService(ShopRepository shops, ShopPaymentRepository zahlungen, LadenLoeschung loeschung,
                              EmailService mail, BetreiberHinweisService hinweise,
                              @Value("${stempelkarte.loeschung.aktiv:false}") boolean aktiv,
                              @Value("${stempelkarte.loeschung.frist-tage:30}") int fristTage,
                              @Value("${stempelkarte.loeschung.max-pro-lauf:3}") int maxProLauf,
                              @Value("${stempelkarte.loeschung.geschuetzt:}") String geschuetzt,
                              @Value("${stempelkarte.loeschung.export-in-app:false}") boolean exportInApp,
                              @Value("${FRONTEND_URL:https://stempelkarte-frontend.vercel.app}") String frontendUrl) {
        this.shops = shops;
        this.zahlungen = zahlungen;
        this.loeschung = loeschung;
        this.mail = mail;
        this.hinweise = hinweise;
        this.aktiv = aktiv;
        if (fristTage < FRIST_MIN_TAGE) {
            log.warn("[LOESCHUNG] LOESCHUNG_FRIST_TAGE={} zu klein, es gelten {}", fristTage, FRIST_MIN_TAGE);
        }
        this.fristTage = Math.max(fristTage, FRIST_MIN_TAGE);
        this.maxProLauf = Math.max(maxProLauf, 0);
        this.geschuetzt = geschuetzt == null ? Set.of() : Arrays.stream(geschuetzt.split(","))
                .map(String::strip).filter(s -> !s.isEmpty()).collect(Collectors.toUnmodifiableSet());
        this.exportInApp = exportInApp;
        // FRONTEND_URL kann eine Liste sein (CORS); die erste ist die App.
        String erste = frontendUrl.split(",")[0].trim();
        this.dashboardUrl = (erste.endsWith("/") ? erste.substring(0, erste.length() - 1) : erste) + "/dashboard";
        log.info("[LOESCHUNG] {} (Frist {} Tage, hoechstens {} je Lauf, {} geschuetzt)",
                aktiv ? "AKTIV" : "Trockenlauf", this.fristTage, this.maxProLauf, this.geschuetzt.size());
    }

    void tx(TransactionTemplate tx) { this.tx = tx; }

    public boolean isAktiv() { return aktiv; }
    public int getFristTage() { return fristTage; }

    /** Taeglich 10:15 Uhr Berlin - tagsueber, damit die Mail nicht nachts kommt. */
    @Scheduled(cron = "0 15 10 * * *", zone = "Europe/Berlin")
    public void lauf() {
        try {
            lauf(Instant.now());
        } catch (Exception e) {
            log.error("[LOESCHUNG] Lauf abgebrochen: {}", e.getMessage(), e);
        }
    }

    public Bericht lauf(Instant jetzt) {
        List<String> mails = new ArrayList<>();
        List<String> geloescht = new ArrayList<>();
        List<String> wuerdeMail = new ArrayList<>();
        List<String> wuerdeLoeschen = new ArrayList<>();
        List<String> faellig = new ArrayList<>();

        for (Shop shop : shops.findByStripeStatusIn(Shop.ABO_ENDE)) {
            // Auch fuer Laeden, die vor diesem Feld gekuendigt haben.
            if (shop.vertragEndeAbgleichen()) shops.save(shop);
            Instant ende = shop.getVertragEndeAm();
            if (ende == null) continue;
            String schutz = schutzGrund(shop, jetzt);
            if (schutz != null) {
                log.info("[LOESCHUNG] Laden {} uebersprungen: {}", shop.getId(), schutz);
                continue;
            }
            Instant loeschAb = loeschAb(ende);
            Instant mailAb = loeschAb.minus(Duration.ofDays(MAIL_VORHER_TAGE));
            if (jetzt.isBefore(mailAb)) continue;

            if (!aktiv) {
                int karten = loeschung.kundenkarten(shop);
                if (shop.getLoeschMailAm() == null) {
                    wuerdeMail.add(shop.getId());
                    log.info("[LOESCHUNG] Trockenlauf: Mail an Laden {} wuerde rausgehen (Vertragsende {}, Loeschung ab {})",
                            shop.getId(), DATUM.format(ende), DATUM.format(loeschAb));
                }
                if (!jetzt.isBefore(loeschAb)) {
                    wuerdeLoeschen.add(shop.getId());
                    log.info("[LOESCHUNG] Trockenlauf: wuerde Laden {} loeschen, {} Kundenkarten (Vertragsende {})",
                            shop.getId(), karten, DATUM.format(ende));
                }
                continue;
            }

            if (shop.getLoeschMailAm() == null) {
                if (mailSchicken(shop, ende, jetzt)) mails.add(shop.getId());
                continue;
            }
            if (!jetzt.isBefore(loeschenAb(shop))) faellig.add(shop.getId());
        }

        if (!aktiv) {
            if (!wuerdeMail.isEmpty() || !wuerdeLoeschen.isEmpty()) {
                log.info("[LOESCHUNG] Trockenlauf fertig: {} Mail(s), {} Loeschung(en) waeren faellig",
                        wuerdeMail.size(), wuerdeLoeschen.size());
            }
            return new Bericht(false, mails, geloescht, wuerdeMail, wuerdeLoeschen, false);
        }

        if (faellig.size() > maxProLauf) {
            // Notbremse: so viele auf einmal ist eher ein Fehler als Alltag.
            log.error("[LOESCHUNG] ANGEHALTEN: {} Laeden faellig, erlaubt sind {} je Lauf. Nichts geloescht.",
                    faellig.size(), maxProLauf);
            hinweise.melden("LOESCHUNG", null, null, "Löschung angehalten",
                    faellig.size() + " Läden sind zur Löschung fällig, erlaubt sind " + maxProLauf
                            + " je Lauf. Es wurde nichts gelöscht. Bitte prüfen (Log [LOESCHUNG]) und "
                            + "LOESCHUNG_MAX_PRO_LAUF anpassen, wenn das so stimmt.");
            return new Bericht(true, mails, geloescht, wuerdeMail, wuerdeLoeschen, true);
        }

        for (String id : faellig) {
            try {
                LadenLoeschung.Ergebnis e = loescheGeprueft(id, jetzt);
                if (e == null) continue;
                int bilder = loeschung.bilderLoeschen(e);
                geloescht.add(id);
                // Ohne Ladennamen und Mail-Adresse: nur die ID und Zahlen.
                hinweise.melden("LOESCHUNG", id, null, "Laden-Daten gelöscht",
                        "Laden " + id + " wurde " + fristTage + " Tage nach Vertragsende gelöscht: "
                                + e.karten() + " Karten, " + e.kundenkarten() + " Kundenkarten, "
                                + e.kunden() + " Kunden ohne weitere Karten, " + e.scans() + " Scans, "
                                + bilder + " von " + e.bilder().size() + " Bildern bei Cloudinary. "
                                + "Zahlungen bleiben gespeichert (Aufbewahrungspflicht).");
            } catch (RuntimeException ex) {
                log.error("[LOESCHUNG] Laden {} nicht geloescht: {}", id, ex.getMessage(), ex);
            }
        }
        return new Bericht(true, mails, geloescht, wuerdeMail, wuerdeLoeschen, false);
    }

    /**
     * Grund, den Laden NICHT zu loeschen, oder null. Jede Bedingung fuer
     * sich reicht. Wird zweimal geprueft: bei der Auswahl und mit
     * Zeilensperre direkt vor dem Loeschen.
     */
    String schutzGrund(Shop shop, Instant jetzt) {
        if (shop.isDemo()) return "Demo-Laden";
        if (geschuetzt.contains(shop.getId())) return "geschuetzt (LOESCHUNG_GESCHUETZT)";
        if (shop.getAdminOrdner() != null && ORDNER_INTERN.equals(shop.getAdminOrdner().strip().toLowerCase(Locale.ROOT))) {
            return "Ordner Intern";
        }
        if (shop.hatLaufendesAbo()) return "Abo laeuft";
        if (shop.getStripeStatus() == null || !Shop.ABO_ENDE.contains(shop.getStripeStatus())) return "Abo nicht beendet";
        if (shop.getTestBis() != null) return "Gratismonat (Testphase gesetzt)";
        if (shop.sperreWegenAusfall()) return "Sperre wegen Ausfall, kein Vertragsende";
        if (shop.getFesterPreisCent() != null && shop.getFesterPreisCent() == 0) return "Sonderpreis 0";
        Instant ende = shop.getVertragEndeAm();
        if (ende == null) return "kein Vertragsende";
        // Bezahlt bis: die Frist laeuft erst ab dem Tag danach.
        LocalDate bezahlt = shop.getPaidUntil();
        if (bezahlt != null) {
            Instant bezahltEnde = bezahlt.plusDays(1).atStartOfDay(BERLIN).toInstant();
            if (bezahltEnde.isAfter(ende) || jetzt.isBefore(bezahltEnde)) {
                return "bezahlter Zeitraum laeuft bis " + bezahlt;
            }
        }
        if (zahlungen.existsByShopIdAndCreatedAtAfter(shop.getId(), ende)) return "Zahlung nach Vertragsende";
        return null;
    }

    Instant loeschAb(Instant vertragEnde) {
        return vertragEnde.plus(Duration.ofDays(fristTage));
    }

    /** Frist vorbei UND die Mail ist mindestens 7 Tage alt. */
    Instant loeschenAb(Shop shop) {
        Instant frist = loeschAb(shop.getVertragEndeAm());
        Instant mailPlus = shop.getLoeschMailAm().plus(Duration.ofDays(MAIL_VORHER_TAGE));
        return mailPlus.isAfter(frist) ? mailPlus : frist;
    }

    private boolean mailSchicken(Shop shop, Instant ende, Instant jetzt) {
        // Das Datum in der Mail: fruehestens 7 Tage ab heute.
        Instant frist = loeschAb(ende);
        Instant woche = jetzt.plus(Duration.ofDays(MAIL_VORHER_TAGE));
        Instant am = woche.isAfter(frist) ? woche : frist;
        boolean ok = mail.sendLoeschHinweisMail(shop, DATUM.format(ende), DATUM.format(am), fristTage,
                dashboardUrl, exportInApp);
        if (!ok) {
            log.warn("[LOESCHUNG] Mail an Laden {} nicht rausgegangen, neuer Versuch beim naechsten Lauf", shop.getId());
            return false;
        }
        shop.setLoeschMailAm(jetzt);
        shops.save(shop);
        log.info("[LOESCHUNG] Mail an Laden {}: Loeschung am {}", shop.getId(), DATUM.format(am));
        return true;
    }

    /**
     * Mit Zeilensperre: alles noch einmal pruefen, dann loeschen. Eine
     * Zahlung, die gerade hereinkommt, wartet auf die Sperre und findet den
     * Laden danach nicht mehr - oder sie war schneller, dann bricht diese
     * Pruefung ab. null = nicht geloescht.
     */
    LadenLoeschung.Ergebnis loescheGeprueft(String shopId, Instant jetzt) {
        if (tx == null) return loescheGeprueftOhneTx(shopId, jetzt);
        return tx.execute(status -> loescheGeprueftOhneTx(shopId, jetzt));
    }

    private LadenLoeschung.Ergebnis loescheGeprueftOhneTx(String shopId, Instant jetzt) {
        Shop shop = shops.ladeMitSperre(shopId).orElse(null);
        if (shop == null) return null;
        shop.vertragEndeAbgleichen();
        String schutz = schutzGrund(shop, jetzt);
        if (schutz != null) {
            log.warn("[LOESCHUNG] Laden {} doch nicht geloescht: {}", shopId, schutz);
            shops.save(shop);
            return null;
        }
        if (shop.getLoeschMailAm() == null || jetzt.isBefore(loeschenAb(shop))) {
            log.warn("[LOESCHUNG] Laden {} doch nicht geloescht: noch nicht faellig", shopId);
            shops.save(shop);
            return null;
        }
        return loeschung.loesche(shop);
    }
}
