package com.example.stemplekarte.service;

import com.example.stemplekarte.model.ApiKey;
import com.example.stemplekarte.model.AutoNachricht;
import com.example.stemplekarte.model.Automation;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CardType;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.FilialZugang;
import com.example.stemplekarte.model.Kampagne;
import com.example.stemplekarte.model.NfcTag;
import com.example.stemplekarte.model.Reward;
import com.example.stemplekarte.model.SentNewsletter;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopOrt;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.model.Stimme;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;
import org.hibernate.jpa.HibernateHints;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.BufferedWriter;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * "Alle Daten herunterladen": alles, was dem Laden gehoert, als ZIP mit
 * CSV- und JSON-Dateien und einer LIESMICH.txt. Grundlage ist der EU Data
 * Act (Anbieterwechsel, Art. 25: Eingabe- und Ausgabedaten samt Metadaten)
 * und der AVV (Daten in einem gaengigen Format). Der CSV-Export der
 * Kundenliste (KundenExportService) bleibt daneben fuer Excel.
 *
 * <p>Wie beim CSV-Export: keine Testphasen- oder Zahlungssperre, auch nicht
 * nach "Konto loeschen" - bis zur endgueltigen Loeschung kommt der Laden an
 * seine Daten. Nur der Inhaber (ROLE_SHOP, siehe DatenExportController).
 *
 * <p>Mandantentrennung: jede Abfrage filtert auf die Laden-ID, auch die, die
 * ueber eine andere Tabelle gehen (Kundenkarten ueber die Karte, Empfaenger
 * ueber die Kampagne, Praemien ueber die Karte). Ein Kunde mit Karten in
 * zwei Laeden erscheint nur mit der Karte dieses Ladens.
 *
 * <p>Was NICHT hinein darf: Passwort-Hashes, Token (Scanner-Geraete, Kunden-
 * und NFC-Token, Bestaetigungs- und Loesch-Token), API-Schluessel und ihr
 * Hash, das Webhook-Geheimnis, Stripe-Kennungen und Notizen des Betreibers.
 * Deshalb wird jede Spalte einzeln ausgesucht (Liste statt "alles ausser").
 * Kommt ein neues Feld dazu, fehlt es lieber, als dass ein Geheimnis
 * herausgeht.
 *
 * <p>Keine internen IDs: die Kunden-ID oeffnet Kundenseiten ohne Anmeldung.
 * Statt dessen Kurzzeichen (z. B. "KU-3fa9c2d1e0b4"), gebildet aus der ID
 * und einem Zufallswert je Export. Sie verbinden die Dateien untereinander,
 * gelten aber nur innerhalb dieser einen ZIP-Datei und lassen sich nicht
 * zurueckrechnen.
 *
 * <p>Gestreamt: die grossen Tabellen (Kundenkarten, Stempel- und
 * Punkteverlauf, Empfaenger) kommen Zeile fuer Zeile als Object[] aus der
 * Datenbank (nicht verwaltet, fetchSize 500) und gehen direkt in die ZIP.
 * Die Transaktion haelt Verbindung und Cursor offen, bis alles geschrieben
 * ist. Kleine Tabellen (Karten, Filialen, Team) als Entities.
 *
 * <p>Format: CSV mit ";" und Dezimalkomma, UTF-8 mit BOM (Excel in
 * Deutschland), Zeiten nach ISO 8601 mit Berliner Zeitzone. Freitext, der
 * mit = + - @ beginnt, bekommt ein Hochkomma davor (KundenExportService.frei).
 */
@Service
public class DatenExportService {

    private static final Logger log = LoggerFactory.getLogger(DatenExportService.class);
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final DateTimeFormatter ZEIT = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final char TRENNER = ';';
    private static final int FETCH = 500;
    /** Zeitlimit je Abfrage (JDBC setQueryTimeout ueber den JPA-Hinweis). */
    public static final Duration ABFRAGE_TIMEOUT = Duration.ofMinutes(5);
    static final String HINT_TIMEOUT = "jakarta.persistence.query.timeout";
    /** Version des Aufbaus, steht in laden.json. Hochzaehlen, wenn sich Spalten aendern. */
    static final int FORMAT_VERSION = 1;

    @PersistenceContext
    private EntityManager em;

    public static String dateiname() {
        return "stampit-daten-" + LocalDate.now(BERLIN) + ".zip";
    }

    /** Was in der ZIP steht: Kundenkarten fuer das Protokoll, Dateien fuer den Test. */
    public record Ergebnis(int kundenkarten, List<String> dateien, boolean vollstaendig) {}

    /**
     * Schreibt die ganze ZIP in out. out wird geflusht, aber nicht
     * geschlossen. Bricht der Download ab, endet es hier ohne Fehler (die
     * Antwort ist schon als ZIP unterwegs, JSON kann nicht mehr folgen).
     */
    @Transactional(readOnly = true)
    public Ergebnis schreibe(Shop shop, OutputStream out) {
        Kurzzeichen refs = new Kurzzeichen();
        List<String> dateien = new ArrayList<>();
        int[] kunden = {0};
        ZipOutputStream zip = new ZipOutputStream(new NichtSchliessen(out), StandardCharsets.UTF_8);
        try {
            datei(zip, dateien, "LIESMICH.txt", w -> w.write(liesmich(shop)));
            json(zip, dateien, "laden.json", laden(shop));
            json(zip, dateien, "karten.json", karten(shop, refs));
            csv(zip, dateien, "filialen.csv", c -> filialen(shop, refs, c));
            csv(zip, dateien, "kunden.csv", c -> kunden[0] = kunden(shop, refs, c));
            csv(zip, dateien, "stempel_verlauf.csv", c -> stempelVerlauf(shop, refs, c));
            csv(zip, dateien, "punkte_verlauf.csv", c -> punkteVerlauf(shop, refs, c));
            csv(zip, dateien, "guthaben_konten.csv", c -> guthabenKonten(shop, refs, c));
            csv(zip, dateien, "guthaben_buchungen.csv", c -> guthabenBuchungen(shop, refs, c));
            csv(zip, dateien, "gutscheine.csv", c -> gutscheine(shop, refs, c));
            csv(zip, dateien, "guthaben_verlauf.csv", c -> guthabenVerlauf(shop, refs, c));
            csv(zip, dateien, "korrekturen.csv", c -> korrekturen(shop, refs, c));
            csv(zip, dateien, "bewertungen.csv", c -> bewertungen(shop, refs, c));
            csv(zip, dateien, "kampagnen.csv", c -> kampagnen(shop, refs, c));
            csv(zip, dateien, "kampagnen_empfaenger.csv", c -> empfaenger(shop, refs, c));
            csv(zip, dateien, "newsletter.csv", c -> newsletter(shop, c));
            csv(zip, dateien, "automationen.csv", c -> automationen(shop, refs, c));
            csv(zip, dateien, "auto_nachrichten.csv", c -> autoNachrichten(shop, c));
            csv(zip, dateien, "team_geraete.csv", c -> geraete(shop, refs, c));
            csv(zip, dateien, "team_filial_logins.csv", c -> filialLogins(shop, refs, c));
            csv(zip, dateien, "api_schluessel.csv", c -> apiSchluessel(shop, c));
            csv(zip, dateien, "nfc_aufsteller.csv", c -> nfcTags(shop, refs, c));
            csv(zip, dateien, "standort_vorfaelle.csv", c -> standortVorfaelle(shop, refs, c));
            zip.finish();
            zip.flush();
        } catch (IOException | UncheckedIOException e) {
            // Tab zu, Netz weg (ClientAbortException ist eine IOException):
            // kein Fehler im Server, kein Stacktrace.
            Throwable grund = e instanceof UncheckedIOException u ? u.getCause() : e;
            log.warn("[EXPORT] Laden {}: Daten-Export nach {} Dateien abgebrochen ({}: {})",
                    shop.getId(), dateien.size(), grund.getClass().getSimpleName(), grund.getMessage());
            return new Ergebnis(kunden[0], dateien, false);
        }
        // Nachweis, wer wann exportiert hat. Nur Laden-ID und Zahlen, keine Kundendaten.
        log.info("[EXPORT] Laden {} hat alle Daten exportiert (ZIP, {} Dateien, {} Kundenkarten)",
                shop.getId(), dateien.size(), kunden[0]);
        return new Ergebnis(kunden[0], dateien, true);
    }

