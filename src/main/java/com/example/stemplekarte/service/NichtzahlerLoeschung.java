package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopPaymentRepository;
import com.example.stemplekarte.repository.ShopRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Loescht Laeden drei Monate nach der Sperre, wenn sie nach dem Gratis-Monat
 * oder nach einer geplatzten Lastschrift nicht gezahlt haben (Entscheidung
 * des Inhabers vom 10.12.2026). Kein eigener Zeitplan und kein eigener
 * Loeschweg: aufgerufen vom taeglichen Lauf des LadenLoeschService (10:15
 * Uhr), geloescht wird mit LadenLoeschung.
 *
 * <p>Ablauf: 7 Tage vorher eine Mail an den Inhaber. Geloescht wird
 * fruehestens 7 Kalendertage nach dieser Mail. Die Mail gilt nur fuer genau
 * die Sperre, zu der sie rausging (Shop.nichtzahlerMailSperre), und nur
 * MAIL_GUELTIG_TAGE lang. Zahlt der Laden, wird er pausiert oder sonst
 * geschuetzt, verfaellt sie sofort (Shop.loeschWarnungVerfaellt, nicht erst im
 * naechsten Lauf) - spaeter beginnt alles von vorn. Ohne gueltige Mail wird
 * nie geloescht.
 *
 * <p>Schalter NICHTZAHLER_LOESCHUNG_AKTIV (Standard aus). Aus = keine Mail,
 * keine Loeschung, nichts in der Datenbank. Im Log steht dann je Laden, was
 * der Lauf taete und warum (nur die ID, kein Name, keine Adresse) - zum
 * Nachsehen vor dem Einschalten.
 *
 * <p>Nie geloescht (schutzGrund, vor der Mail und vor dem Loeschen jeweils
 * noch einmal mit Zeilensperre geprueft): Demo, LOESCHUNG_GESCHUETZT, Ordner
 * "Intern", Sonderpreis 0 Euro, vom Admin pausiert (active=false), laufendes
 * Abo, bezahlt bis heute oder spaeter, Zahlung nach der Sperre, beantragte
 * Loeschung (macht LoeschAufraeumer) und jede Sperre aus anderem Grund
 * (Kuendigung: LadenLoeschService, Preis geaendert, unbekannt).
 *
 * <p>Wer nach dem Gratis-Monat nie gezahlt hat, hat kein "bezahlt bis" und
 * ist trotzdem faellig: es zaehlt die Sperre, nicht das leere Datum. Zwei
 * Faelle sind nicht eindeutig und werden deshalb nur gezaehlt (ungeklaert):
 * Altlaeden mit vereinbartem Preis und Laeden ohne Gratis-Monat.
 */
@Service
public class NichtzahlerLoeschung {

    private static final Logger log = LoggerFactory.getLogger(NichtzahlerLoeschung.class);

    static final int FRIST_MONATE = 3;
    static final int MAIL_VORHER_TAGE = 7;
    /**
     * Aelter zaehlt die Mail nicht mehr. Sonst wuerde nach langem Stillstand
     * (Schalter aus, Notbremse) auf eine vergessene Mail hin geloescht.
     */
    static final int MAIL_GUELTIG_TAGE = 21;
    /**
     * Vereinbarter Preis (festerPreisCent, setzt nur der Admin), aber kein
     * "bezahlt bis": die Altlaeden zahlen vielleicht bar oder auf anderem Weg,
     * ohne dass es hier steht. Trifft auch einen neuen Laden mit vereinbartem
     * Preis, der nie gezahlt hat - von aussen sehen beide gleich aus.
     */
    static final String ALTLADEN = "vereinbarter Preis ohne Bezahlt-Datum";
    /** Ohne Gratis-Monat angelegt (zweite Anmeldung): faellt nicht unter "nach dem Gratis-Monat". */
    static final String OHNE_GRATIS_MONAT = "hatte keinen Gratis-Monat";
    private static final Set<String> UNGEKLAERT = Set.of(ALTLADEN, OHNE_GRATIS_MONAT);
    private static final DateTimeFormatter DATUM = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    /** Ergebnis eines Laufs. Bei aktiv=false stehen mails und geloescht fuer "waere faellig". */
    public record Bericht(boolean aktiv, int mails, int geloescht, int ungeklaert, boolean angehalten) {}

