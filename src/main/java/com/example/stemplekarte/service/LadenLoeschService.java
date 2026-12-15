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
 *
 * <p>Derselbe Lauf kuemmert sich danach um Laeden, die seit drei Monaten
 * wegen fehlender Zahlung gesperrt sind (NichtzahlerLoeschung, eigener
 * Schalter, unabhaengig von LOESCHUNG_AKTIV).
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
    private final String preisUrl;

    @Autowired(required = false)
    private TransactionTemplate tx;

    public LadenLoeschService(ShopRepository shops, ShopPaymentRepository zahlungen, LadenLoeschung loeschung,
                              EmailService mail, BetreiberHinweisService hinweise,
                              @Value("${stempelkarte.loeschung.aktiv:false}") boolean aktiv,
                              @Value("${stempelkarte.loeschung.frist-tage:30}") int fristTage,
                              @Value("${stempelkarte.loeschung.max-pro-lauf:3}") int maxProLauf,
                              @Value("${stempelkarte.loeschung.geschuetzt:}") String geschuetzt,
                              @Value("${stempelkarte.loeschung.export-in-app:true}") boolean exportInApp,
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
        String basis = erste.endsWith("/") ? erste.substring(0, erste.length() - 1) : erste;
        this.dashboardUrl = basis + "/dashboard";
        this.preisUrl = basis + EmailService.PREIS_PFAD;
        log.info("[LOESCHUNG] {} (Frist {} Tage, hoechstens {} je Lauf, {} geschuetzt)",
                aktiv ? "AKTIV" : "Trockenlauf", this.fristTage, this.maxProLauf, this.geschuetzt.size());
    }

    // Optional, damit Tests den Dienst von Hand bauen koennen.
    @Autowired(required = false)
    private NichtzahlerLoeschung nichtzahler;

    void tx(TransactionTemplate tx) { this.tx = tx; }
    void nichtzahler(NichtzahlerLoeschung n) { this.nichtzahler = n; }

    @Autowired(required = false)
    private GuthabenService guthaben;

    void guthaben(GuthabenService g) { this.guthaben = g; }

    public boolean isAktiv() { return aktiv; }
    public int getFristTage() { return fristTage; }
    public int getMaxProLauf() { return maxProLauf; }

    /** Taeglich 10:15 Uhr Berlin - tagsueber, damit die Mail nicht nachts kommt. */
    @Scheduled(cron = "0 15 10 * * *", zone = "Europe/Berlin")
    public void lauf() {
        try {
            lauf(Instant.now());
        } catch (Exception e) {
            log.error("[LOESCHUNG] Lauf abgebrochen: {}", e.getMessage(), e);
        }
        if (nichtzahler == null) return;
        try {
            nichtzahler.lauf(Instant.now(), this::automatikSchutz);
        } catch (Exception e) {
            log.error("[NICHTZAHLER] Lauf abgebrochen: {}", e.getMessage(), e);
        }
    }

    public Bericht lauf(Instant jetzt) {
        List<String> mails = new ArrayList<>();
        List<String> geloescht = new ArrayList<>();
        List<String> wuerdeMail = new ArrayList<>();
        List<String> wuerdeLoeschen = new ArrayList<>();
        List<String> faellig = new ArrayList<>();
        List<String> mitGuthaben = new ArrayList<>();

        for (Shop gelesen : shops.findByStripeStatusIn(Shop.ABO_ENDE)) {
            // Gelesen ohne Transaktion: nur zur Auswahl. Geschrieben wird nie
            // dieser Stand, sondern gezielt oder frisch mit Zeilensperre -
            // sonst ueberschriebe er eine Meldung von Stripe, die inzwischen kam.
            Shop shop = gelesen;
            if (!java.util.Objects.equals(shop.vertragEndeAusStand(), shop.getVertragEndeAm())) {
                // Laeden von vor dem Feld. Im Trockenlauf nur im Speicher.
                if (aktiv) {
                    shop = gesperrt(shop.getId(), s -> {
                        if (s.vertragEndeAbgleichen()) shops.save(s);
                        return s;
                    });
                    if (shop == null) continue;
                } else {
                    shop.vertragEndeAbgleichen();
                }
            }
            Instant ende = shop.getVertragEndeAm();
            if (ende == null) continue;
            String schutz = schutzGrund(shop, jetzt);
            if (schutz != null) {
                log.info("[LOESCHUNG] Laden {} uebersprungen: {}", shop.getId(), schutz);
                // schutzGrund nennt das Guthaben zuletzt: sonst waere der Laden faellig.
                if (schutz.startsWith(GUTHABEN) && !jetzt.isBefore(loeschAb(ende))) mitGuthaben.add(shop.getId());
                continue;
            }
            Instant loeschAb = loeschAb(ende);
            Instant mailAb = loeschAb.minus(Duration.ofDays(MAIL_VORHER_TAGE));
            if (jetzt.isBefore(mailAb)) continue;

            if (!aktiv) {
                // Ohne Mail wird nie geloescht: solche Laeden stehen nur unter "wuerde Mail".
                if (shop.getLoeschMailAm() == null) {
                    wuerdeMail.add(shop.getId());
                    log.info("[LOESCHUNG] Trockenlauf: Mail an Laden {} wuerde rausgehen, {} Kundenkarten "
                                    + "(Vertragsende {}, Loeschung fruehestens 7 Tage nach der Mail, ab {})",
                            shop.getId(), loeschung.kundenkarten(shop), DATUM.format(ende), DATUM.format(loeschAb));
                } else if (!jetzt.isBefore(loeschenAb(shop))) {
                    wuerdeLoeschen.add(shop.getId());
                    log.info("[LOESCHUNG] Trockenlauf: wuerde Laden {} loeschen, {} Kundenkarten (Vertragsende {})",
                            shop.getId(), loeschung.kundenkarten(shop), DATUM.format(ende));
                }
                continue;
            }

            if (shop.getLoeschMailAm() == null) {
                if (mailSchicken(shop.getId(), jetzt)) mails.add(shop.getId());
                continue;
            }
            if (!jetzt.isBefore(loeschenAb(shop))) faellig.add(shop.getId());
        }

        guthabenMelden(mitGuthaben, aktiv);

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
        String fest = festerSchutz(shop);
        if (fest != null) return fest;
        if (shop.hatLaufendesAbo()) return "Abo laeuft";
        if (shop.getStripeStatus() == null || !Shop.ABO_ENDE.contains(shop.getStripeStatus())) return "Abo nicht beendet";
        if (shop.getTestBis() != null) return "Gratismonat (Testphase gesetzt)";
        if (shop.sperreWegenAusfall()) return "Sperre wegen Ausfall, kein Vertragsende";
        if (shop.isKostenlos()) return "Sonderpreis 0";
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
        // Zuletzt: so heisst "offenes Guthaben" immer "sonst waere er dran".
        return guthabenSchutz(shop);
    }

    /** Anfang des Grundes, wenn Kunden bei diesem Laden noch Guthaben haben. */
    static final String GUTHABEN = "offenes Guthaben";

    private String guthabenSchutz(Shop shop) {
        if (guthaben == null) return null;
        long offen = guthaben.offenCents(shop.getId());
        return offen > 0 ? GUTHABEN + " " + Geld.text(offen) : null;
    }

    /**
     * Fuer alle automatischen Loeschdienste (Nichtzahler, LoeschAufraeumer):
     * die festen Sicherungen, und nie ein Laden, bei dem Kunden noch Guthaben
     * haben. Das loescht nur der Betreiber von Hand, mit bestaetigtem Betrag.
     */
    public String automatikSchutz(Shop shop) {
        String fest = festerSchutz(shop);
        return fest != null ? fest : guthabenSchutz(shop);
    }

    /** Ein Hinweis je Lauf, nur IDs. Im Trockenlauf steht es im Log (oben). */
    private void guthabenMelden(List<String> ids, boolean aktiv) {
        if (ids.isEmpty() || !aktiv) return;
        hinweise.melden("LOESCHUNG", null, null, "Löschung nicht möglich: Kunden haben noch Guthaben",
                ids.size() + " Laden/Läden wären nach Vertragsende zur Löschung fällig, aber Kunden haben dort noch "
                        + "Guthaben oder nicht abgeholte Gutscheine: " + String.join(", ", ids)
                        + ". Automatisch wird so ein Laden nie gelöscht. Bitte mit dem Laden klären.");
    }

    /**
     * Die festen Sicherungen: Demo-Laden, LOESCHUNG_GESCHUETZT, Ordner
     * "Intern". Gelten fuer jedes automatische Loeschen, auch fuer "Konto
     * loeschen" (KontoController lehnt den Antrag ab, LoeschAufraeumer
     * loescht nie). Grund oder null.
     */
    public String festerSchutz(Shop shop) {
        if (shop.isDemo()) return "Demo-Laden";
        if (geschuetzt.contains(shop.getId())) return "geschuetzt (LOESCHUNG_GESCHUETZT)";
        if (shop.getAdminOrdner() != null && ORDNER_INTERN.equals(shop.getAdminOrdner().strip().toLowerCase(Locale.ROOT))) {
            return "Ordner Intern";
        }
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

    /**
     * Mail vor der Loeschung. Erst frisch mit Zeilensperre pruefen (zahlt der
     * Laden inzwischen wieder, geht keine Mail raus), dann ausserhalb der
     * Transaktion senden (die Sperre haengt nicht am Mailserver), danach nur
     * den Vermerk setzen - gezielt und nur, wenn das Vertragsende noch
     * dasselbe ist. Ein ganzer Laden wird hier nie gespeichert.
     */
    private boolean mailSchicken(String shopId, Instant jetzt) {
        Shop shop = gesperrt(shopId, s -> {
            if (s.vertragEndeAbgleichen()) shops.save(s);
            if (s.getVertragEndeAm() == null || s.getLoeschMailAm() != null) return null;
            String schutz = schutzGrund(s, jetzt);
            if (schutz != null) {
                log.info("[LOESCHUNG] Laden {}: keine Mail, {}", shopId, schutz);
                return null;
            }
            if (jetzt.isBefore(loeschAb(s.getVertragEndeAm()).minus(Duration.ofDays(MAIL_VORHER_TAGE)))) return null;
            return s;
        });
        if (shop == null) return false;
        Instant ende = shop.getVertragEndeAm();
        // Das Datum in der Mail: fruehestens 7 Tage ab heute.
        Instant frist = loeschAb(ende);
        Instant woche = jetzt.plus(Duration.ofDays(MAIL_VORHER_TAGE));
        Instant am = woche.isAfter(frist) ? woche : frist;
        boolean ok = mail.sendLoeschHinweisMail(shop, DATUM.format(ende), DATUM.format(am), fristTage,
                dashboardUrl, preisUrl, exportInApp);
        if (!ok) {
            log.warn("[LOESCHUNG] Mail an Laden {} nicht rausgegangen, neuer Versuch beim naechsten Lauf", shopId);
            return false;
        }
        if (shops.loeschMailVermerken(shopId, ende, jetzt) != 1) {
            // Waehrend des Versands hat sich der Stand geaendert (etwa neues
            // Abo): kein Vermerk, also auch keine Loeschung auf diese Mail hin.
            log.warn("[LOESCHUNG] Mail an Laden {} ging raus, Stand hat sich inzwischen geaendert - kein Vermerk",
                    shopId);
            return false;
        }
        log.info("[LOESCHUNG] Mail an Laden {}: Loeschung am {}", shopId, DATUM.format(am));
        return true;
    }

    /** Laden frisch mit Zeilensperre laden und fn in einer Transaktion ausfuehren. Null = Laden weg. */
    private Shop gesperrt(String shopId, java.util.function.UnaryOperator<Shop> fn) {
        if (tx == null) return shops.ladeMitSperre(shopId).map(fn).orElse(null);
        return tx.execute(status -> shops.ladeMitSperre(shopId).map(fn).orElse(null));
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
