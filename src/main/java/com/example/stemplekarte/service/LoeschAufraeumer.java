package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Konto loeschen, Teil 2: jede Nacht die Laeden endgueltig loeschen, deren
 * Antrag Shop.LOESCH_FRIST_TAGE her ist. Nachts, weil dann niemand scannt.
 * Jeder Laden einzeln: ein Fehler (Fremdschluessel, den LadenLoeschung noch
 * nicht kennt) bleibt im Log und haelt die anderen nicht auf.
 *
 * Laeuft das Stripe-Abo noch (die Kuendigung beim Antrag schlug fehl), wird
 * vorher noch einmal gekuendigt. Klappt das wieder nicht, bleibt der Laden
 * bis zur naechsten Nacht: ohne Laden kaeme jede weitere Abbuchung bei
 * niemandem mehr an, die Stripe-Meldungen faenden keinen Laden und
 * verschwaenden still.
 *
 * Sicherungen wie beim Loeschen nach Vertragsende (LadenLoeschService):
 * LOESCHUNG_AKTIV aus = Trockenlauf, nur loggen (kein Loeschen, kein
 * Stripe, keine Mail). Demo-Laden, LOESCHUNG_GESCHUETZT und Ordner "Intern"
 * nie, ebenso kein Laden, bei dem Kunden noch Guthaben haben (den loescht
 * nur der Betreiber) - vor der Auswahl und noch einmal mit Zeilensperre. Mehr loeschbare
 * Laeden als LOESCHUNG_MAX_PRO_LAUF in einer Nacht: gar nichts loeschen,
 * Betreiber warnen (Notbremse).
 *
 * Betreiber-Hinweise wie main ueber BetreiberHinweisService (Admin-Panel,
 * Mail nur mit BETREIBER_MAIL): je Lauf hoechstens einer, mit Anzahl -
 * Trockenlauf, Notbremse und uebersprungene geschuetzte Laeden zusammen.
 * Der Dienst entdoppelt nicht; solange etwas offen ist, kommt also jede
 * Nacht einer.
 */
@Service
public class LoeschAufraeumer {

    private static final Logger log = LoggerFactory.getLogger(LoeschAufraeumer.class);

    private final ShopRepository shops;
    private final LadenLoeschung loeschung;
    private final ZahlungService zahlung;
    private final EmailService mail;
    private final LadenLoeschService sicherung;
    private final BetreiberHinweisService hinweise;
    private final String betreiberMail;

    public LoeschAufraeumer(ShopRepository shops, LadenLoeschung loeschung, ZahlungService zahlung,
                            EmailService mail, LadenLoeschService sicherung, BetreiberHinweisService hinweise,
                            @Value("${stempelkarte.stripe.betreiber-mail:}") String betreiberMail) {
        this.shops = shops;
        this.loeschung = loeschung;
        this.zahlung = zahlung;
        this.mail = mail;
        this.sicherung = sicherung;
        this.hinweise = hinweise;
        this.betreiberMail = betreiberMail == null ? "" : betreiberMail.strip();
    }

    @Scheduled(cron = "0 30 3 * * *", zone = "Europe/Berlin")
    public void lauf() {
        try {
            lauf(Instant.now());
        } catch (Exception e) {
            log.error("Loesch-Aufraeumer fehlgeschlagen: {}", e.toString(), e);
        }
    }