    private final ShopRepository shops;
    private final ShopPaymentRepository zahlungen;
    private final LadenLoeschung loeschung;
    private final ZahlungService zahlung;
    private final EmailService mail;
    private final BetreiberHinweisService hinweise;
    private final boolean aktiv;
    private final int maxProLauf;
    private final boolean exportInApp;
    private final String preisUrl;

    @Autowired(required = false)
    private TransactionTemplate tx;

    public NichtzahlerLoeschung(ShopRepository shops, ShopPaymentRepository zahlungen, LadenLoeschung loeschung,
                                ZahlungService zahlung, EmailService mail, BetreiberHinweisService hinweise,
                                @Value("${stempelkarte.nichtzahler-loeschung.aktiv:false}") boolean aktiv,
                                @Value("${stempelkarte.nichtzahler-loeschung.max-pro-lauf:3}") int maxProLauf,
                                @Value("${stempelkarte.loeschung.export-in-app:true}") boolean exportInApp,
                                @Value("${FRONTEND_URL:https://stempelkarte-frontend.vercel.app}") String frontendUrl) {
        this.shops = shops;
        this.zahlungen = zahlungen;
        this.loeschung = loeschung;
        this.zahlung = zahlung;
        this.mail = mail;
        this.hinweise = hinweise;
        this.aktiv = aktiv;
        this.maxProLauf = Math.max(maxProLauf, 0);
        this.exportInApp = exportInApp;
        // FRONTEND_URL kann eine Liste sein (CORS); die erste ist die App.
        String erste = frontendUrl.split(",")[0].trim();
        this.preisUrl = (erste.endsWith("/") ? erste.substring(0, erste.length() - 1) : erste) + EmailService.PREIS_PFAD;
        log.info("[NICHTZAHLER] Loeschung {} Monate nach der Sperre: {} (hoechstens {} je Lauf)",
                FRIST_MONATE, aktiv ? "AKTIV" : "Trockenlauf", this.maxProLauf);
    }

    void tx(TransactionTemplate tx) { this.tx = tx; }