    // ── Laden und Karten (JSON) ─────────────────────────────────────────

    private Map<String, Object> laden(Shop s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("format_version", FORMAT_VERSION);
        m.put("exportiert_am", zeit(Instant.now()));
        m.put("name", s.getName());
        m.put("login_email", s.getEmail());
        m.put("sprache", s.getLanguage());
        m.put("adresse", s.getAdresse());
        m.put("inhaber", s.getInhaber());
        m.put("branche", s.getBranche());
        m.put("tarif", s.getTarif() != null ? s.getTarif().name() : null);
        m.put("angelegt_am", zeit(s.getCreatedAt()));
        m.put("agb_version", s.getAgbVersion());
        m.put("agb_akzeptiert_am", zeit(s.getAgbAkzeptiertAm()));
        m.put("avv_version", s.getAvvVersion());
        m.put("avv_akzeptiert_am", zeit(s.getAvvAkzeptiertAm()));
        m.put("loeschung_beantragt_am", zeit(s.getLoeschungBeantragtAm()));

        Map<String, Object> design = new LinkedHashMap<>();
        design.put("logo_url", s.getLogoUrl());
        design.put("logo_original_url", s.getLogoOriginalUrl());
        design.put("banner_url", s.getHeroImageUrl());
        design.put("banner_original_url", s.getHeroOriginalUrl());
        design.put("farbe_hintergrund", s.getColorBackground());
        design.put("farbe_text", s.getColorForeground());
        design.put("farbe_beschriftung", s.getColorLabel());
        design.put("farbe_name", s.getNameColor());
        design.put("wallet_stil", s.getWalletStyle());
        design.put("stempel_art", s.getStampIconType());
        design.put("stempel_vorlage", s.getStampPreset());
        design.put("stempel_bild_url", s.getStampIconUrl());
        design.put("stempel_bild_original_url", s.getStampIconOriginalUrl());
        design.put("stempel_farbe", s.getStampColor());
        design.put("leere_felder", s.getEmptyStampStyle());
        m.put("design", design);

        Map<String, Object> ort = new LinkedHashMap<>();
        ort.put("breitengrad", s.getLatitude());
        ort.put("laengengrad", s.getLongitude());
        m.put("standort", ort);

        Map<String, Object> sperr = new LinkedHashMap<>();
        sperr.put("aktiv", s.isLockScreenActive());
        sperr.put("text_karte_voll", s.getLockScreenTextFull());
        sperr.put("text_unterwegs", s.getLockScreenTextProgress());
        sperr.put("umkreis_meter", s.getLockScreenRadiusMeter());
        m.put("sperrbildschirm", sperr);

        Map<String, Object> rueck = new LinkedHashMap<>();
        rueck.put("aktiv", s.isRueckholAktiv());
        rueck.put("aktiv_seit", zeit(s.getWinbackEnabledAt()));
        rueck.put("nach_tagen", s.getWinbackDays());
        rueck.put("text", s.getWinbackText());
        m.put("rueckhol_nachricht", rueck);

        Map<String, Object> bewertung = new LinkedHashMap<>();
        bewertung.put("google_bewertung_url", s.getGoogleReviewUrl());
        bewertung.put("erinnerung_ab_besuchen", s.getBewertungErinnerungAb());
        m.put("bewertungen", bewertung);

        Map<String, Object> anmeldung = new LinkedHashMap<>();
        anmeldung.put("geburtstag", s.getSignupBirthday());
        anmeldung.put("telefon", s.getSignupPhone());
        anmeldung.put("ohne_email", s.isAnmeldungOhneMail());
        m.put("anmeldung_felder", anmeldung);

        Map<String, Object> geb = new LinkedHashMap<>();
        geb.put("aktiv", s.isGeburtstagsgrussAktiv());
        geb.put("text", s.getBirthdayGreetingText());
        m.put("geburtstagsgruss", geb);

        Map<String, Object> gruppen = new LinkedHashMap<>();
        gruppen.put("stammgast_ab_besuchen", s.getGruppeStammAb());
        gruppen.put("ruhig_nach_tagen", s.getGruppeRuhigTage());
        gruppen.put("verloren_nach_tagen", s.getGruppeVerlorenTage());
        m.put("kundengruppen", gruppen);

        Map<String, Object> angebot = new LinkedHashMap<>();
        angebot.put("text", s.getTagesangebotText());
        angebot.put("am", zeit(s.getTagesangebotAm()));
        angebot.put("bis", zeit(s.getTagesangebotBis()));
        m.put("tagesangebot", angebot);

        m.put("statistik_ohne_sonntag", Boolean.TRUE.equals(s.getExcludeSundayFromStats()));
        m.put("kiosk_sperre_stunden", s.getKioskSperreStunden());
        m.put("hauptstandort_ist_filiale", s.isHauptIstFiliale());
        // Ohne das Geheimnis: damit liessen sich Meldungen im Namen von Stampit faelschen.
        m.put("webhook_url", s.getWebhookUrl());

        Stimme stimme = einzeln(abfrage("select x from Stimme x where x.shop.id = :id", Stimme.class)
                .setParameter("id", s.getId()));
        if (stimme != null) {
            Map<String, Object> st = new LinkedHashMap<>();
            st.put("zitat", stimme.getZitat());
            st.put("person", stimme.getPerson());
            st.put("ort", stimme.getOrt());
            st.put("status", stimme.getStatus() != null ? stimme.getStatus().name() : null);
            st.put("einverstanden_am", zeit(stimme.getEinverstandenAm()));
            m.put("stimme_fuer_startseite", st);
        }
        return m;
    }

