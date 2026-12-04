package com.example.stemplekarte.service;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CardType;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CustomerCardRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Kundendaten des Ladens als CSV. Der AVV verspricht dem Laden seine Daten
 * "in einem gaengigen Format", auch nach der Kuendigung - deshalb gilt hier
 * keine Testphasen- oder Zahlungssperre (Lesen bleibt erlaubt).
 *
 * <p>Eine Zeile pro Kundenkarte, auch auf ausgeschalteten Karten: es sind
 * die Daten des Ladens, nicht nur die der laufenden Aktion. Bei einer Kette
 * gehoeren alle Kundenkarten dem einen Laden (Filialen sind ShopOrt, keine
 * eigenen Laeden) - der Inhaber bekommt also automatisch alle Filialen.
 *
 * <p>Format fuer Excel: UTF-8 mit BOM (sonst liest Excel Umlaute als
 * Latin-1), Trennzeichen ";" (deutsches Excel erwartet es), CRLF.
 *
 * <p>CSV-Injection: was der Kunde selbst eintippt (Name, Telefon) oder der
 * Laden (Kartenname), kann mit "=" anfangen und waere in Excel eine Formel,
 * etwa =HYPERLINK(...). Solche Zellen bekommen ein fuehrendes Hochkomma.
 */
@Service
public class KundenExportService {

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final DateTimeFormatter ZEIT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(BERLIN);
    static final char TRENNER = ';';
    static final String BOM = "﻿";

    private final CustomerCardRepository karten;

    public KundenExportService(CustomerCardRepository karten) {
        this.karten = karten;
    }

    /** Datei samt Name, fertig zum Ausliefern. */
    public record Datei(String name, byte[] inhalt) {}

    @Transactional(readOnly = true)
    public Datei export(Shop shop, String lang) {
        String text = csv(karten.findExport(shop), lang);
        String name = "stampit-kunden-" + LocalDate.now(BERLIN) + ".csv";
        return new Datei(name, text.getBytes(StandardCharsets.UTF_8));
    }

    // ── Aufbau ──────────────────────────────────────────────────────────

    /** Ganzer Inhalt samt BOM. Sprache nur fuer Kopfzeile und ja/nein, die Daten bleiben wie gespeichert. */
    static String csv(List<CustomerCard> liste, String lang) {
        String l = Texts.norm(lang);
        StringBuilder sb = new StringBuilder(BOM);
        zeile(sb, List.of(KOPF.get(l)));
        for (CustomerCard cc : liste) zeile(sb, werte(cc, l));
        return sb.toString();
    }

    private static List<String> werte(CustomerCard cc, String l) {
        Customer k = cc.getCustomer();
        Card card = cc.getCard();
        CardType typ = card.getType();
        List<String> w = new ArrayList<>();
        w.add(k.getId());
        w.add(cc.getId());
        w.add(frei(k.getName()));
        // Kunde ohne Anmeldung: die erfundene Platzhalter-Adresse gehoert
        // nicht in die Datei, sie sieht aus wie eine echte.
        w.add(frei(k.getEmailAnzeige()));
        w.add(k.isOhneMail() ? "" : janein(k.isEmailConfirmed(), l));
        w.add(frei(cc.getPhone()));
        w.add(cc.getBirthday() != null ? cc.getBirthday().toString() : "");
        w.add(frei(card.getName()));
        w.add(ARTEN.get(l)[artIndex(typ)]);
        w.add(janein(card.isActive(), l));
        // Bei Mitglieds- und 10er-Karte zaehlt "stamps" die Besuche.
        w.add(typ == CardType.POINTS ? "" : String.valueOf(cc.getStamps()));
        w.add(typ == CardType.POINTS ? PointsMath.formatiere(cc.getPointsX100()) : "");
        w.add(typ == CardType.PACKAGE ? String.valueOf(cc.getPaketRest()) : "");
        w.add(String.valueOf(cc.getTotalRewards()));
        w.add(zeit(cc.getCreatedAt()));
        w.add(zeit(cc.getLastVisitAt()));
        w.add(janein(cc.isMarketingConsent(), l));
        w.add(cc.isMarketingConsent() ? zeit(cc.getConsentAt()) : "");
        w.add(frei(k.getLanguage()));
        return w;
    }