    /** festerSchutz: LadenLoeschService.automatikSchutz (Demo, geschuetzt, Intern, offenes Guthaben). */
    public Bericht lauf(Instant jetzt, Function<Shop, String> festerSchutz) {
        LocalDate heute = tag(jetzt);
        List<Shop> mailFaellig = new ArrayList<>();
        List<String> loeschFaellig = new ArrayList<>();
        Set<String> genannt = new HashSet<>();
        List<String> mitGuthaben = new ArrayList<>();
        int ungeklaert = 0;

        // Gelesen ohne Transaktion: nur zur Auswahl. Alles Weitere prueft den
        // Laden noch einmal frisch mit Zeilensperre.
        for (Shop shop : shops.nichtzahlerKandidaten()) {
            Instant sperre = sperreSeit(shop, jetzt);
            String schutz = schutzGrund(shop, jetzt, festerSchutz);
            if (schutz != null) {
                // Waere faellig, aber Kunden haben dort noch Guthaben: nie automatisch.
                if (schutz.startsWith(LadenLoeschService.GUTHABEN) && schutzGrund(shop, jetzt, s -> null) == null
                        && !heute.isBefore(loeschTag(sperre))) {
                    log.warn("[NICHTZAHLER] Laden {} wird nicht geloescht: {}", shop.getId(), schutz);
                    mitGuthaben.add(shop.getId());
                }
                if (UNGEKLAERT.contains(schutz)) {
                    boolean faellig = !heute.isBefore(mailTag(sperre));
                    if (faellig) ungeklaert++;
                    // Im Trockenlauf auch, wer erst spaeter dran waere: der Betreiber will vorher alle sehen.
                    if (faellig || !aktiv) {
                        genannt.add(shop.getId());
                        einordnen(shop, "ungeklaert, wird nicht geloescht", schutz, sperre);
                    }
                }
                // Gezahlt, pausiert, geschuetzt ...: eine alte Mail zaehlt nicht mehr.
                if (aktiv && shop.getNichtzahlerMailAm() != null) vergessen(shop.getId(), jetzt, festerSchutz);
                continue;
            }
            if (heute.isBefore(mailTag(sperre))) continue;
            if (!mailGilt(shop, sperre, heute)) {
                mailFaellig.add(shop);
                if (!aktiv) einordnen(shop, "bekaeme Mail, Loeschung am " + DATUM.format(loeschDatum(sperre, heute)),
                        grund(shop), sperre);
            } else if (!heute.isBefore(loeschenAm(shop, sperre))) {
                loeschFaellig.add(shop.getId());
                if (!aktiv) einordnen(shop, "wuerde geloescht", grund(shop), sperre);
            }
        }
        if (!aktiv) altlaedenNennen(genannt, jetzt, festerSchutz);
        if (aktiv && !mitGuthaben.isEmpty()) {
            hinweise.melden("LOESCHUNG", null, null, "Löschung nicht möglich: Kunden haben noch Guthaben",
                    mitGuthaben.size() + " Laden/Läden wären ohne Zahlung zur Löschung fällig, aber Kunden haben dort "
                            + "noch Guthaben oder nicht abgeholte Gutscheine: " + String.join(", ", mitGuthaben)
                            + ". Automatisch wird so ein Laden nie gelöscht. Bitte mit dem Laden klären.");
        }

        if (ungeklaert > 0) {
            log.info("[NICHTZAHLER] {} Laden/Laeden lange gesperrt, aber nicht eindeutig (vereinbarter Preis ohne "
                    + "\"bezahlt bis\" oder kein Gratis-Monat): werden nicht geloescht", ungeklaert);
        }
        if (!aktiv) {
            if (!mailFaellig.isEmpty() || !loeschFaellig.isEmpty()) {
                log.info("[NICHTZAHLER] Trockenlauf: {} Mail(s) und {} Loeschung(en) waeren faellig",
                        mailFaellig.size(), loeschFaellig.size());
            }
            return new Bericht(false, mailFaellig.size(), loeschFaellig.size(), ungeklaert, false);
        }

        // Hoechstens maxProLauf Mails am Tag, laengste Sperre zuerst. So sind
        // beim ersten Einschalten nicht alle auf einmal dran, und eine Woche
        // spaeter greift die Notbremse nicht nur wegen des Rueckstands.
        mailFaellig.sort(Comparator.comparing(s -> sperreSeit(s, jetzt)));
        int mails = 0;
        for (Shop s : mailFaellig) {
            if (mails >= maxProLauf) break;
            try {
                if (mailSchicken(s.getId(), jetzt, festerSchutz)) mails++;
            } catch (RuntimeException e) {
                log.error("[NICHTZAHLER] Mail an Laden {} fehlgeschlagen: {}", s.getId(), e.getMessage(), e);
            }
        }

        if (loeschFaellig.size() > maxProLauf) {
            // Notbremse: so viele auf einmal ist eher ein Fehler als Alltag.
            log.error("[NICHTZAHLER] ANGEHALTEN: {} Laeden faellig, erlaubt sind {} je Lauf. Nichts geloescht.",
                    loeschFaellig.size(), maxProLauf);
            hinweise.melden("LOESCHUNG", null, null, "Löschung angehalten (ohne Zahlung)",
                    loeschFaellig.size() + " Läden sind " + FRIST_MONATE + " Monate nach der Sperre zur Löschung fällig, "
                            + "erlaubt sind " + maxProLauf + " je Lauf. Es wurde nichts gelöscht. Bitte prüfen "
                            + "(Log [NICHTZAHLER]) und NICHTZAHLER_LOESCHUNG_MAX_PRO_LAUF anpassen, wenn das so stimmt.");
            return new Bericht(true, mails, 0, ungeklaert, true);
        }

        int geloescht = 0;
        for (String id : loeschFaellig) {
            try {
                if (loeschen(id, jetzt, festerSchutz)) geloescht++;
            } catch (RuntimeException e) {
                log.error("[NICHTZAHLER] Laden {} nicht geloescht: {}", id, e.getMessage(), e);
            }
        }
        return new Bericht(true, mails, geloescht, ungeklaert, false);
    }

    // ── Einordnung im Log ───────────────────────────────────────────────