    private List<Map<String, Object>> karten(Shop shop, Kurzzeichen refs) {
        List<Card> karten = abfrage("select c from Card c where c.shop.id = :id order by c.createdAt, c.id",
                Card.class).setParameter("id", shop.getId()).getResultList();
        List<Reward> praemien = abfrage("select r from Reward r where r.card.shop.id = :id "
                        + "order by r.sortOrder, r.createdAt, r.id", Reward.class)
                .setParameter("id", shop.getId()).getResultList();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Card c : karten) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("karte_ref", refs.karte(c.getId()));
            m.put("name", c.getName());
            m.put("beschreibung", c.getDescription());
            m.put("art", c.getType().name());
            m.put("aktiv", c.isActive());
            m.put("angelegt_am", zeit(c.getCreatedAt()));
            m.put("name_im_wallet", c.getWalletName());

            Map<String, Object> regeln = new LinkedHashMap<>();
            // Stempelkarte: Stempel bis zur Praemie; 10er-Karte: Paketgroesse.
            regeln.put("stempel_bis_praemie", c.getRewardThreshold());
            regeln.put("praemie_text", c.getRewardText());
            regeln.put("punkte_je_euro", c.getPointsPerEuroX100() != null ? dezimal(c.getPointsPerEuroX100()) : null);
            regeln.put("punkte_runden", c.getPointsRounding() != null ? c.getPointsRounding().name() : null);
            regeln.put("paket_einheit", c.isPackage() ? c.getPaketEinheit() : null);
            m.put("regeln", regeln);

            List<Map<String, Object>> liste = new ArrayList<>();
            for (Reward r : praemien) {
                if (!r.getCard().getId().equals(c.getId())) continue;
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("praemie_ref", refs.ref("PR", r.getId()));
                p.put("name", r.getName());
                p.put("kosten_punkte", dezimal(r.getCostPointsX100()));
                p.put("reihenfolge", r.getSortOrder());
                p.put("aktiv", r.isActive());
                p.put("angelegt_am", zeit(r.getCreatedAt()));
                liste.add(p);
            }
            m.put("praemien", liste);

            Map<String, Object> stufen = new LinkedHashMap<>();
            stufen.put("aktiv", c.isStufenAktiv());
            String[] namen = c.getStufenNamen();
            stufen.put("namen", namen != null ? java.util.Arrays.asList(namen) : List.of());
            stufen.put("stufe2_ab_besuchen", c.getStufe2Ab());
            stufen.put("stufe3_ab_besuchen", c.getStufe3Ab());
            m.put("stufen", stufen);

            Map<String, Object> willkommen = new LinkedHashMap<>();
            willkommen.put("aktiv", c.isWillkommenAktiv());
            willkommen.put("geschenk", c.getWillkommenText());
            willkommen.put("titel", c.getWelcomeTitle());
            willkommen.put("hinweis", c.getWelcomeHint());
            willkommen.put("bild_url", c.getWelcomeImageUrl());
            willkommen.put("farbe_hintergrund", c.getWelcomeColorBackground());
            willkommen.put("farbe_text", c.getWelcomeColorForeground());
            willkommen.put("farbe_beschriftung", c.getWelcomeColorLabel());
            m.put("willkommensgeschenk", willkommen);

            Map<String, Object> design = new LinkedHashMap<>();
            design.put("farbe_hintergrund", c.getColorBackground());
            design.put("farbe_text", c.getColorForeground());
            design.put("farbe_beschriftung", c.getColorLabel());
            design.put("logo_url", c.getLogoUrl());
            design.put("logo_original_url", c.getLogoOriginalUrl());
            design.put("banner_url", c.getHeroImageUrl());
            design.put("banner_original_url", c.getHeroOriginalUrl());
            design.put("streifen_url", c.getStripImageUrl());
            design.put("streifen_original_url", c.getStripOriginalUrl());
            design.put("wallet_stil", c.getWalletStyle());
            design.put("stempel_art", c.getStampIconType());
            design.put("stempel_vorlage", c.getStampPreset());
            design.put("stempel_bilder", c.getStampIconListe());
            design.put("stempel_bild_original_url", c.getStampIconOriginalUrl());
            design.put("stempel_farbe", c.getStampColor());
            design.put("leere_felder", c.getEmptyStampStyle());
            m.put("design", design);

