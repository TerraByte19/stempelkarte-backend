package com.example.stemplekarte.service;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.CardType;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopOrt;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.KundenExportZeile;
import com.example.stemplekarte.repository.ShopOrtRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * Kundendaten des Ladens als CSV. Der AVV verspricht dem Laden seine Daten
 * "in einem gaengigen Format", auch nach der Kuendigung - deshalb gilt hier
 * keine Testphasen- oder Zahlungssperre (Lesen bleibt erlaubt).
 *
 * <p>Eine Zeile pro Kundenkarte, auch auf ausgeschalteten Karten: es sind
 * die Daten des Ladens, nicht nur die der laufenden Aktion. Bei einer Kette
 * gehoeren alle Kundenkarten dem einen Laden (Filialen sind ShopOrt, keine
 * eigenen Laeden) - der Inhaber bekommt also automatisch alle Filialen, mit
 * einer Spalte fuer die Filiale des ersten Besuchs.
 *
 * <p>Keine internen IDs: die Kunden-ID oeffnet Kundenseiten ohne Anmeldung
 * (/api/customer/{id}/...). Stattdessen eine laufende Nummer.
 *
 * <p>Gestreamt: Zeile fuer Zeile aus der Datenbank (Projektion mit
 * fetchSize) direkt in die Antwort. Ein Laden mit 50.000 Kundenkarten darf
 * den Heap auf Render (rund 128 MB) nicht fuellen. Die Transaktion haelt
 * Verbindung und Cursor offen, bis die letzte Zeile geschrieben ist.
 *
 * <p>Format fuer Excel: UTF-8 mit BOM (sonst liest Excel Umlaute als
 * Latin-1), CRLF. Trennzeichen und Dezimalzeichen je Sprache (Format).
 *
 * <p>CSV-Injection: was der Kunde selbst eintippt (Name, Telefon) oder der
 * Laden (Kartenname), kann mit "=" anfangen und waere in Excel eine Formel,
 * etwa =HYPERLINK(...). Solche Zellen bekommen ein fuehrendes Hochkomma.
 */
@Service
public class KundenExportService {

    private static final Logger log = LoggerFactory.getLogger(KundenExportService.class);
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final DateTimeFormatter ZEIT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(BERLIN);
    static final String BOM = "﻿";

    /**
     * Trennzeichen und Dezimalzeichen passend zum Excel der Sprache:
     * Deutsch und Tuerkisch ";" und Komma (Excel nimmt dort das Komma als
     * Dezimalzeichen, also kann es nicht trennen), Englisch "," und Punkt.
     * Arabisch wie Deutsch: unsere arabischsprachigen Laeden sitzen in
     * Deutschland und haben ein Excel mit deutschen Regionseinstellungen;
     * die Oberflaeche setzt dort ohnehin das Komma als Dezimalzeichen
     * (PointsMath.formatiere).
     */
    record Format(char trenner, boolean dezimalKomma) {
        static Format fuer(String lang) {
            return "en".equals(lang) ? new Format(',', false) : new Format(';', true);
        }
    }

    private final CustomerCardRepository karten;
    private final ShopOrtRepository orte;

    public KundenExportService(CustomerCardRepository karten, ShopOrtRepository orte) {
        this.karten = karten;
        this.orte = orte;
    }

    public static String dateiname() {
        return "stampit-kunden-" + LocalDate.now(BERLIN) + ".csv";
    }