    /** Eine Zeile je Laden, nur mit der ID: kein Name, keine Mail-Adresse. */
    private void einordnen(Shop shop, String was, String grund, Instant sperre) {
        log.info("[NICHTZAHLER] {}Laden {}: {}. Grund: {}, gesperrt seit {}", aktiv ? "" : "Trockenlauf: ",
                shop.getId(), was, grund, sperre == null ? "- (nicht gesperrt)" : DATUM.format(tag(sperre)));
    }

    private static String grund(Shop shop) {
        return TarifPruefung.GRUND_TEST.equals(TarifPruefung.sperrGrund(shop))
                ? "nach dem Gratis-Monat nicht gezahlt" : "Abbuchung geplatzt oder zurueckgeholt";
    }

    /**
     * Altlaeden mit vereinbartem Preis ohne "bezahlt bis", die oben nicht
     * vorkamen, weil sie gar nicht gesperrt oder anders geschuetzt sind. Ohne
     * diese Zeilen suchte der Betreiber sie vor dem Einschalten vergeblich.
     */
    private void altlaedenNennen(Set<String> genannt, Instant jetzt, Function<Shop, String> festerSchutz) {
        for (Shop shop : shops.findByFesterPreisCentGreaterThanAndPaidUntilIsNull(0)) {
            if (genannt.contains(shop.getId())) continue;
            einordnen(shop, "ungeklaert, wird nicht geloescht",
                    ALTLADEN + " (" + schutzGrund(shop, jetzt, festerSchutz) + ")", sperreSeit(shop, jetzt));
        }
    }

    // ── Regeln ──────────────────────────────────────────────────────────

    /**
     * Seit wann der Laden wegen fehlender Zahlung gesperrt ist: Gratis-Monat
     * plus Schonfrist vorbei oder Frist nach einer geplatzten oder
     * zurueckgeholten Lastschrift. Null = nicht (mehr) oder aus anderem Grund
     * gesperrt.
     *
     * <p>War der Laden schon aus anderem Grund gesperrt (gekuendigt) und kam
     * der Ausfall erst danach, zaehlt der Ausfall: sonst waeren die drei Monate
     * vorbei, bevor ueberhaupt Geld fehlte.
     */
    static Instant sperreSeit(Shop shop, Instant jetzt) {
        if (!TarifPruefung.testVorbei(shop, jetzt)) return null;
        String grund = TarifPruefung.sperrGrund(shop);
        boolean zahltNicht = TarifPruefung.GRUND_TEST.equals(grund)
                || TarifPruefung.GRUND_ZAHLUNG.equals(grund) && Shop.SPERRE_AUSFALL.equals(shop.getZahlungSperrGrund());
        if (!zahltNicht) return null;
        Instant sperre = shop.schonfristBis();
        Instant ausfall = shop.sperreWegenAusfall() ? shop.getAusfallSeit() : null;
        return ausfall != null && ausfall.isAfter(sperre) ? ausfall : sperre;
    }

    /** Grund, den Laden NICHT anzuschreiben und NICHT zu loeschen, oder null. Jeder fuer sich reicht. */
    String schutzGrund(Shop shop, Instant jetzt, Function<Shop, String> festerSchutz) {
        String fest = festerSchutz.apply(shop);
        if (fest != null) return fest;
        if (shop.isKostenlos()) return "Sonderpreis 0";
        if (!shop.isActive()) return "vom Admin pausiert";
        if (shop.getLoeschungBeantragtAm() != null) return "Konto loeschen beantragt";
        if (shop.aboInOrdnung()) return "Abo laeuft";
        Instant sperre = sperreSeit(shop, jetzt);
        if (sperre == null) return "nicht wegen fehlender Zahlung gesperrt";
        LocalDate bezahlt = shop.getPaidUntil();
        if (bezahlt != null && !bezahlt.isBefore(tag(jetzt))) return "bezahlt bis " + bezahlt;
        if (bezahlt == null && shop.getFesterPreisCent() != null) return ALTLADEN;
        if (TarifPruefung.GRUND_TEST.equals(TarifPruefung.sperrGrund(shop)) && !shop.hatteGratisMonat()) {
            return OHNE_GRATIS_MONAT;
        }
        if (zahlungen.existsByShopIdAndCreatedAtAfter(shop.getId(), sperre)) return "Zahlung nach der Sperre";
        return null;
    }