            // Kette: in welchen Filialen die Karte gilt. Leer = ueberall.
            List<String> gilt = new ArrayList<>();
            if (c.getGiltIn() != null) {
                for (String id : c.getGiltIn()) gilt.add(Card.GILT_HAUPT.equals(id) ? "HAUPT" : refs.filiale(id));
            }
            m.put("gilt_in_filialen", gilt);
            out.add(m);
        }
        return out;
    }

    // ── Listen (CSV) ────────────────────────────────────────────────────

    private void filialen(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("filiale_ref", "name", "adresse", "breitengrad", "laengengrad", "ohne_standort", "aktiv",
                "bestaetigt", "angelegt_am");
        for (ShopOrt o : abfrage("select o from ShopOrt o where o.shop.id = :id order by o.createdAt, o.id",
                ShopOrt.class).setParameter("id", shop.getId()).getResultList()) {
            c.zeile(refs.filiale(o.getId()), frei(o.getLabel()), frei(o.getAdresse()),
                    o.isOhneStandort() ? "" : koordinate(o.getLatitude()),
                    o.isOhneStandort() ? "" : koordinate(o.getLongitude()),
                    o.isOhneStandort(), o.isAktiv(), o.isBestaetigt(), o.getCreatedAt());
        }
    }

    /** Eine Zeile je Kundenkarte, auch auf ausgeschalteten Karten. Rueckgabe: Anzahl. */
    private int kunden(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("kundenkarte_ref", "kunde_ref", "karte_ref", "name", "email", "email_bestaetigt", "telefon",
                "geburtstag", "sprache", "kartenart", "stempel", "punkte", "guthaben", "pakete_gekauft",
                "praemien_bisher", "werbe_einwilligung", "einwilligung_am", "angelegt_am", "letzter_besuch",
                "willkommensgeschenk_offen", "willkommensgeschenk_eingeloest_am");
        int n = 0;
        try (Stream<Object[]> zeilen = strom("select cc.id, c.id, cd.id, c.name, c.email, c.emailConfirmed, "
                + "cc.phone, cc.birthday, c.language, cd.type, cc.stamps, cc.pointsX100, cc.paketRest, "
                + "cc.paketeGekauft, cc.totalRewards, cc.marketingConsent, cc.consentAt, cc.createdAt, "
                + "cc.lastVisitAt, cc.welcomePending, cc.welcomeRedeemedAt "
                + "from CustomerCard cc join cc.customer c join cc.card cd "
                + "where cd.shop.id = :id order by cc.createdAt, cc.id", shop)) {
            for (Object[] z : (Iterable<Object[]>) zeilen::iterator) {
                String email = (String) z[4];
                // Kunde ohne Anmeldung: weder die Platzhalter-Adresse noch
                // alte Platzhalter-Namen ("Kunde 12345"), wie Customer.getName().
                // Den Namen vom Gutschein-Verkauf schon.
                boolean ohneMail = email != null && email.endsWith(Customer.OHNE_MAIL_ENDUNG);
                CardType typ = z[9] != null ? (CardType) z[9] : CardType.STAMP;
                boolean werbung = Boolean.TRUE.equals(z[15]);
                c.zeile(refs.kundenkarte((String) z[0]), refs.kunde((String) z[1]), refs.karte((String) z[2]),
                        frei(Customer.anzeigeName((String) z[3], email)), ohneMail ? "" : frei(email),
                        ohneMail ? null : z[5], frei((String) z[6]), z[7], frei((String) z[8]), typ.name(),
                        typ == CardType.POINTS || typ == CardType.BALANCE ? null : z[10],
                        typ == CardType.POINTS ? dezimal((Long) z[11]) : null,
                        typ == CardType.PACKAGE ? (z[12] != null ? z[12] : 0) : null,
                        typ == CardType.PACKAGE ? z[13] : null,
                        z[14], werbung, werbung ? z[16] : null, z[17], z[18],
                        Boolean.TRUE.equals(z[19]), z[20]);
                n++;
            }
        }
        return n;
    }

    private void stempelVerlauf(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("zeitpunkt", "karte_ref", "kunde_ref", "stempel_dazu", "praemien_verdient", "praemien_eingeloest",
                "mitarbeiter_geraet", "filiale_ref");
        try (Stream<Object[]> zeilen = strom("select s.scannedAt, s.cardId, s.customerId, s.stampsAdded, "
                + "s.rewardsEarned, s.eingeloest, s.staffLabel, s.ortId from ScanLog s "
                + "where s.shopId = :id order by s.scannedAt, s.id", shop)) {
            for (Object[] z : (Iterable<Object[]>) zeilen::iterator) {
                c.zeile(z[0], refs.karte((String) z[1]), refs.kunde((String) z[2]), z[3], z[4],
                        z[5] != null ? z[5] : 0, frei((String) z[6]), refs.filialeOderHaupt((String) z[7]));
            }
        }
    }

    private void punkteVerlauf(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("zeitpunkt", "buchung_ref", "kundenkarte_ref", "karte_ref", "art", "punkte", "einkauf_euro",
                "punkte_je_euro", "praemie_ref", "praemie_name", "praemie_kosten_punkte", "mitarbeiter_geraet",
                "storno_von_ref", "storniert_am");
        try (Stream<Object[]> zeilen = strom("select b.createdAt, b.id, b.customerCardId, b.cardId, b.kind, "
                + "b.deltaPointsX100, b.amountCents, b.pointsPerEuroX100, b.rewardId, b.rewardName, "
                + "b.rewardCostPointsX100, b.staffLabel, b.reversalOfId, b.reversedAt from PointsBooking b "
                + "where b.shopId = :id order by b.createdAt, b.id", shop)) {
            for (Object[] z : (Iterable<Object[]>) zeilen::iterator) {
                c.zeile(z[0], refs.ref("BU", (String) z[1]), refs.kundenkarte((String) z[2]),
                        refs.karte((String) z[3]), z[4], dezimal((Long) z[5]),
                        z[6] != null ? dezimal((Long) z[6]) : null,
                        z[7] != null ? dezimal(((Integer) z[7]).longValue()) : null,
                        refs.ref("PR", (String) z[8]), frei((String) z[9]),
                        z[10] != null ? dezimal((Long) z[10]) : null, frei((String) z[11]),
                        refs.ref("BU", (String) z[12]), z[13]);
            }
        }
    }

    // Ohne Nachricht und Name des Schenkenden: die sind privat, der Laden
    // sieht sie auch in der App nicht. Ohne Vorgangs-Schluessel und Hashes.
    private void guthabenKonten(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("kundenkarte_ref", "stand_euro", "gueltig_bis");
        try (Stream<Object[]> zeilen = strom("select k.customerCardId, k.standCents, k.gueltigBis "
                + "from GuthabenKonto k where k.shopId = :id order by k.customerCardId", shop)) {
            for (Object[] z : (Iterable<Object[]>) zeilen::iterator) {
                c.zeile(refs.kundenkarte((String) z[0]), dezimal((Long) z[1]), z[2]);
            }
        }
    }

    private void guthabenBuchungen(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("zeitpunkt", "buchung_ref", "kundenkarte_ref", "karte_ref", "art", "betrag_euro", "stand_danach_euro",
                "mitarbeiter_geraet", "filiale_ref", "gutschein_ref", "storno_von_ref", "storniert_am");
        try (Stream<Object[]> zeilen = strom("select b.createdAt, b.id, b.customerCardId, b.cardId, b.art, "
                + "b.deltaCents, b.standDanachCents, b.staffLabel, b.ortId, b.gutscheinId, b.stornoVonId, "
                + "b.storniertAm from GuthabenBuchung b where b.shopId = :id order by b.createdAt, b.id", shop)) {
            for (Object[] z : (Iterable<Object[]>) zeilen::iterator) {
                c.zeile(z[0], refs.ref("GB", (String) z[1]), refs.kundenkarte((String) z[2]),
                        refs.karte((String) z[3]), z[4], dezimal((Long) z[5]), dezimal((Long) z[6]),
                        frei((String) z[7]), refs.filialeOderHaupt((String) z[8]), refs.ref("GU", (String) z[9]),
                        refs.ref("GB", (String) z[10]), z[11]);
            }
        }
    }

    private void gutscheine(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("gutschein_ref", "verkauft_am", "karte_ref", "betrag_euro", "status", "gueltig_bis",
                "mitarbeiter_geraet", "filiale_ref", "verschenkt_am", "eingeloest_am", "gesperrt_am", "kundenkarte_ref",
                "storniert_am", "storniert_von");
        try (Stream<Object[]> zeilen = strom("select g.id, g.createdAt, g.cardId, g.betragCents, g.status, "
                + "g.gueltigBis, g.staffLabel, g.ortId, g.verschenktAm, g.eingeloestAm, g.gesperrtAm, "
                + "g.customerCardId, g.storniertAm, g.storniertVon from Gutschein g where g.shopId = :id order by g.createdAt, g.id", shop)) {
            for (Object[] z : (Iterable<Object[]>) zeilen::iterator) {
                c.zeile(refs.ref("GU", (String) z[0]), z[1], refs.karte((String) z[2]), dezimal((Long) z[3]), z[4],
                        z[5], frei((String) z[6]), refs.filialeOderHaupt((String) z[7]), z[8], z[9], z[10],
                        refs.kundenkarte((String) z[11]), z[12], frei((String) z[13]));
            }
        }
    }

    private void guthabenVerlauf(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("zeitpunkt", "art", "von", "filiale_ref", "gutschein_ref", "kundenkarte_ref", "betrag_euro",
                "status_vorher", "verschenkt_am", "gesperrt_am", "grenze_vorher_euro", "grenze_nachher_euro", "anzahl");
        try (Stream<Object[]> zeilen = strom("select e.createdAt, e.art, e.staffLabel, e.ortId, e.gutscheinId, "
                + "e.customerCardId, e.betragCents, e.statusVorher, e.verschenktAm, e.gesperrtAm, e.vorherCents, "
                + "e.nachherCents, e.anzahl from GuthabenEreignis e where e.shopId = :id order by e.createdAt, e.id", shop)) {
            for (Object[] z : (Iterable<Object[]>) zeilen::iterator) {
                c.zeile(z[0], z[1], frei((String) z[2]), refs.filialeOderHaupt((String) z[3]),
                        refs.ref("GU", (String) z[4]), refs.kundenkarte((String) z[5]), euro(z[6]), z[7], z[8], z[9],
                        euro(z[10]), euro(z[11]), z[12]);
            }
        }
    }

    private static Object euro(Object cents) { return cents == null ? null : dezimal((Long) cents); }

    private void korrekturen(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("zeitpunkt", "kundenkarte_ref", "filiale_ref", "wer", "vorher", "nachher");
        try (Stream<Object[]> zeilen = strom("select k.erstelltAm, k.customerCardId, k.ortId, k.wer, k.vorher, "
                + "k.nachher from KorrekturLog k where k.shopId = :id order by k.erstelltAm, k.id", shop)) {
            for (Object[] z : (Iterable<Object[]>) zeilen::iterator) {
                c.zeile(z[0], refs.kundenkarte((String) z[1]), refs.filialeOderHaupt((String) z[2]),
                        frei((String) z[3]), z[4], z[5]);
            }
        }
    }

    private void bewertungen(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("zeitpunkt", "kundenkarte_ref", "sterne", "text", "gelesen");
        try (Stream<Object[]> zeilen = strom("select r.eingegangenAm, r.customerCardId, r.sterne, r.text, "
                + "r.gelesen from Rueckmeldung r where r.shop.id = :id order by r.eingegangenAm, r.id", shop)) {
            for (Object[] z : (Iterable<Object[]>) zeilen::iterator) {
                c.zeile(z[0], refs.kundenkarte((String) z[1]), z[2], frei((String) z[3]), z[4]);
            }
        }
    }

    private void kampagnen(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("kampagne_ref", "erstellt_am", "geplant_am", "fertig_am", "status", "zielgruppe", "text",
                "empfaenger", "gesendet", "wiedergekommen", "kontrollgruppe", "kontrollgruppe_wiedergekommen",
                "ergebnis_am", "automation_ref");
        for (Kampagne k : abfrage("select k from Kampagne k where k.shop.id = :id order by k.erstelltAm, k.id",
                Kampagne.class).setParameter("id", shop.getId()).getResultList()) {
            c.zeile(refs.ref("KP", k.getId()), k.getErstelltAm(), k.getGeplantAm(), k.getFertigAm(), k.getStatus(),
                    frei(k.getGruppe()), frei(k.getText()), k.getEmpfaenger(), k.getGesendet(),
                    k.getWiedergekommen(), k.getKontrolleEmpfaenger(), k.getKontrolleWiedergekommen(),
                    k.getErgebnisAm(), refs.ref("AU", k.getAutomationId()));
        }
    }

    private void empfaenger(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("kampagne_ref", "kundenkarte_ref", "verschickt", "kontrollgruppe", "zeitpunkt");
        // Ueber die Kampagne auf den Laden: die Empfaenger-Zeile selbst kennt ihn nicht.
        try (Stream<Object[]> zeilen = strom("select e.kampagneId, e.customerCardId, e.erledigt, e.kontrolle, "
                + "e.aufgefrischtAm from KampagneEmpfaenger e, Kampagne k "
                + "where e.kampagneId = k.id and k.shop.id = :id order by k.erstelltAm, k.id, e.id", shop)) {
            for (Object[] z : (Iterable<Object[]>) zeilen::iterator) {
                c.zeile(refs.ref("KP", (String) z[0]), refs.kundenkarte((String) z[1]), z[2],
                        Boolean.TRUE.equals(z[3]), z[4]);
            }
        }
    }

    private void newsletter(Shop shop, Csv c) {
        c.kopf("gesendet_am", "status", "betreff", "ueberschrift", "text", "knopf_text", "knopf_link", "bilder",
                "empfaenger", "fehlgeschlagen");
        // Ohne failedSample: darin stehen Mail-Adressen und Fehlermeldungen des Mailservers.
        for (SentNewsletter n : abfrage("select n from SentNewsletter n where n.shop.id = :id "
                + "order by n.sentAt, n.id", SentNewsletter.class).setParameter("id", shop.getId()).getResultList()) {
            c.zeile(n.getSentAt(), n.getStatus(), frei(n.getSubject()), frei(n.getHeadline()), frei(n.getBody()),
                    frei(n.getButtonText()), frei(n.getButtonUrl()),
                    n.getImageUrls() == null ? "" : frei(String.join(" ", n.getImageUrls())),
                    n.getRecipientCount(), n.getFailedCount());
        }
    }

    private void automationen(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("automation_ref", "name", "aktiv", "ausloeser", "wert", "karte_ref", "zielgruppe", "text",
                "erstellt_am", "geaendert_am", "zuletzt_am", "gesendet");
        for (Automation a : abfrage("select a from Automation a where a.shop.id = :id "
                + "order by a.erstelltAm, a.id", Automation.class).setParameter("id", shop.getId()).getResultList()) {
            c.zeile(refs.ref("AU", a.getId()), frei(a.getName()), a.isAktiv(), frei(a.getAusloeser()), a.getWert(),
                    refs.karte(a.getCardId()), frei(a.getGruppe()), frei(a.getText()), a.getErstelltAm(),
                    a.getGeaendertAm(), a.getZuletztAm(), a.getGesendet());
        }
    }

    private void autoNachrichten(Shop shop, Csv c) {
        c.kopf("typ", "aktiv", "text", "geaendert_am");
        for (AutoNachricht a : abfrage("select a from AutoNachricht a where a.shop.id = :id order by a.typ",
                AutoNachricht.class).setParameter("id", shop.getId()).getResultList()) {
            c.zeile(frei(a.getTyp()), a.isAktiv(), frei(a.getText()), a.getUpdatedAt());
        }
    }

    /** Scanner-Geraete. Ohne den Token: er IST der Zugang. */
    private void geraete(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("name", "rolle", "filiale_ref", "angelegt_am", "zuletzt_benutzt");
        for (StaffToken t : abfrage("select t from StaffToken t where t.shop.id = :id order by t.createdAt",
                StaffToken.class).setParameter("id", shop.getId()).getResultList()) {
            c.zeile(frei(t.getLabel()), frei(t.getRolle()), refs.filialeOderHaupt(t.getOrtId()), t.getCreatedAt(),
                    t.getLastUsedAt());
        }
    }

    /** Unterkonten der Filialen. Ohne Passwort-Hash und Token-Version. */
    private void filialLogins(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("benutzername", "filiale_ref", "gesperrt", "angelegt_am", "letzter_login");
        for (FilialZugang z : abfrage("select z from FilialZugang z where z.shop.id = :id "
                + "order by z.createdAt, z.id", FilialZugang.class).setParameter("id", shop.getId()).getResultList()) {
            c.zeile(frei(z.getBenutzername()), refs.filialeOderHaupt(z.getOrtId()), z.isGesperrt(),
                    z.getCreatedAt(), z.getLastLoginAt());
        }
    }

    /** Nur Name und Daten. Weder Hash noch Anfang des Schluessels. */
    private void apiSchluessel(Shop shop, Csv c) {
        c.kopf("name", "angelegt_am", "zuletzt_benutzt", "widerrufen_am");
        for (ApiKey k : abfrage("select k from ApiKey k where k.shop.id = :id order by k.createdAt, k.id",
                ApiKey.class).setParameter("id", shop.getId()).getResultList()) {
            c.zeile(frei(k.getLabel()), k.getCreatedAt(), k.getLastUsedAt(), k.getRevokedAt());
        }
    }

    /** NFC-Aufsteller. Ohne den Token: wer ihn kennt, kann wie am Tresen stempeln lassen. */
    private void nfcTags(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("name", "karte_ref", "filiale_ref", "gesperrt", "angelegt_am");
        for (NfcTag t : abfrage("select t from NfcTag t where t.shopId = :id order by t.createdAt, t.id",
                NfcTag.class).setParameter("id", shop.getId()).getResultList()) {
            c.zeile(frei(t.getLabel()), refs.karte(t.getCardId()), refs.filialeOderHaupt(t.getOrtId()),
                    t.isGesperrt(), t.getCreatedAt());
        }
    }

    /** Scans ausserhalb des Ladens. Ohne Koordinaten des Geraets, die Entfernung reicht. */
    private void standortVorfaelle(Shop shop, Kurzzeichen refs, Csv c) {
        c.kopf("zeitpunkt", "art", "karte_ref", "kunde_ref", "mitarbeiter_geraet", "entfernung_meter");
        try (Stream<Object[]> zeilen = strom("select g.passiertAm, g.art, g.cardId, g.customerId, g.staffLabel, "
                + "g.distanzMeter from GeoVorfall g where g.shopId = :id order by g.passiertAm, g.id", shop)) {
            for (Object[] z : (Iterable<Object[]>) zeilen::iterator) {
                c.zeile(z[0], z[1], refs.karte((String) z[2]), refs.kunde((String) z[3]), frei((String) z[4]), z[5]);
            }
        }
    }

    // ── Bausteine ───────────────────────────────────────────────────────

    /**
     * Jede Abfrage des Exports mit Zeitlimit: eine haengende Abfrage soll den
     * globalen Platz (DatenExportController.MAX_GLEICHZEITIG) nicht bis zur
     * Hoechstdauer festhalten. Bei Postgres bricht der Treiber die Anweisung
     * ab, Hibernate wirft dann QueryTimeoutException.
     */
    <T> TypedQuery<T> abfrage(String jpql, Class<T> typ) {
        return em.createQuery(jpql, typ).setHint(HINT_TIMEOUT, (int) ABFRAGE_TIMEOUT.toMillis());
    }

    private Stream<Object[]> strom(String jpql, Shop shop) {
        return abfrage(jpql, Object[].class)
                .setParameter("id", shop.getId())
                .setHint(HibernateHints.HINT_FETCH_SIZE, FETCH)
                .setHint(HibernateHints.HINT_READ_ONLY, true)
                .getResultStream();
    }

    private static <T> T einzeln(TypedQuery<T> q) {
        List<T> l = q.setMaxResults(1).getResultList();
        return l.isEmpty() ? null : l.get(0);
    }

    @FunctionalInterface
    private interface Inhalt {
        void schreibe(Writer w) throws IOException;
    }

    private static void datei(ZipOutputStream zip, List<String> dateien, String name, Inhalt inhalt)
            throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        Writer w = new BufferedWriter(new OutputStreamWriter(new NichtSchliessen(zip), StandardCharsets.UTF_8),
                16 * 1024);
        inhalt.schreibe(w);
        w.flush();
        zip.closeEntry();
        dateien.add(name);
    }

    private static void json(ZipOutputStream zip, List<String> dateien, String name, Object wert) throws IOException {
        byte[] bytes = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(wert);
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
        dateien.add(name);
    }

    private static void csv(ZipOutputStream zip, List<String> dateien, String name, Consumer<Csv> inhalt)
            throws IOException {
        datei(zip, dateien, name, w -> {
            w.write(KundenExportService.BOM);
            inhalt.accept(new Csv(w));
        });
    }

    /** Eine CSV-Datei: ";" als Trenner, CRLF, RFC 4180 (KundenExportService.zelle). */
    static final class Csv {
        private final Writer w;

        Csv(Writer w) {
            this.w = w;
        }

        void kopf(String... spalten) {
            zeile((Object[]) spalten);
        }

        void zeile(Object... werte) {
            try {
                for (int i = 0; i < werte.length; i++) {
                    if (i > 0) w.write(TRENNER);
                    w.write(KundenExportService.zelle(wert(werte[i]), TRENNER));
                }
                w.write("\r\n");
            } catch (IOException e) {
                // Abgebrochener Download: schreibe() packt sie wieder aus.
                throw new UncheckedIOException(e);
            }
        }

        /** Freitext muss der Aufrufer schon mit frei() entschaerft haben. */
        static String wert(Object v) {
            if (v == null) return "";
            if (v instanceof Boolean b) return b ? "ja" : "nein";
            if (v instanceof Instant t) return zeit(t);
            if (v instanceof Enum<?> e) return e.name();
            return v.toString();
        }
    }

    static String frei(String wert) {
        return KundenExportService.frei(wert);
    }

    /** 2026-12-15T11:04:09+01:00, ohne Bruchteile. Null bleibt null (JSON) bzw. leer (CSV). */
    static String zeit(Instant t) {
        return t == null ? null : ZEIT.format(t.truncatedTo(ChronoUnit.SECONDS).atZone(BERLIN).toOffsetDateTime());
    }

    /** Grad mit Komma, nie als 1.0E-4: 52.5 -> "52,5", 0.0001 -> "0,0001". */
    static String koordinate(double grad) {
        return BigDecimal.valueOf(grad).stripTrailingZeros().toPlainString().replace('.', ',');
    }

    /** Hundertstel als Zahl mit Komma: 1250 -> "12,5", -50 -> "-0,5", 300 -> "3". */
    static String dezimal(long x100) {
        return BigDecimal.valueOf(x100, 2).stripTrailingZeros().toPlainString().replace('.', ',');
    }

    /**
     * Kurzzeichen statt interner IDs. Gleiche ID ergibt in derselben ZIP
     * dasselbe Zeichen, in der naechsten ZIP ein anderes (frischer
     * Zufallswert). 12 Hex-Zeichen = 48 Bit: bei einer Million Eintraegen
     * liegt eine Doppelung unter 1 zu 500.000.
     */
    static final class Kurzzeichen {
        private final byte[] salz = new byte[16];
        private final MessageDigest sha;

        Kurzzeichen() {
            new SecureRandom().nextBytes(salz);
            try {
                sha = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        String ref(String praefix, String id) {
            if (id == null || id.isBlank()) return "";
            sha.reset();
            sha.update(salz);
            sha.update(id.getBytes(StandardCharsets.UTF_8));
            return praefix + "-" + HexFormat.of().formatHex(sha.digest(), 0, 6);
        }

        String kunde(String id) { return ref("KU", id); }
        String kundenkarte(String id) { return ref("KK", id); }
        String karte(String id) { return ref("KA", id); }
        String filiale(String id) { return ref("FI", id); }

        /** Ohne Filiale = Hauptstandort (oder ein Eintrag von vor den Filialen). */
        String filialeOderHaupt(String id) {
            return id == null || id.isBlank() ? "HAUPT" : filiale(id);
        }
    }

    /** ZipEntry und Writer duerfen die Antwort nicht schliessen. */
    private static final class NichtSchliessen extends FilterOutputStream {
        NichtSchliessen(OutputStream out) {
            super(out);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
        }

        @Override
        public void close() throws IOException {
            flush();
        }
    }

    // ── LIESMICH ────────────────────────────────────────────────────────

    static String liesmich(Shop shop) {
        String datum = zeit(Instant.now());
        return String.join("\r\n", List.of(
                "Stampit: alle Daten deines Ladens",
                "==================================",
                "",
                "Laden: " + (shop.getName() == null ? "" : shop.getName()),
                "Erstellt am: " + datum,
                "",
                "Diese ZIP-Datei enthält alle Daten, die dein Laden bei Stampit hat. Du kannst sie in ein",
                "anderes Programm übernehmen, als Sicherung aufbewahren oder in Excel öffnen.",
                "",
                "Die Datei enthält persönliche Daten deiner Kunden. Bewahre sie sicher auf und gib sie",
                "nur an Dienste weiter, mit denen du einen Vertrag zur Auftragsverarbeitung hast.",
                "Einen Newsletter per E-Mail darfst du nur an Kunden schicken, die in kunden.csv bei",
                "werbe_einwilligung „ja“ stehen haben.",
                "",
                "FORMAT",
                "------",
                "- CSV-Dateien: Trennzeichen Semikolon (;), Zeichensatz UTF-8 (mit BOM, damit Excel",
                "  Umlaute richtig zeigt), erste Zeile = Spaltennamen. Kommazahlen mit Komma (12,5).",
                "- JSON-Dateien: UTF-8.",
                "- Zeitpunkte nach ISO 8601 mit Zeitzone, z. B. 2026-12-15T11:04:09+01:00 (deutsche Zeit).",
                "  Datumsangaben ohne Uhrzeit: JJJJ-MM-TT.",
                "- ja/nein steht für an/aus. Leere Zelle = nicht gesetzt oder nicht zutreffend.",
                "- Beginnt ein Text mit = + - oder @, steht ein ' davor. So führt Excel ihn nicht als",
                "  Formel aus. Beispiel: Telefon '+49 171 ...",
                "",
                "KURZZEICHEN STATT INTERNER NUMMERN",
                "----------------------------------",
                "Kunden, Karten, Filialen usw. haben ein Kurzzeichen, z. B. KU-3fa9c2d1e0b4. Damit",
                "verbindest du die Dateien untereinander (z. B. stempel_verlauf.csv mit kunden.csv).",
                "Die Kurzzeichen gelten nur innerhalb dieser einen ZIP-Datei. Beim nächsten Export",
                "sind sie neu. Interne Nummern von Stampit stehen bewusst nicht drin.",
                "  KU = Kunde (eine Person, kann mehrere Karten haben)",
                "  KK = Kundenkarte (eine Karte eines Kunden)",
                "  KA = Karte (deine Kartenvorlage, z. B. „Kaffee-Karte“)",
                "  PR = Prämie einer Punktekarte",
                "  FI = Filiale. HAUPT = Hauptstandort (oder Eintrag von vor den Filialen)",
                "  KP = Kampagne",
                "  AU = Automation",
                "  BU = Punkte-Buchung",
                "  GB = Guthaben-Buchung",
                "  GU = Gutschein",
                "",
                "Bilder (Logo, Banner, Stempel) stehen als Adresse (URL) in laden.json und karten.json.",
                "Sie sind abrufbar, solange dein Konto besteht. Lade sie bei Bedarf vorher herunter.",
                "",
                "DIE DATEIEN",
                "-----------",
                "",
                "laden.json",
                "  Profil und Einstellungen: Name, Login-E-Mail, Sprache, Adresse, Branche, Tarif,",
                "  AGB-Zustimmung, Design (Farben, Logo, Stempel), Standort, Sperrbildschirm,",
                "  Rückhol-Nachricht, Google-Bewertung, Felder bei der Anmeldung, Geburtstagsgruß,",
                "  Kundengruppen, Tagesangebot, Webhook-Adresse und dein Zitat für die Startseite.",
                "  Nicht enthalten: Passwort, Webhook-Geheimnis, Zahlungsdaten.",
                "",
                "karten.json",
                "  Jede Karte mit Art (STAMP = Stempelkarte, POINTS = Punktekarte, MEMBER = Mitgliedskarte,",
                "  PACKAGE = 10er-Karte, BALANCE = Guthabenkarte), Regeln (Stempel bis zur Prämie, Prämientext, Punkte je Euro,",
                "  Rundung: GENAU, ABRUNDEN, KAUFMAENNISCH), Prämien der Punktekarte, Stufen,",
                "  Willkommensgeschenk, Design und Filialen, in denen sie gilt (leer = überall).",
                "",
                "filialen.csv",
                "  filiale_ref, name, adresse, breitengrad, laengengrad, ohne_standort, aktiv,",
                "  bestaetigt (von Stampit freigegeben), angelegt_am.",
                "",
                "kunden.csv  (eine Zeile je Kundenkarte, auch auf ausgeschalteten Karten)",
                "  kundenkarte_ref, kunde_ref, karte_ref",
                "  name, email, email_bestaetigt   leer bei Kunden ohne Anmeldung",
                "  telefon, geburtstag, sprache     soweit der Kunde sie angegeben hat",
                "  kartenart                        STAMP, POINTS, MEMBER oder PACKAGE",
                "  stempel                          Stempel (bei Mitglieds- und 10er-Karte: Besuche)",
                "  punkte                           Punktestand (nur Punktekarte)",
                "  guthaben, pakete_gekauft         nur 10er-Karte",
                "  praemien_bisher                  wie oft eine Prämie erreicht wurde",
                "  werbe_einwilligung, einwilligung_am",
                "                                   Einwilligung in den Newsletter per E-Mail und wann sie gegeben wurde",
                "  angelegt_am, letzter_besuch",
                "  willkommensgeschenk_offen, willkommensgeschenk_eingeloest_am",
                "",
                "stempel_verlauf.csv  (jeder Scan an der Kasse)",
                "  zeitpunkt, karte_ref, kunde_ref, stempel_dazu, praemien_verdient,",
                "  praemien_eingeloest, mitarbeiter_geraet (Name des Scanners), filiale_ref.",
                "",
                "punkte_verlauf.csv  (jede Buchung auf Punkte- und 10er-Karten)",
                "  zeitpunkt, buchung_ref, kundenkarte_ref, karte_ref,",
                "  art (EARN = Einkauf, REDEEM = Prämie eingelöst, CORRECTION = Korrektur,",
                "  REVERSAL = Storno), punkte (mit Vorzeichen), einkauf_euro, punkte_je_euro,",
                "  praemie_ref, praemie_name, praemie_kosten_punkte, mitarbeiter_geraet,",
                "  storno_von_ref (welche Buchung storniert wurde), storniert_am.",
                "",
                "guthaben_konten.csv  (eine Zeile je Guthabenkarte eines Kunden)",
                "  kundenkarte_ref, stand_euro, gueltig_bis.",
                "",
                "guthaben_buchungen.csv  (eine Zeile je Buchung, stand_euro ist ihre Summe)",
                "  zeitpunkt, buchung_ref, kundenkarte_ref, karte_ref, art (AUFLADUNG, ABBUCHUNG,",
                "  STORNO, GUTSCHEIN), betrag_euro (Abbuchung negativ), stand_danach_euro,",
                "  mitarbeiter_geraet, filiale_ref, gutschein_ref, storno_von_ref, storniert_am.",
                "",
                "gutscheine.csv  (eine Zeile je verkauftem Gutschein)",
                "  gutschein_ref, verkauft_am, karte_ref, betrag_euro, status (OFFEN, VERSCHENKT,",
                "  GESPERRT = Link gesperrt, Geld noch offen, EINGELOEST, STORNIERT), gueltig_bis,",
                "  mitarbeiter_geraet, filiale_ref, verschenkt_am, eingeloest_am, gesperrt_am,",
                "  kundenkarte_ref, storniert_am, storniert_von. Nachrichten der Kunden sind privat",
                "  und stehen nicht drin. verschenkt_am und gesperrt_am bleiben auch nach einem neuen",
                "  Code stehen, was gilt, sagt status.",
                "",
                "guthaben_verlauf.csv  (neue Codes, gezeigte Kartenlinks, ersetzte Karten, bis 17.12.2026 geänderte Tagesgrenzen)",
                "  zeitpunkt, art (NEUER_CODE, KARTENLINK, KARTE_ERSETZT, GRENZE_GERAET, GRENZE_LADEN,",
                "  GERAETE_ABGEMELDET), von (Gerät oder Dashboard), filiale_ref, gutschein_ref,",
                "  kundenkarte_ref, betrag_euro, status_vorher, verschenkt_am, gesperrt_am (vor dem neuen",
                "  Code), grenze_vorher_euro, grenze_nachher_euro, anzahl (abgemeldete Geräte).",
                "",
                "korrekturen.csv  (von Hand geänderte Stempelstände)",
                "  zeitpunkt, kundenkarte_ref, filiale_ref, wer, vorher, nachher.",
                "",
                "bewertungen.csv  (Rückmeldungen deiner Kunden)",
                "  zeitpunkt, kundenkarte_ref, sterne (1 bis 5), text, gelesen.",
                "",
                "kampagnen.csv  (Nachrichten an Kundengruppen)",
                "  kampagne_ref, erstellt_am, geplant_am, fertig_am, status, zielgruppe, text,",
                "  empfaenger, gesendet, wiedergekommen, kontrollgruppe, kontrollgruppe_wiedergekommen,",
                "  ergebnis_am, automation_ref (falls eine Automation sie ausgelöst hat).",
                "",
                "kampagnen_empfaenger.csv",
                "  kampagne_ref, kundenkarte_ref, verschickt, kontrollgruppe (bekam bewusst nichts,",
                "  zum Vergleich), zeitpunkt.",
                "",
                "newsletter.csv  (E-Mail-Newsletter)",
                "  gesendet_am, status, betreff, ueberschrift, text, knopf_text, knopf_link,",
                "  bilder (Adressen, mit Leerzeichen getrennt), empfaenger, fehlgeschlagen.",
                "",
                "automationen.csv",
                "  automation_ref, name, aktiv, ausloeser, wert, karte_ref, zielgruppe, text,",
                "  erstellt_am, geaendert_am, zuletzt_am, gesendet.",
                "",
                "auto_nachrichten.csv  (automatische Nachrichten wie Willkommen oder Prämie fast voll)",
                "  typ, aktiv, text, geaendert_am.",
                "",
                "team_geraete.csv  (Scanner-Zugänge deiner Mitarbeiter)",
                "  name, rolle, filiale_ref, angelegt_am, zuletzt_benutzt. Ohne Zugangsschlüssel.",
                "",
                "team_filial_logins.csv  (Logins der Filialen bei einer Kette)",
                "  benutzername, filiale_ref, gesperrt, angelegt_am, letzter_login. Ohne Passwörter.",
                "",
                "api_schluessel.csv  (Schnittstelle zu Kasse oder CRM)",
                "  name, angelegt_am, zuletzt_benutzt, widerrufen_am. Ohne die Schlüssel selbst.",
                "",
                "nfc_aufsteller.csv",
                "  name, karte_ref, filiale_ref, gesperrt, angelegt_am. Ohne den Code im Aufsteller.",
                "",
                "standort_vorfaelle.csv  (Scans, bei denen das Gerät nicht im Laden war)",
                "  zeitpunkt, art (WEIT_WEG = zu weit weg, OHNE_ORT = Gerät ohne Standort), karte_ref,",
                "  kunde_ref, mitarbeiter_geraet, entfernung_meter.",
                "",
                "NICHT ENTHALTEN",
                "---------------",
                "Passwörter, Zugangsschlüssel und Token, technische Daten der Wallet-Karten (Geräte-",
                "und Push-Kennungen), Rechnungen und Zahlungen an Stampit (die findest du bei Stripe",
                "bzw. in deinen Rechnungs-Mails) sowie Notizen von Stampit.",
                "",
                "Fragen? info@stampit-app.de",
                ""));
    }
}
