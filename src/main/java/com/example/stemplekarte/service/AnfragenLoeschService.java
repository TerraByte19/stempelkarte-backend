package com.example.stemplekarte.service;

import com.example.stemplekarte.repository.KontaktanfrageRepository;
import com.example.stemplekarte.repository.TerminanfrageRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Loescht Kontakt- und Terminanfragen von der Website nach zwoelf Monaten.
 * So steht es in der Datenschutzerklaerung ("spaetestens nach zwoelf
 * Monaten"), bisher tat es aber niemand. Einrichtungs-Anfragen liegen mit in
 * kontaktanfrage.
 *
 * <p>Gezaehlt wird ab dem Eingang, erledigt oder nicht. Den ersten Teil der
 * Zusage ("sobald sie erledigt sind") macht dieser Dienst NICHT: es gibt
 * kein Datum, wann etwas erledigt wurde, und im Admin-Panel laesst sich eine
 * erledigte Anfrage wieder oeffnen. Dort loescht der Betreiber von Hand.
 *
 * <p>Schalter ANFRAGEN_LOESCHUNG_AKTIV (Standard aus). Aus = Trockenlauf: nur
 * die Anzahl im Log. Mehr faellige Anfragen als
 * ANFRAGEN_LOESCHUNG_MAX_PRO_LAUF: gar nichts loeschen, Betreiber warnen
 * (Notbremse wie LadenLoeschService). Im Log und im Hinweis stehen nur
 * Zahlen, nie Namen oder Adressen.
 */
@Service
public class AnfragenLoeschService {

    private static final Logger log = LoggerFactory.getLogger(AnfragenLoeschService.class);
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    static final int FRIST_MONATE = 12;

    private final KontaktanfrageRepository kontakt;
    private final TerminanfrageRepository termine;
    private final BetreiberHinweisService hinweise;
    private final boolean aktiv;
    private final int maxProLauf;

    public AnfragenLoeschService(KontaktanfrageRepository kontakt, TerminanfrageRepository termine,
                                 BetreiberHinweisService hinweise,
                                 @Value("${stempelkarte.anfragen-loeschung.aktiv:false}") boolean aktiv,
                                 @Value("${stempelkarte.anfragen-loeschung.max-pro-lauf:20}") int maxProLauf) {
        this.kontakt = kontakt;
        this.termine = termine;
        this.hinweise = hinweise;
        this.aktiv = aktiv;
        this.maxProLauf = Math.max(maxProLauf, 0);
        log.info("[ANFRAGEN] Loeschung nach {} Monaten: {} (hoechstens {} je Lauf)",
                FRIST_MONATE, aktiv ? "AKTIV" : "Trockenlauf", this.maxProLauf);
    }

    /** Taeglich 3:50 Uhr Berlin, nach den anderen naechtlichen Aufgaben (3:30, 3:40, 3:45). */
    @Scheduled(cron = "0 50 3 * * *", zone = "Europe/Berlin")
    public void lauf() {
        try {
            lauf(Instant.now());
        } catch (Exception e) {
            log.error("[ANFRAGEN] Lauf abgebrochen: {}", e.toString(), e);
        }
    }

    /** Fuer Tests mit fester Zeit. Rueckgabe: Zahl der geloeschten Anfragen. */
    int lauf(Instant jetzt) {
        Instant grenze = grenze(jetzt);
        LocalDate heute = jetzt.atZone(BERLIN).toLocalDate();
        long kontaktFaellig = kontakt.zaehleEingegangenVor(grenze);
        long termineFaellig = termine.zaehleEingegangenVor(grenze, heute);
        long faellig = kontaktFaellig + termineFaellig;
        if (faellig == 0) return 0;

        if (!aktiv) {
            log.info("[ANFRAGEN] Trockenlauf: wuerde {} Kontaktanfrage(n) und {} Terminanfrage(n) loeschen",
                    kontaktFaellig, termineFaellig);
            return 0;
        }
        if (faellig > maxProLauf) {
            // Notbremse: so viele auf einmal ist eher ein Fehler als Alltag.
            log.error("[ANFRAGEN] ANGEHALTEN: {} Anfragen faellig, erlaubt sind {} je Lauf. Nichts geloescht.",
                    faellig, maxProLauf);
            hinweise.melden("LOESCHUNG", null, null, "Löschung angehalten (Anfragen)",
                    faellig + " Kontakt- und Terminanfragen sind älter als " + FRIST_MONATE + " Monate, erlaubt sind "
                            + maxProLauf + " je Lauf. Es wurde nichts gelöscht. Bitte prüfen (Log [ANFRAGEN]) und "
                            + "ANFRAGEN_LOESCHUNG_MAX_PRO_LAUF anpassen, wenn das so stimmt.");
            return 0;
        }

        int kontaktWeg = kontakt.loescheEingegangenVor(grenze);
        int termineWeg = termine.loescheEingegangenVor(grenze, heute);
        log.info("[ANFRAGEN] {} Kontaktanfrage(n) und {} Terminanfrage(n) nach {} Monaten geloescht",
                kontaktWeg, termineWeg, FRIST_MONATE);
        return kontaktWeg + termineWeg;
    }

    /**
     * Alles, was vor diesem Zeitpunkt eingegangen ist, ist faellig. Gerechnet
     * in ganzen Berliner Tagen: am Morgen des Jahrestags ist der ganze
     * Eingangstag dran. Auf die Minute gerechnet bliebe eine Anfrage vom
     * Nachmittag bis zum Lauf am naechsten Morgen liegen, also laenger als
     * die zugesagten zwoelf Monate.
     */
    static Instant grenze(Instant jetzt) {
        return grenze(jetzt, FRIST_MONATE);
    }

    /** Dieselbe Rechnung fuer eine andere Frist (ScannerMessungLoeschService: sechs Monate). */
    static Instant grenze(Instant jetzt, int monate) {
        LocalDate heute = jetzt.atZone(BERLIN).toLocalDate();
        LocalDate ersterBleibt = heute.minusMonths(monate).plusDays(1);
        // Eingang am 29.2.: die zwoelf Monate enden schon am 28.2., nicht erst am 1.3.
        if (!ersterBleibt.plusMonths(monate).isAfter(heute)) ersterBleibt = ersterBleibt.plusDays(1);
        return ersterBleibt.atStartOfDay(BERLIN).toInstant();
    }
}