    private static LocalDate tag(Instant i) {
        return i.atZone(LadenLoeschService.BERLIN).toLocalDate();
    }

    /**
     * Erster Berliner Tag, an dem die drei Kalendermonate ganz vorbei sind.
     * Gesperrt am 10.12. um 14 Uhr: am 11.3., nicht schon am Morgen des 10.3.
     */
    static LocalDate loeschTag(Instant sperre) {
        ZonedDateTime ende = sperre.atZone(LadenLoeschService.BERLIN).plusMonths(FRIST_MONATE);
        return ende.toLocalTime().equals(LocalTime.MIDNIGHT) ? ende.toLocalDate() : ende.toLocalDate().plusDays(1);
    }

    static LocalDate mailTag(Instant sperre) {
        return loeschTag(sperre).minusDays(MAIL_VORHER_TAGE);
    }

    /** Loeschtag, wenn die Mail heute rausgeht: so steht er in der Mail. */
    private static LocalDate loeschDatum(Instant sperre, LocalDate heute) {
        LocalDate woche = heute.plusDays(MAIL_VORHER_TAGE);
        return woche.isAfter(loeschTag(sperre)) ? woche : loeschTag(sperre);
    }

    private static boolean mailGilt(Shop shop, Instant sperre, LocalDate heute) {
        return shop.getNichtzahlerMailAm() != null
                && Objects.equals(sperre, shop.getNichtzahlerMailSperre())
                && !tag(shop.getNichtzahlerMailAm()).plusDays(MAIL_GUELTIG_TAGE).isBefore(heute);
    }

    /** Frist vorbei UND die Mail ist mindestens 7 Tage alt. Dieser Tag steht auch in der Mail. */
    private static LocalDate loeschenAm(Shop shop, Instant sperre) {
        LocalDate frist = loeschTag(sperre);
        LocalDate nachMail = tag(shop.getNichtzahlerMailAm()).plusDays(MAIL_VORHER_TAGE);
        return nachMail.isAfter(frist) ? nachMail : frist;
    }

    // ── Mail ────────────────────────────────────────────────────────────

    /**
     * Erst frisch mit Zeilensperre pruefen, dann ausserhalb der Transaktion
     * senden (die Sperre haengt nicht am Mailserver), danach den Vermerk -
     * wieder frisch und nur, wenn noch dieselbe Sperre gilt.
     */
    private boolean mailSchicken(String id, Instant jetzt, Function<Shop, String> festerSchutz) {
        LocalDate heute = tag(jetzt);
        Shop shop = mitTx(() -> shops.ladeMitSperre(id)
                .filter(s -> schutzGrund(s, jetzt, festerSchutz) == null)
                .filter(s -> !heute.isBefore(mailTag(sperreSeit(s, jetzt))))
                .filter(s -> !mailGilt(s, sperreSeit(s, jetzt), heute))
                .orElse(null));
        if (shop == null) return false;

        Instant sperre = sperreSeit(shop, jetzt);
        LocalDate am = loeschDatum(sperre, heute);
        if (!mail.sendNichtzahlerMail(shop, DATUM.format(tag(sperre)), DATUM.format(am), preisUrl, exportInApp)) {
            log.warn("[NICHTZAHLER] Mail an Laden {} nicht rausgegangen, neuer Versuch beim naechsten Lauf", id);
            return false;
        }
        boolean vermerkt = Boolean.TRUE.equals(mitTx(() -> {
            Shop s = shops.ladeMitSperre(id).orElse(null);
            if (s == null || !sperre.equals(sperreSeit(s, jetzt))) return false;
            s.setNichtzahlerMail(jetzt, sperre);
            shops.save(s);
            return true;
        }));
        if (!vermerkt) {
            // Waehrend des Versands gezahlt: kein Vermerk, also auch keine Loeschung auf diese Mail hin.
            log.warn("[NICHTZAHLER] Mail an Laden {} ging raus, Stand hat sich inzwischen geaendert - kein Vermerk", id);
            return false;
        }
        log.info("[NICHTZAHLER] Mail an Laden {}: Loeschung am {}", id, am);
        return true;
    }

