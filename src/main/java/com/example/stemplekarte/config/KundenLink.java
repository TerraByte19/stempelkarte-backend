package com.example.stemplekarte.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Die Adresse, die Kunden zu sehen bekommen (QR im Laden, Aufkleber, Mails,
 * Links auf der Wallet-Karte).
 *
 * Ohne eigene Adresse bleibt alles wie bisher: Serveradresse plus
 * "/karte-neu/CARD-...". Ist {@code stempelkarte.kunden-url} gesetzt
 * (Render: APP_KUNDEN_URL, z. B. https://karte.stampit-app.de), stehen in
 * allen Kundenlinks diese Adresse und der kurze Pfad "/CARD-...".
 *
 * Alte Links, gedruckte QR-Codes und Aufkleber laufen weiter: die
 * Serveradresse bleibt erreichbar, und "/karte-neu/..." bleibt bestehen.
 * Technische Adressen (Apple-Wallet-Webdienst, Pass-Download) bleiben
 * absichtlich auf der Serveradresse - bestehende Karten haengen daran.
 *
 * Statisch, weil die Links an vielen Stellen entstehen (Dienste, Pass,
 * Google-Objekt), die ihre Serveradresse schon selbst tragen.
 */
@Component
public class KundenLink {

    private static final Logger log = LoggerFactory.getLogger(KundenLink.class);

    private static volatile String eigene = null;

    public KundenLink(@Value("${stempelkarte.kunden-url:}") String kundenUrl) {
        setze(kundenUrl);
        log.info("[KUNDENLINK] Kundenadresse: {}", eigene == null ? "(Serveradresse)" : eigene);
    }

    /** Eigene Kundenadresse setzen; null oder leer = keine. Nur http(s), ohne Schraegstrich am Ende. */
    public static void setze(String kundenUrl) {
        String u = kundenUrl == null ? "" : kundenUrl.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        eigene = u.matches("https?://[A-Za-z0-9.-]+(:\\d+)?") ? u : null;
    }

    public static boolean aktiv() {
        return eigene != null;
    }

    /** Anfang aller Kundenlinks: die eigene Adresse, sonst die Serveradresse. */
    public static String basis(String baseUrl) {
        return eigene != null ? eigene : baseUrl;
    }

    /** Pfad der Anmeldeseite einer Karte auf dem Server selbst (fuer Links innerhalb der Seite). */
    public static String anmeldePfad(String cardId) {
        return eigene != null && kurzMoeglich(cardId) ? "/" + cardId : "/karte-neu/" + cardId;
    }

    /** Link zur Anmeldeseite einer Karte, wie ihn der Kunde sieht. */
    public static String anmeldung(String baseUrl, String cardId) {
        return basis(baseUrl) + anmeldePfad(cardId);
    }

    /**
     * Kartenseite eines Kunden ("/karte/CUST-.../CARD-..."), wie sie der
     * Kunde nach der Anmeldung sieht. Die Kunden-ID darin ist der Schluessel
     * zur Karte - der Link gehoert nur dahin, wo der Kunde ihn ohnehin hat
     * (Bestaetigungs-Mail, eigene Wallet-Karte).
     *
     * null, wenn etwas fehlt: lieber kein Link als einer auf "null/karte/...".
     */
    public static String kartenseite(String baseUrl, String customerId, String cardId) {
        String basis = basis(baseUrl);
        if (basis == null || basis.isBlank() || customerId == null || customerId.isBlank()
                || cardId == null || cardId.isBlank()) {
            return null;
        }
        return basis + "/karte/" + customerId + "/" + cardId;
    }

    /**
     * Kartenseite einer Guthabenkarte. Im Pfad steht ihr Seitencode und keine
     * Kennung: wer die Seite oeffnet, kommt an den QR-Code und damit ans Geld.
     */
    public static final String GUTHABEN_PFAD = "/g/karte/";

    /** Wie kartenseite, fuer eine Guthabenkarte. Null, wenn etwas fehlt. */
    public static String guthabenseite(String baseUrl, String seitenCode) {
        String basis = basis(baseUrl);
        if (basis == null || basis.isBlank() || seitenCode == null || seitenCode.isBlank()) return null;
        return basis + GUTHABEN_PFAD + seitenCode;
    }

    /**
     * Adresse fuer den NFC-Tag am Tresen. Muss auf der Kundenadresse liegen:
     * das Handy schickt das Kunden-Cookie nur an die Adresse, auf der der
     * Kunde sich angemeldet hat.
     */
    public static String nfc(String baseUrl, String token) {
        return basis(baseUrl) + "/t/" + token;
    }

    /**
     * Adresse hinter dem wechselnden QR-Code des Scan-Displays (Selbst-Scan).
     * Wie beim NFC-Tag auf der Kundenadresse: nur dorthin schickt das Handy
     * das Kunden-Cookie.
     */
    public static String selbstScan(String baseUrl, String code) {
        return basis(baseUrl) + "/s/" + code;
    }

    /**
     * Wie selbstScan, fuer den kurzen Code (SelbstScanCode.kurz): die ganze
     * Adresse in Grossbuchstaben, z. B. HTTPS://KARTE.STAMPIT-APP.DE/S/ABC...
     * Dann besteht sie nur aus Zeichen des QR-Alphanumerik-Modus (5,5 statt
     * 8 Bit je Zeichen), der Code am Display braucht weniger Module. Schema
     * und Host sind ohnehin egal, der Pfad /S/ ist im SelbstScanController
     * und in der SecurityConfig freigegeben. Hat die Adresse einen Pfad
     * (Serveradresse mit Unterordner), bleibt sie, wie sie ist.
     */
    public static String selbstScanKurz(String baseUrl, String code) {
        String b = basis(baseUrl);
        if (b != null && b.matches("https?://[A-Za-z0-9.-]+(:\\d+)?")) {
            return (b + "/S/" + code).toUpperCase(java.util.Locale.ROOT);
        }
        return b + "/s/" + code;
    }

    /**
     * Kam die Anfrage ueber die Kundenadresse? Ohne eigene Kundenadresse gibt
     * es nur eine Adresse, dann immer ja.
     */
    public static boolean istKundenHost(String host) {
        if (eigene == null) return true;
        if (host == null) return false;
        String ohneSchema = eigene.substring(eigene.indexOf("://") + 3);
        int doppelpunkt = ohneSchema.indexOf(':');
        String eigenerHost = doppelpunkt < 0 ? ohneSchema : ohneSchema.substring(0, doppelpunkt);
        return eigenerHost.equalsIgnoreCase(host);
    }

    /** Der kurze Pfad gilt nur fuer Karten-IDs, die die Kurz-Route auch annimmt. */
    static boolean kurzMoeglich(String cardId) {
        return cardId != null && cardId.matches(KURZ_MUSTER);
    }

    /** Muss zur Route in LandingController und zur Freigabe in SecurityConfig passen. */
    public static final String KURZ_MUSTER = "CARD-[A-Za-z0-9]+";
}