    /**
     * Schreibt die ganze Datei in out und gibt die Zahl der Datenzeilen
     * zurueck. out wird geflusht, aber nicht geschlossen.
     */
    @Transactional(readOnly = true)
    public int schreibe(Shop shop, String lang, OutputStream out) {
        String l = Texts.norm(lang);
        boolean kette = shop.getTarif() == Tarif.KETTE;
        Map<String, String> ortLabels = kette ? ortLabels(shop) : null;
        Writer w = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8), 16 * 1024);
        AtomicInteger n = new AtomicInteger();
        try (Stream<KundenExportZeile> zeilen = kette
                ? karten.streamExportKette(shop.getId())
                : karten.streamExport(shop.getId())) {
            schreibe(zeilen.iterator(), l, ortLabels, w, n);
            w.flush();
        } catch (IOException | UncheckedIOException e) {
            // Download abgebrochen (Tab zu, Netz weg: ClientAbortException ist
            // eine IOException). Hier enden, NICHT weiterwerfen: die Antwort
            // ist schon als CSV unterwegs, der GlobalExceptionHandler wuerde
            // versuchen, JSON hinterherzuschreiben. Kein Stacktrace - das ist
            // kein Fehler im Server.
            Throwable grund = e instanceof UncheckedIOException u ? u.getCause() : e;
            log.warn("[EXPORT] Laden {}: Export nach {} Zeilen abgebrochen ({}: {})",
                    shop.getId(), n.get(), grund.getClass().getSimpleName(), grund.getMessage());
            return n.get();
        }
        // DSGVO-Nachweis, wer wann exportiert hat. Nur Laden-ID und Anzahl,
        // keine Kundendaten im Log.
        log.info("[EXPORT] Laden {} hat Kundendaten exportiert ({} Zeilen, Sprache {})", shop.getId(), n.get(), l);
        return n.get();
    }

    private Map<String, String> ortLabels(Shop shop) {
        Map<String, String> m = new HashMap<>();
        for (ShopOrt o : orte.findByShopOrderByCreatedAtAsc(shop)) m.put(o.getId(), o.getLabel());
        return m;
    }

    // ── Aufbau ──────────────────────────────────────────────────────────

    /**
     * BOM, Kopfzeile, Datenzeilen. ortLabels null = keine Filial-Spalte.
     * Statisch und ohne Datenbank, damit das Format fuer sich pruefbar ist.
     */
    static void schreibe(Iterator<KundenExportZeile> zeilen, String l, Map<String, String> ortLabels, Writer w,
                         AtomicInteger gezaehlt) throws IOException {
        Format f = Format.fuer(l);
        w.write(BOM);
        List<String> kopf = new ArrayList<>(List.of(KOPF.get(l)));
        if (ortLabels != null) kopf.add(FILIALE.get(l)[0]);
        zeile(w, kopf, f);
        while (zeilen.hasNext()) {
            zeile(w, werte(gezaehlt.get() + 1, zeilen.next(), l, f, ortLabels), f);
            gezaehlt.incrementAndGet();
        }
    }

    private static List<String> werte(int nr, KundenExportZeile z, String l, Format f, Map<String, String> ortLabels) {
        CardType typ = z.art() != null ? z.art() : CardType.STAMP;
        // Kunde ohne Anmeldung: die erfundene Platzhalter-Adresse gehoert
        // nicht in die Datei, sie sieht aus wie eine echte.
        boolean ohneMail = z.email() != null && z.email().endsWith(Customer.OHNE_MAIL_ENDUNG);
        List<String> w = new ArrayList<>(20);
        w.add(String.valueOf(nr));
        // Wie Customer.getName(): ohne Anmeldung nur der Name vom
        // Gutschein-Verkauf, nie die alten Platzhalter "Kunde 12345".
        w.add(frei(Customer.anzeigeName(z.name(), z.email())));
        w.add(ohneMail ? "" : frei(z.email()));
        w.add(ohneMail ? "" : janein(z.emailBestaetigt(), l));
        w.add(frei(z.telefon()));
        w.add(z.geburtstag() != null ? z.geburtstag().toString() : "");
        w.add(frei(z.karte()));
        w.add(ARTEN.get(l)[artIndex(typ)]);
        w.add(janein(z.karteAktiv(), l));
        // Bei Mitglieds- und 10er-Karte zaehlt "stamps" die Besuche.
        // Guthabenkarte: ihr Geld steht nicht hier (Spalte "Guthaben" zaehlt
        // Besuche der 10er-Karte), sondern in der Guthaben-Uebersicht.
        w.add(typ == CardType.POINTS || typ == CardType.BALANCE ? "" : String.valueOf(z.stempel()));
        w.add(typ == CardType.POINTS ? punkte(z.punkteX100(), f) : "");
        w.add(typ == CardType.PACKAGE ? String.valueOf(z.paketRest() != null ? z.paketRest() : 0) : "");
        w.add(String.valueOf(z.einloesungen()));
        w.add(zeit(z.angelegt()));
        w.add(zeit(z.letzterBesuch()));
        w.add(janein(z.werbung(), l));
        w.add(z.werbung() ? zeit(z.werbungAm()) : "");
        w.add(frei(z.sprache()));
        if (ortLabels != null) {
            // Nie gescannt: keine Filiale. Erster Scan ohne Ort ("", siehe
            // streamExportKette): Hauptstandort.
            String filiale = z.ersterBesuch() == null ? ""
                    : z.ortId() == null || z.ortId().isEmpty() ? FILIALE.get(l)[1]
                    : ortLabels.getOrDefault(z.ortId(), "");
            w.add(frei(filiale));
        }
        return w;
    }

    private static void zeile(Writer w, List<String> werte, Format f) {
        try {
            for (int i = 0; i < werte.size(); i++) {
                if (i > 0) w.write(f.trenner());
                w.write(zelle(werte.get(i), f.trenner()));
            }
            w.write("\r\n");
        } catch (IOException e) {
            // Abgebrochener Download: durchreichen, schreibe() packt sie wieder aus.
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Eine Zelle nach RFC 4180: in Anfuehrungszeichen, sobald Trennzeichen,
     * Anfuehrungszeichen oder Zeilenumbruch drinstehen; " wird verdoppelt.
     */
    static String zelle(String wert, char trenner) {
        if (wert == null || wert.isEmpty()) return "";
        boolean quoten = wert.indexOf(trenner) >= 0 || wert.indexOf('"') >= 0
                || wert.indexOf('\n') >= 0 || wert.indexOf('\r') >= 0;
        return quoten ? "\"" + wert.replace("\"", "\"\"") + "\"" : wert;
    }

    /**
     * Freitext entschaerfen: beginnt er mit = + - @ (oder Tab/Wagenruecklauf,
     * die Excel ebenfalls als Formelanfang durchgehen laesst), kommt ein
     * Hochkomma davor. Folge: eine Telefonnummer "+49 ..." steht in Excel als
     * "'+49 ...". Lieber das als eine Formel, die beim Oeffnen ausgefuehrt wird.
     * Nur fuer Werte, die von aussen kommen - eigene Zahlen und Daten nicht.
     */
    static String frei(String wert) {
        if (wert == null || wert.isEmpty()) return "";
        char c = wert.charAt(0);
        if (c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r') return "'" + wert;
        return wert;
    }

    /** PointsMath setzt das Komma; im englischen Format wird es ein Punkt. */
    static String punkte(long punkteX100, Format f) {
        String s = PointsMath.formatiere(punkteX100);
        return f.dezimalKomma() ? s : s.replace(',', '.');
    }

    /** Bewusst nicht ordinal(): ein neuer Kartentyp vorne im Enum verschoebe sonst alle Namen. */
    private static int artIndex(CardType typ) {
        return switch (typ) {
            case STAMP -> 0;
            case POINTS -> 1;
            case MEMBER -> 2;
            case PACKAGE -> 3;
            case BALANCE -> 4;
        };
    }

    private static String zeit(Instant t) {
        return t == null ? "" : ZEIT.format(t);
    }

    private static String janein(boolean ja, String l) {
        return JA_NEIN.get(l)[ja ? 0 : 1];
    }

    // ── Texte ───────────────────────────────────────────────────────────

    private static final Map<String, String[]> KOPF = Map.of(
            "de", new String[]{"Nr.", "Name", "E-Mail", "E-Mail bestätigt", "Telefon",
                    "Geburtstag", "Karte", "Kartenart", "Karte aktiv", "Stempel/Besuche", "Punkte", "Guthaben",
                    "Einlösungen", "Angelegt am", "Letzter Besuch", "Werbe-Einwilligung", "Einwilligung am",
                    "Sprache"},
            "en", new String[]{"No.", "Name", "Email", "Email confirmed", "Phone",
                    "Birthday", "Card", "Card type", "Card active", "Stamps/visits", "Points", "Balance",
                    "Redemptions", "Created", "Last visit", "Marketing consent", "Consent given",
                    "Language"},
            "tr", new String[]{"No", "Ad", "E-posta", "E-posta onaylı", "Telefon",
                    "Doğum günü", "Kart", "Kart türü", "Kart aktif", "Damga/ziyaret", "Puan", "Bakiye",
                    "Kullanımlar", "Oluşturulma", "Son ziyaret", "Pazarlama izni", "İzin tarihi",
                    "Dil"},
            "ar", new String[]{"رقم", "الاسم", "البريد الإلكتروني", "البريد مؤكَّد",
                    "الهاتف", "تاريخ الميلاد", "البطاقة", "نوع البطاقة", "البطاقة مفعّلة", "الأختام/الزيارات",
                    "النقاط", "الرصيد", "مرات الاستبدال", "تاريخ الإنشاء", "آخر زيارة", "الموافقة على الإعلانات",
                    "تاريخ الموافقة", "اللغة"});

    /** Kopf der Filial-Spalte und Name des Hauptstandorts (FilialenService.HAUPT_LABEL). */
    private static final Map<String, String[]> FILIALE = Map.of(
            "de", new String[]{"Filiale (erster Besuch)", FilialenService.HAUPT_LABEL},
            "en", new String[]{"Branch (first visit)", "Main location"},
            "tr", new String[]{"Şube (ilk ziyaret)", "Ana konum"},
            "ar", new String[]{"الفرع (أول زيارة)", "الموقع الرئيسي"});

    private static final Map<String, String[]> JA_NEIN = Map.of(
            "de", new String[]{"ja", "nein"},
            "en", new String[]{"yes", "no"},
            "tr", new String[]{"evet", "hayır"},
            "ar", new String[]{"نعم", "لا"});

    /** Reihenfolge wie artIndex: STAMP, POINTS, MEMBER, PACKAGE, BALANCE. */
    private static final Map<String, String[]> ARTEN = Map.of(
            "de", new String[]{"Stempelkarte", "Punktekarte", "Mitgliedskarte", "10er-Karte", "Guthabenkarte"},
            "en", new String[]{"Stamp card", "Points card", "Membership card", "Package card", "Balance card"},
            "tr", new String[]{"Damga kartı", "Puan kartı", "Üyelik kartı", "Paket kartı", "Bakiye kartı"},
            "ar", new String[]{"بطاقة أختام", "بطاقة نقاط", "بطاقة عضوية", "بطاقة باقة", "بطاقة رصيد"});
}