    private void vergessen(String id, Instant jetzt, Function<Shop, String> festerSchutz) {
        try {
            mitTx(() -> {
                shops.ladeMitSperre(id).filter(s -> schutzGrund(s, jetzt, festerSchutz) != null).ifPresent(s -> {
                    s.setNichtzahlerMail(null, null);
                    shops.save(s);
                });
                return null;
            });
            log.info("[NICHTZAHLER] Laden {}: nicht mehr faellig, die Mail zaehlt nicht mehr", id);
        } catch (RuntimeException e) {
            log.error("[NICHTZAHLER] Mail-Vermerk von Laden {} nicht entfernt: {}", id, e.getMessage(), e);
        }
    }

    // ── Loeschen ────────────────────────────────────────────────────────

    private boolean loeschen(String id, Instant jetzt, Function<Shop, String> festerSchutz) {
        Shop vorher = mitTx(() -> faellig(id, jetzt, festerSchutz));
        if (vorher == null) return false;
        // Ein Abo mit offener Rechnung (past_due, unpaid) laeuft bei Stripe
        // weiter. Erst beenden, sonst bucht Stripe bei jemandem ab, dessen
        // Laden es nicht mehr gibt (wie LoeschAufraeumer).
        if (vorher.hatLaufendesAbo() && !zahlung.aboSofortKuendigen(vorher)) {
            log.error("[NICHTZAHLER] Laden {} NICHT geloescht: Abo {} liess sich nicht beenden",
                    id, vorher.getStripeSubscriptionId());
            hinweise.melden("LOESCHUNG", id, null, "Löschung verschoben, Abo läuft noch",
                    "Laden " + id + " sollte heute gelöscht werden (" + FRIST_MONATE + " Monate ohne Zahlung gesperrt), sein Abo "
                            + "ließ sich bei Stripe aber nicht beenden. Bitte in Stripe von Hand kündigen. "
                            + "Der nächste Versuch ist morgen.");
            return false;
        }
        LadenLoeschung.Ergebnis e = mitTx(() -> {
            Shop shop = faellig(id, jetzt, festerSchutz);
            return shop == null ? null : loeschung.loesche(shop);
        });
        if (e == null) return false;
        int bilder = loeschung.bilderLoeschen(e);
        // Ohne Ladennamen und Mail-Adresse: nur die ID und Zahlen.
        hinweise.melden("LOESCHUNG", id, null, "Laden-Daten gelöscht",
                "Laden " + id + " wurde " + FRIST_MONATE + " Monate nach der Sperre wegen fehlender Zahlung gelöscht: "
                        + e.karten() + " Karten, " + e.kundenkarten() + " Kundenkarten, "
                        + e.kunden() + " Kunden ohne weitere Karten, " + e.scans() + " Scans, "
                        + bilder + " von " + e.bilder().size() + " Bildern bei Cloudinary. "
                        + "Zahlungen bleiben gespeichert (Aufbewahrungspflicht).");
        return true;
    }

    /**
     * Laden frisch mit Zeilensperre, wenn er JETZT wirklich zu loeschen ist,
     * sonst null. Eine Zahlung, die gerade hereinkommt, war entweder schneller
     * (dann null) oder wartet auf die Sperre.
     */
    private Shop faellig(String id, Instant jetzt, Function<Shop, String> festerSchutz) {
        Shop shop = shops.ladeMitSperre(id).orElse(null);
        if (shop == null) return null;
        String schutz = schutzGrund(shop, jetzt, festerSchutz);
        Instant sperre = sperreSeit(shop, jetzt);
        LocalDate heute = tag(jetzt);
        if (schutz != null || !mailGilt(shop, sperre, heute) || heute.isBefore(loeschenAm(shop, sperre))) {
            log.warn("[NICHTZAHLER] Laden {} doch nicht geloescht: {}", id, schutz != null ? schutz : "noch nicht faellig");
            return null;
        }
        return shop;
    }

    private <T> T mitTx(Supplier<T> fn) {
        return tx == null ? fn.get() : tx.execute(status -> fn.get());
    }
}