    private static void zeile(StringBuilder sb, List<String> werte) {
        for (int i = 0; i < werte.size(); i++) {
            if (i > 0) sb.append(TRENNER);
            sb.append(zelle(werte.get(i)));
        }
        sb.append("\r\n");
    }

    /**
     * Eine Zelle nach RFC 4180: in Anfuehrungszeichen, sobald Trennzeichen,
     * Anfuehrungszeichen oder Zeilenumbruch drinstehen; " wird verdoppelt.
     */
    static String zelle(String wert) {
        if (wert == null || wert.isEmpty()) return "";
        boolean quoten = wert.indexOf(TRENNER) >= 0 || wert.indexOf('"') >= 0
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

    /** Bewusst nicht ordinal(): ein neuer Kartentyp vorne im Enum verschoebe sonst alle Namen. */
    private static int artIndex(CardType typ) {
        return switch (typ) {
            case STAMP -> 0;
            case POINTS -> 1;
            case MEMBER -> 2;
            case PACKAGE -> 3;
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
            "de", new String[]{"Kunden-ID", "Kundenkarten-ID", "Name", "E-Mail", "E-Mail bestätigt", "Telefon",
                    "Geburtstag", "Karte", "Kartenart", "Karte aktiv", "Stempel/Besuche", "Punkte", "Guthaben",
                    "Einlösungen", "Angelegt am", "Letzter Besuch", "Werbe-Einwilligung", "Einwilligung am",
                    "Sprache"},
            "en", new String[]{"Customer ID", "Customer card ID", "Name", "Email", "Email confirmed", "Phone",
                    "Birthday", "Card", "Card type", "Card active", "Stamps/visits", "Points", "Balance",
                    "Redemptions", "Created", "Last visit", "Marketing consent", "Consent given",
                    "Language"},
            "tr", new String[]{"Müşteri ID", "Müşteri kartı ID", "Ad", "E-posta", "E-posta onaylı", "Telefon",
                    "Doğum günü", "Kart", "Kart türü", "Kart aktif", "Damga/ziyaret", "Puan", "Bakiye",
                    "Kullanımlar", "Oluşturulma", "Son ziyaret", "Pazarlama izni", "İzin tarihi",
                    "Dil"},
            "ar", new String[]{"معرّف العميل", "معرّف بطاقة العميل", "الاسم", "البريد الإلكتروني", "البريد مؤكَّد",
                    "الهاتف", "تاريخ الميلاد", "البطاقة", "نوع البطاقة", "البطاقة مفعّلة", "الأختام/الزيارات",
                    "النقاط", "الرصيد", "مرات الاستبدال", "تاريخ الإنشاء", "آخر زيارة", "الموافقة على الإعلانات",
                    "تاريخ الموافقة", "اللغة"});

    private static final Map<String, String[]> JA_NEIN = Map.of(
            "de", new String[]{"ja", "nein"},
            "en", new String[]{"yes", "no"},
            "tr", new String[]{"evet", "hayır"},
            "ar", new String[]{"نعم", "لا"});

    /** Reihenfolge wie artIndex: STAMP, POINTS, MEMBER, PACKAGE. */
    private static final Map<String, String[]> ARTEN = Map.of(
            "de", new String[]{"Stempelkarte", "Punktekarte", "Mitgliedskarte", "10er-Karte"},
            "en", new String[]{"Stamp card", "Points card", "Membership card", "Package card"},
            "tr", new String[]{"Damga kartı", "Puan kartı", "Üyelik kartı", "Paket kartı"},
            "ar", new String[]{"بطاقة أختام", "بطاقة نقاط", "بطاقة عضوية", "بطاقة باقة"});
}