    /** Fuer Tests mit fester Zeit. Rueckgabe: Zahl der geloeschten Laeden. */
    int lauf(Instant jetzt) {
        Instant grenze = jetzt.minus(Duration.ofDays(Shop.LOESCH_FRIST_TAGE));
        List<Shop> faellig = new ArrayList<>();
        // Geschuetzte Laeden mit offenem Antrag: "ID (Grund)" fuer den Hinweis.
        List<String> geschuetzt = new ArrayList<>();
        for (Shop shop : shops.findByLoeschungBeantragtAmBefore(grenze)) {
            String schutz = sicherung.automatikSchutz(shop);
            if (schutz != null) {
                log.warn("[LOESCHUNG] Konto loeschen: Laden {} uebersprungen: {}", shop.getId(), schutz);
                geschuetzt.add(shop.getId() + " (" + schutz + ")");
                continue;
            }
            faellig.add(shop);
        }

        if (!faellig.isEmpty() && !sicherung.isAktiv()) {
            // Wie LadenLoeschService: nur loggen, was geloescht wuerde.
            for (Shop shop : faellig) {
                log.info("[LOESCHUNG] Trockenlauf: wuerde Laden {} loeschen (Konto loeschen, Antrag {}), "
                                + "{} Kundenkarten{}", shop.getId(), shop.getLoeschungBeantragtAm(),
                        loeschung.kundenkarten(shop), shop.hatLaufendesAbo() ? ", Abo laeuft noch" : "");
            }
            log.info("[LOESCHUNG] Trockenlauf Konto loeschen fertig: {} Loeschung(en) waeren faellig", faellig.size());
            melden("Konto löschen: Trockenlauf",
                    faellig.size() + " Konto-Löschung(en) überfällig, LOESCHUNG_AKTIV ist aus. Es wurde nichts "
                            + "gelöscht, die Läden bleiben gesperrt. Bitte prüfen (Log [LOESCHUNG]) und "
                            + "LOESCHUNG_AKTIV einschalten, wenn gelöscht werden soll.", geschuetzt);
            return 0;
        }

        int max = sicherung.getMaxProLauf();
        if (faellig.size() > max) {
            // Notbremse wie LadenLoeschService: so viele auf einmal ist eher ein Fehler als Alltag.
            log.error("[LOESCHUNG] Konto loeschen ANGEHALTEN: {} Laeden faellig, erlaubt sind {} je Lauf. "
                    + "Nichts geloescht.", faellig.size(), max);
            melden("Löschung angehalten (Konto löschen)",
                    faellig.size() + " Läden mit dem Antrag \"Konto löschen\" sind zur Löschung fällig, erlaubt "
                            + "sind " + max + " je Lauf. Es wurde nichts gelöscht. Bitte prüfen (Log [LOESCHUNG]) "
                            + "und LOESCHUNG_MAX_PRO_LAUF anpassen, wenn das so stimmt.", geschuetzt);
            return 0;
        }
        if (!geschuetzt.isEmpty()) {
            melden("Konto löschen: geschützte Läden übersprungen",
                    "Diese Läden haben \"Konto löschen\" beantragt, werden aber nie automatisch gelöscht.",
                    geschuetzt);
        }

        int geloescht = 0;
        for (Shop shop : faellig) {
            String id = shop.getId();
            try {
                if (!aboIstBeendet(shop)) continue;
                // Erneut pruefen in der Loesch-Transaktion: ein Zuruecknehmen
                // oder ein Verschieben nach "Intern" waehrend des Laufs soll
                // den Laden retten.
                LadenLoeschung.Ergebnis e = loeschung.loeschenWennFaellig(id, grenze, sicherung::automatikSchutz);
                if (e != null) {
                    geloescht++;
                    // Bilder erst nach dem Commit (rollt der zurueck, bleiben sie).
                    loeschung.bilderLoeschen(e);
                }
            } catch (Exception e) {
                log.error("Laden {} nicht geloescht: {}", id, e.toString(), e);
            }
        }
        if (geloescht > 0) log.info("Loesch-Aufraeumer: {} Laden/Laeden endgueltig geloescht", geloescht);
        return geloescht;
    }

    /** Ein Hinweis je Lauf, ohne Ladennamen und Mail-Adressen: nur IDs und Zahlen. */
    private void melden(String betreff, String text, List<String> geschuetzt) {
        String rest = geschuetzt.isEmpty() ? ""
                : " " + geschuetzt.size() + " geschützte(r) Laden/Läden mit offenem Antrag übersprungen "
                        + "(Demo, LOESCHUNG_GESCHUETZT, Ordner Intern, offenes Guthaben der Kunden): " + String.join(", ", geschuetzt) + ".";
        hinweise.melden("LOESCHUNG", null, null, betreff, text + rest);
    }

    /**
     * true = kein Abo laeuft mehr, loeschen darf sein. Dieselbe Kuendigung wie
     * KontoLoeschung. Eine Ausnahme zaehlt wie ein Nein: dann erst recht
     * nicht loeschen, sondern dem Betreiber schreiben.
     */
    private boolean aboIstBeendet(Shop shop) {
        if (!shop.hatLaufendesAbo()) return true;
        String abo = shop.getStripeSubscriptionId();
        boolean gekuendigt;
        try {
            gekuendigt = zahlung.aboSofortKuendigen(shop);
        } catch (Exception e) {
            log.error("Abo {} von Laden {} nicht gekuendigt: {}", abo, shop.getId(), e.toString(), e);
            gekuendigt = false;
        }
        if (gekuendigt) {
            log.info("Abo {} von Laden {} vor dem Loeschen nachtraeglich gekuendigt", abo, shop.getId());
            return true;
        }
        log.error("Laden {} NICHT geloescht: Abo {} laeuft noch und liess sich wieder nicht kuendigen. "
                + "Naechster Versuch in der naechsten Nacht.", shop.getId(), abo);
        mail.sendBetreiberHinweis(betreiberMail, "Löschung verschoben, Abo läuft noch: " + LadenNameMail.fuer(shop),
                "Laden " + LadenNameMail.fuer(shop) + " (" + shop.getId() + ", " + shop.getEmail() + ") sollte heute "
                        + "endgültig gelöscht werden. ACHTUNG: Abo " + abo + " läuft bei Stripe noch und "
                        + "konnte wieder nicht gekündigt werden. Bitte in Stripe von Hand kündigen. "
                        + "Der Laden bleibt bis dahin stehen, die nächtliche Aufgabe versucht es jede Nacht neu.");
        return false;
    }
}
