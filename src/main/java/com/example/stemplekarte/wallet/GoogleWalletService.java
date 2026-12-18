package com.example.stemplekarte.wallet;

import com.example.stemplekarte.i18n.Texts;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.Reward;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.service.Geld;
import com.example.stemplekarte.service.GuthabenMeldung;
import com.example.stemplekarte.service.PointsMath;
import com.example.stemplekarte.service.RewardService;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.services.walletobjects.Walletobjects;
import com.google.api.client.util.Data;
import com.google.api.services.walletobjects.model.*;
import com.google.auth.http.HttpCredentialsAdapter;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;
import io.jsonwebtoken.Jwts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.FileInputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.PrivateKey;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

@Service
public class GoogleWalletService {

    private static final Logger log = LoggerFactory.getLogger(GoogleWalletService.class);
    private static final String SAVE_URL_BASE = "https://pay.google.com/gp/v/save/";
    private static final String SCOPE = "https://www.googleapis.com/auth/wallet_object.issuer";

    private final AppProperties props;
    private final CustomerCardRepository customerCardRepo;
    private final RewardService rewardService;
    private final ServiceAccountCredentials credentials;
    private final Walletobjects walletClient;

    // Altkarten (Merker leer) allein wegen hasUsers = false nicht mehr
    // aktualisieren? Standard aus, bis das am echten Handy geprueft ist:
    // Google beschreibt nicht genau, wann hasUsers stimmt.
    @Value("${stempelkarte.google-altkarten-stoppen.aktiv:false}")
    private boolean altkartenStoppen;

    void altkartenStoppen(boolean an) { this.altkartenStoppen = an; }
    // public: GoogleNamenLauf fragt den Spring-Proxy (wegen @Async), nicht dieses Objekt.
    public boolean altkartenStoppen() { return altkartenStoppen; }

    // Rueckmeldung von Google bei Speichern/Loeschen (GoogleRueckmeldung):
    // callbackOptions.url an jede Klasse schreiben, die hier angelegt oder
    // aktualisiert wird. Standard aus - GOOGLE_RUECKMELDUNG_AKTIV=true schaltet
    // es ein (application.yml). Bestehende Klassen: rueckmeldungNachziehen.
    @Value("${stempelkarte.google-rueckmeldung.aktiv:false}")
    private boolean rueckmeldungAktiv;

    void rueckmeldungAktiv(boolean an) { this.rueckmeldungAktiv = an; }
    public boolean rueckmeldungAktiv() { return rueckmeldungAktiv; }

    /** Adresse, an die Google Speichern/Loeschen meldet (GoogleRueckmeldungController). */
    public static String rueckmeldungsUrl(String baseUrl) {
        return baseUrl + GoogleRueckmeldung.PFAD;
    }

    /**
     * callbackOptions fuer eine Klasse, oder null: Schalter aus, Adresse nicht
     * https (Google verlangt https), oder Testkarten-Klasse aus dem Editor
     * (deren Objekte sind keine Kundenkarten).
     */
    CallbackOptions rueckmeldungFuer(Card card, String classId) {
        if (!rueckmeldungAktiv || !isHttps(props.baseUrl())) return null;
        if (classId.equals(vorschauClassIdFor(card))) return null;
        return new CallbackOptions().setUrl(rueckmeldungsUrl(props.baseUrl()));
    }

    /** Ergebnis von rueckmeldungNachziehen: Anzahl Klassen je Ausgang. */
    public record Nachzug(int aktualisiert, int ohneKlasse, int fehler) {}

    /** Die Google-Klassen dieser Karten, jede einmal (ohne Testkarten-Klassen). */
    public List<String> klassenVon(List<Card> karten) {
        return karten.stream().map(this::classIdFor).distinct().toList();
    }

    /**
     * Wirft, wenn rueckmeldungNachziehen nicht laufen kann - der Admin soll
     * das sofort sehen, nicht erst im Log.
     */
    public void rueckmeldungNachziehenPruefen() {
        if (!istBereit()) throw new IllegalStateException("Google Wallet ist auf dem Server nicht eingerichtet.");
        if (!rueckmeldungAktiv) throw new IllegalStateException("GOOGLE_RUECKMELDUNG_AKTIV ist aus.");
        if (!isHttps(props.baseUrl())) throw new IllegalStateException("APP_BASE_URL ist kein https.");
    }

    /**
     * Schreibt callbackOptions an bestehende Klassen (Admin-Endpunkt, nur
     * bei eingeschaltetem Schalter). Klassen, die es bei Google noch nicht
     * gibt, werden NICHT angelegt - die bekommen die Adresse beim ersten
     * Anlegen (createOrUpdateClass). Je Klasse ein get und ein patch mit nur
     * callbackOptions; Design und Texte bleiben, wie sie sind. Hoechstens 5
     * Anfragen je Sekunde (GoogleTakt). Fehlergruende nur als Status (die
     * Klasse koennte eine Guthabenkarte sein, siehe grund).
     */
    public Nachzug rueckmeldungNachziehen(List<String> klassen, GoogleTakt takt) {
        rueckmeldungNachziehenPruefen();
        CallbackOptions ziel = new CallbackOptions().setUrl(rueckmeldungsUrl(props.baseUrl()));
        int aktualisiert = 0, ohneKlasse = 0, fehler = 0;
        for (String classId : klassen) {
            try {
                takt.warte();
                walletClient.loyaltyclass().get(classId).execute();
                takt.warte();
                walletClient.loyaltyclass().patch(classId, new LoyaltyClass()
                        .setId(classId)
                        .setReviewStatus("underReview")
                        .setCallbackOptions(ziel))
                        .execute();
                aktualisiert++;
            } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
                if (e.getStatusCode() == 404) {
                    ohneKlasse++;
                } else {
                    fehler++;
                    log.warn("[GOOGLE-RUECKMELDUNG] Nachziehen abgelehnt: {} grund={}", classId, grund((Card) null, e));
                }
            } catch (Exception e) {
                fehler++;
                log.warn("[GOOGLE-RUECKMELDUNG] Nachziehen fehlgeschlagen: {} grund={}", classId, grund((Card) null, e));
            }
        }
        log.info("[GOOGLE-RUECKMELDUNG] Nachziehen fertig: aktualisiert={} ohneKlasse={} fehler={}",
                aktualisiert, ohneKlasse, fehler);
        return new Nachzug(aktualisiert, ohneKlasse, fehler);
    }

    private final java.util.concurrent.atomic.AtomicBoolean nachzugLaeuft = new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * rueckmeldungNachziehen neben dem Request (bei 5 Anfragen je Sekunde
     * dauert das bei vielen Laeden laenger, als ein Aufruf warten darf).
     * Ergebnis steht im Log "[GOOGLE-RUECKMELDUNG] Nachziehen fertig".
     * false = es laeuft schon einer.
     */
    public boolean rueckmeldungNachziehenImHintergrund(List<String> klassen, GoogleTakt takt) {
        rueckmeldungNachziehenPruefen();
        if (nachzugLaeuft.get()) return false;
        GoogleTakt.imHintergrund("google-rueckmeldung-nachziehen", nachzugLaeuft,
                () -> rueckmeldungNachziehen(klassen, takt));
        return true;
    }

    // Wegen des zweiten Konstruktors (Tests) muss Spring hier gesagt werden, welcher gilt.
    @Autowired
    public GoogleWalletService(AppProperties props, CustomerCardRepository customerCardRepo,
                               RewardService rewardService) {
        this.rewardService = rewardService;
        this.props = props;
        this.customerCardRepo = customerCardRepo;
        this.credentials = loadCredentials();
        this.walletClient = buildWalletClient();
    }

    /** Fuer Tests: eigener Client statt Schluesseldatei. */
    GoogleWalletService(AppProperties props, CustomerCardRepository customerCardRepo,
                        RewardService rewardService, ServiceAccountCredentials credentials,
                        Walletobjects walletClient) {
        this.rewardService = rewardService;
        this.props = props;
        this.customerCardRepo = customerCardRepo;
        this.credentials = credentials;
        this.walletClient = walletClient;
    }

    private ServiceAccountCredentials loadCredentials() {
        try (var fis = new FileInputStream(props.google().serviceAccountPath())) {
            return (ServiceAccountCredentials) GoogleCredentials
                    .fromStream(fis)
                    .createScoped(List.of(SCOPE));
        } catch (Exception e) {
            log.warn("Google Service Account nicht geladen: {}", e.getMessage());
            return null;
        }
    }

    private Walletobjects buildWalletClient() {
        if (credentials == null) return null;
        try {
            return new Walletobjects.Builder(
                    GoogleNetHttpTransport.newTrustedTransport(),
                    GsonFactory.getDefaultInstance(),
                    new HttpCredentialsAdapter(credentials))
                    .setApplicationName("Stempelkarte")
                    .build();
        } catch (Exception e) {
            log.warn("Google Wallet Client konnte nicht erstellt werden: {}", e.getMessage());
            return null;
        }
    }

    // Stand der Guthabenkarten. Optional, damit Tests den Dienst ohne
    // Datenbank bauen koennen.
    @Autowired(required = false)
    private GuthabenWallet guthabenWallet;

    /** Nur fuer Tests. */
    void guthabenWallet(GuthabenWallet g) { this.guthabenWallet = g; }

    // Guthaben: Stand lesen und zu Google schicken darf je Karte nur einer zur
    // Zeit. Zwei Buchungen kurz nacheinander (aufladen, gleich bezahlen) laufen
    // hier in zwei Threads; ueberholte der zweite den ersten, bliebe auf dem
    // Handy der alte Stand stehen.
    private final Object[] guthabenSperren = java.util.stream.Stream.generate(Object::new).limit(64).toArray();

    private Object sperreFuer(CustomerCard cc) {
        return cc.getCard().isBalance()
                ? guthabenSperren[Math.floorMod(cc.getId().hashCode(), guthabenSperren.length)] : new Object();
    }

    private String classIdFor(Shop shop) {
        return klassenId(props.google().issuerId(), shop);
    }

    static String klassenId(String issuerId, Shop shop) {
        return issuerId + ".shop_" + shop.getId().replace("-", "_");
    }

    /**
     * Guthabenkarten haben eine eigene Klasse. Die Laden-Klasse teilen sich
     * alle uebrigen Karten des Ladens, und jedes Update schreibt Name und
     * Farben neu hinein: nach einer Abbuchung hiesse sonst bei allen Kunden
     * auch die Stempelkarte "Guthaben".
     */
    private String classIdFor(Card card) {
        return klassenId(props.google().issuerId(), card);
    }

    /** Klasse einer Karte bei Google, auch fuer GoogleRueckmeldung (ohne diesen Dienst). */
    static String klassenId(String issuerId, Card card) {
        return card.isBalance()
                ? issuerId + ".guthaben_" + card.getId().replace("-", "_")
                : klassenId(issuerId, card.getShop());
    }

    /**
     * Fehlergrund fuers Log. Googles Fehlertext kann das abgelehnte Feld
     * zitieren - bei der Guthabenkarte waere das die private Nachricht. Den
     * vollen Text gibt es deshalb nur, wenn die Karte sicher keine
     * Guthabenkarte ist; ist die Karte unbekannt (null), nur Status oder
     * Fehlerart. Jede Fehlerzeile in dieser Klasse geht hier durch.
     */
    private static String grund(CustomerCard cc, Exception e) {
        return grund(cc == null ? null : cc.getCard(), e);
    }

    static String grund(Card card, Exception e) {
        if (card != null && !card.isBalance()) return e.getMessage();
        return (e instanceof com.google.api.client.http.HttpResponseException h
                ? "HTTP " + h.getStatusCode() : e.getClass().getSimpleName()) + sichereDetails(e);
    }

    // Nur was wie ein Bezeichner aussieht: keine Leerzeichen, kein Freitext.
    private static final java.util.regex.Pattern BEZEICHNER =
            java.util.regex.Pattern.compile("[A-Za-z0-9_.\\[\\]-]{1,80}");

    /**
     * Die maschinenlesbaren Teile aus Googles Fehlerantwort: status, reason
     * und der Feldpfad (location, parameter). Nie message oder description -
     * die zitieren den abgelehnten Wert. Vorher stand bei der Guthabenkarte
     * nur "HTTP 400" im Log; dass programLogo fehlte, war so nicht zu sehen.
     * Was nicht wie ein Bezeichner aussieht, faellt weg.
     */
    static String sichereDetails(Exception e) {
        if (!(e instanceof com.google.api.client.googleapis.json.GoogleJsonResponseException g)
                || g.getDetails() == null) return "";
        var d = g.getDetails();
        java.util.LinkedHashSet<String> teile = new java.util.LinkedHashSet<>();
        if (d.get("status") instanceof String st) teil(teile, "status", st);
        if (d.getErrors() != null) {
            for (var i : d.getErrors()) {
                teil(teile, "reason", i.getReason());
                teil(teile, "feld", i.getLocation());
            }
        }
        if (d.getDetails() != null) {
            for (var x : d.getDetails()) {
                teil(teile, "reason", x.getReason());
                if (x.getParameterViolations() != null) {
                    for (var v : x.getParameterViolations()) teil(teile, "feld", v.getParameter());
                }
            }
        }
        return teile.isEmpty() ? "" : " " + String.join(" ", teile);
    }

    private static void teil(java.util.Set<String> teile, String name, String wert) {
        if (wert != null && BEZEICHNER.matcher(wert).matches()) teile.add(name + "=" + wert);
    }

    private String objectIdFor(CustomerCard cc) {
        return objectIdFor(cc.getId());
    }

    private String objectIdFor(String customerCardId) {
        return objektId(props.google().issuerId(), customerCardId);
    }

    /** Objekt einer Kundenkarte bei Google, auch fuer GoogleRueckmeldung. */
    static String objektId(String issuerId, String customerCardId) {
        return issuerId + "." + customerCardId.replace("-", "_");
    }

    /** ACTIVE, solange die Karte beim Laden aktiv ist, sonst EXPIRED. */
    static String objektZustand(Card card) {
        return card == null || card.isActive() ? "ACTIVE" : "EXPIRED";
    }

    /**
     * Was leereGeloeschtes getan hat. FEHLER = nur dieses Objekt,
     * NICHT_ERREICHBAR = Google insgesamt (Netz, Anmeldung, zu viele Anfragen).
     */
    public enum Leerung { GELEERT, NICHTS_ZU_TUN, FEHLER, NICHT_ERREICHBAR }

    private static boolean nichtErreichbar(int status) {
        return status == 401 || status == 403 || status == 429 || status >= 500;
    }

    /**
     * Kundenkarte geloescht: bei Google bleibt nur eine abgelaufene Huelle.
     *
     * update statt patch: "any fields not included in the request will be
     * cleared" (Google-Doku, Updates). Pflicht sind nur id, classId und state.
     * So verschwindet alles vom Kunden - Name, Kontonummer, Stand, QR-Code,
     * der Link mit der Kunden-ID, Texte und Nachrichten -, auch ein Feld, das
     * ein frueherer Stand geschrieben hat und das hier niemand mehr kennt.
     *
     * Legt nie etwas an (404 = es gibt keins). Wirft nur, wenn takt abbricht.
     * Loggt keine IDs: die Karte ist geloescht.
     *
     * @param takt vor jeder Anfrage aufgerufen (GoogleTakt)
     */
    public Leerung leereGeloeschtes(String customerCardId, Runnable takt) {
        if (!istBereit()) return Leerung.NICHT_ERREICHBAR;
        String objectId = objectIdFor(customerCardId);
        takt.run();
        try {
            LoyaltyObject da = walletClient.loyaltyobject().get(objectId).execute();
            if (istLeer(da) && "EXPIRED".equalsIgnoreCase(da.getState())) return Leerung.NICHTS_ZU_TUN;
            takt.run();
            LoyaltyObject danach = walletClient.loyaltyobject().update(objectId, new LoyaltyObject()
                    .setId(objectId).setClassId(da.getClassId()).setState("EXPIRED")).execute();
            if (!istLeer(danach)) {
                log.warn("Google Wallet: geloeschte Karte nicht leer, Google hat Felder behalten");
                return Leerung.FEHLER;
            }
            return Leerung.GELEERT;
        } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
            if (e.getStatusCode() == 404) return Leerung.NICHTS_ZU_TUN;
            log.warn("Google Wallet: geloeschte Karte nicht geleert ({})", e.getStatusCode());
            return nichtErreichbar(e.getStatusCode()) ? Leerung.NICHT_ERREICHBAR : Leerung.FEHLER;
        } catch (java.io.IOException e) {
            log.warn("Google Wallet: geloeschte Karte nicht geleert: {}", e.getClass().getSimpleName());
            return Leerung.NICHT_ERREICHBAR;
        }
    }

    /** Steht im Objekt nichts mehr vom Kunden? Leere Huellen (Feld da, Inhalt weg) zaehlen als leer. */
    private static boolean istLeer(LoyaltyObject o) {
        return leer(o.getAccountName()) && leer(o.getAccountId())
                && (o.getBarcode() == null || leer(o.getBarcode().getValue()))
                && leer(o.getLoyaltyPoints()) && leer(o.getSecondaryLoyaltyPoints())
                && (o.getLinksModuleData() == null || leer(o.getLinksModuleData().getUris()))
                && leer(o.getTextModulesData()) && leer(o.getMessages());
    }

    private static boolean leer(LoyaltyPoints p) {
        return p == null || p.getBalance() == null || leer(p.getBalance().getString());
    }

    private static boolean leer(List<?> liste) {
        return liste == null || liste.isEmpty();
    }

    private static boolean leer(String s) {
        return s == null || s.isBlank();
    }

    /** Was leereNamenOhneNutzer vorgefunden oder getan hat. */
    public enum NamenErgebnis { GELEERT, GELEERT_JETZT_MIT_NUTZER, OHNE_NAME, MIT_NUTZER, OHNE_ANGABE, KEIN_OBJEKT,
        FEHLER, NICHT_ERREICHBAR }

    /**
     * Altobjekt ohne Nutzer: nur den Namen loeschen (GoogleNamenLauf). Nur bei
     * ausdruecklichem hasUsers = false; legt nie etwas an. Patch mit null
     * loescht ein Feld ("To delete a field, specify the field and set it to
     * null", Java-Client: Data.NULL_STRING). Loggt keine IDs.
     */
    public NamenErgebnis leereNamenOhneNutzer(String customerCardId, Runnable takt) {
        if (!istBereit()) return NamenErgebnis.NICHT_ERREICHBAR;
        String objectId = objectIdFor(customerCardId);
        takt.run();
        try {
            LoyaltyObject da = walletClient.loyaltyobject().get(objectId).execute();
            if (da.getHasUsers() == null) return NamenErgebnis.OHNE_ANGABE;
            if (da.getHasUsers()) return NamenErgebnis.MIT_NUTZER;
            if (leer(da.getAccountName())) return NamenErgebnis.OHNE_NAME;
            takt.run();
            LoyaltyObject danach = walletClient.loyaltyobject()
                    .patch(objectId, new LoyaltyObject().setAccountName(Data.NULL_STRING)).execute();
            if (!leer(danach.getAccountName())) {
                log.warn("Google Wallet: Name im Altobjekt nicht geleert, Google hat ihn behalten");
                return NamenErgebnis.FEHLER;
            }
            return Boolean.TRUE.equals(danach.getHasUsers())
                    ? NamenErgebnis.GELEERT_JETZT_MIT_NUTZER : NamenErgebnis.GELEERT;
        } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
            if (e.getStatusCode() == 404) return NamenErgebnis.KEIN_OBJEKT;
            log.warn("Google Wallet: Name im Altobjekt nicht geleert ({})", e.getStatusCode());
            return nichtErreichbar(e.getStatusCode()) ? NamenErgebnis.NICHT_ERREICHBAR : NamenErgebnis.FEHLER;
        } catch (java.io.IOException e) {
            log.warn("Google Wallet: Name im Altobjekt nicht geleert: {}", e.getClass().getSimpleName());
            return NamenErgebnis.NICHT_ERREICHBAR;
        }
    }

    /**
     * Karte vom Laden deaktiviert (WalletEntwertung): das Objekt bei Google auf
     * EXPIRED setzen. Google Wallet schiebt die Karte dann zu den abgelaufenen
     * Karten. Nur der Zustand wird gepatcht (so Googles eigenes Beispiel zum
     * Ablaufen lassen), die Kundenkarte gibt es ja noch. Ist sie geloescht:
     * {@link #leereGeloeschtes}.
     *
     * Bestmoeglich: 404 ist der Normalfall (Kunde hatte die Karte nie in
     * Google Wallet), alles andere wird geloggt. Wirft nie.
     *
     * @return true, wenn Google den Zustand angenommen hat
     */
    public boolean entwerteObjekt(String customerCardId) {
        if (credentials == null || walletClient == null || customerCardId == null) return false;
        String objectId = objectIdFor(customerCardId);
        try {
            walletClient.loyaltyobject().patch(objectId, new LoyaltyObject().setState("EXPIRED")).execute();
            log.info("Google Wallet Objekt abgelaufen gesetzt: {}", objectId);
            return true;
        } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
            if (e.getStatusCode() != 404) {
                log.warn("Google Wallet Objekt nicht abgelaufen gesetzt ({}): {}", e.getStatusCode(), objectId);
            }
        } catch (Exception e) {
            log.warn("Google Wallet Objekt nicht abgelaufen gesetzt: {} grund={}", objectId, grund((Card) null, e));
        }
        return false;
    }

    /** Ist Google Wallet eingerichtet? Sonst zeigen die Kartenseiten keinen Knopf. */
    public boolean istBereit() {
        return credentials != null && walletClient != null;
    }

    /**
     * Ziel des Knopfs "Zu Google Wallet": unser Server
     * (CustomerController#googleWallet), der erst beim Druecken das Objekt bei
     * Google anlegt und dann weiterleitet. Frueher stand hier der fertige
     * Google-Link, dafuer musste jeder Kunde schon beim Anzeigen der Seite zu
     * Google - auch mit iPhone. Wie der Apple-Pass auf der Serveradresse.
     */
    public static String holLink(String baseUrl, String customerId, String cardId) {
        return baseUrl + "/api/customer/" + customerId + "/card/" + cardId + "/google-wallet";
    }

    /**
     * Kann Google diese Karte kennen? Nein nur, wenn der Kunde nie "Zu Google
     * Wallet" gedrueckt hat. Karten von vor diesem Merker (null): ja.
     */
    static boolean kannBeiGoogleSein(CustomerCard cc) {
        return !Boolean.FALSE.equals(cc.getGoogleGeholt());
    }

    /**
     * Liegt die Karte in einem Google Wallet? Nur dann bekommt Google neue
     * Daten. Frueher wurde fuer jeden Kunden ein Objekt angelegt, auch fuer
     * iPhones; diese Altobjekte lassen sich nicht loeschen (Google kennt kein
     * delete) und bekommen hier nur nichts Neues mehr (Namen: GoogleNamenLauf).
     *
     * Wer den Knopf gedrueckt hat (Merker ja), bekommt immer Updates, egal was
     * hasUsers sagt: meldete Google dort faelschlich false, stuende eine
     * echte Android-Karte still. Wer drueckt und nie speichert, bleibt dafuer
     * bis zur Loeschung mit Namen bei Google.
     *
     * hasUsers setzt Google selbst ("Indicates if the object has users",
     * Referenz loyaltyobject). Nur ein ausdrueckliches false zaehlt: fehlt das
     * Feld oder klappt die Abfrage nicht, wird aktualisiert - lieber ein
     * Update zu viel als eine Android-Karte, die stehen bleibt.
     *
     * Altkarten (Merker leer) haben nur hasUsers als Hinweis. Solange
     * GOOGLE_ALTKARTEN_STOPPEN_AKTIV aus ist, werden sie deshalb immer
     * aktualisiert, wenn das Objekt existiert; der Wert steht nur im Log.
     */
    /**
     * Liegt die Karte gerade in einem Google Wallet? Fragt Google (hasUsers)
     * fuer den Wallet-Knopf nach dem Stempel. Test 18.12.: hasUsers springt
     * beim Loeschen sofort auf false (20:15 true, 20:16 nach Loeschen false).
     * Leer = unbekannt (Google nicht bereit, Fehler, kein Wert): dann
     * entscheidet der Aufrufer wie bisher.
     */
    public java.util.Optional<Boolean> hatNutzer(CustomerCard cc) {
        if (!istBereit() || cc == null) return java.util.Optional.empty();
        if (!kannBeiGoogleSein(cc)) return java.util.Optional.of(false);
        String objectId = objectIdFor(cc);
        try {
            LoyaltyObject objekt = walletClient.loyaltyobject().get(objectId).execute();
            log.info("[GOOGLE-NUTZER] knopf {} hasUsers={}", objectId, objekt.getHasUsers());
            return java.util.Optional.ofNullable(objekt.getHasUsers());
        } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
            if (e.getStatusCode() == 404) return java.util.Optional.of(false);
            log.warn("[GOOGLE-NUTZER] knopf {} Abfrage abgelehnt ({})", objectId, e.getStatusCode());
            return java.util.Optional.empty();
        } catch (Exception e) {
            log.warn("[GOOGLE-NUTZER] knopf {} Abfrage fehlgeschlagen: {}", objectId, e.toString());
            return java.util.Optional.empty();
        }
    }

    private boolean liegtInGoogleWallet(CustomerCard cc) {
        if (!kannBeiGoogleSein(cc)) return false;
        String objectId = objectIdFor(cc);
        try {
            LoyaltyObject objekt = walletClient.loyaltyobject().get(objectId).execute();
            boolean altkarte = cc.getGoogleGeholt() == null;
            log.info("[GOOGLE-NUTZER] {} hasUsers={} altkarte={}", objectId, objekt.getHasUsers(), altkarte);
            if (!Boolean.FALSE.equals(objekt.getHasUsers())) return true;
            // Google hat selbst "gespeichert" gemeldet (GoogleRueckmeldung):
            // dann liegt sie in einem Wallet, egal was hasUsers sagt. Nur das
            // ja zaehlt hier - ein "geloescht" stoppt keine Updates, weil eine
            // verpasste spaetere Speicher-Meldung die Karte sonst stilllegte.
            if (Boolean.TRUE.equals(cc.getGoogleGespeichert())) return true;
            if (!altkarte || !altkartenStoppen) return true;
            log.info("Google Wallet: {} liegt in keinem Wallet (hasUsers=false), kein Update", objectId);
            return false;
        } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
            if (e.getStatusCode() == 404) return false;
            log.warn("Google Wallet Abfrage abgelehnt ({}), aktualisiere trotzdem: {}", e.getStatusCode(), objectId);
            return true;
        } catch (Exception e) {
            log.warn("Google Wallet Abfrage fehlgeschlagen, aktualisiere trotzdem: {} grund={}", objectId, grund(cc, e));
            return true;
        }
    }

    /**
     * Kunde hat "Zu Google Wallet" gedrueckt: Objekt mit dem heutigen Stand
     * anlegen oder auffrischen und den Speichern-Link liefern. Nur von dort
     * aufrufen, nie beim Anzeigen einer Seite - hier gehen Daten an Google.
     */
    public String generateSaveUrl(CustomerCard karte) {
        if (!istBereit()) {
            throw new IllegalStateException("Google Service Account nicht konfiguriert.");
        }

        // Erst merken, dann frisch laden: ein Stempel, der genau jetzt gebucht
        // wird, steht entweder schon im geladenen Stand oder sieht den Merker
        // und schickt sein Update selbst.
        customerCardRepo.googleGeholt(karte.getId());
        // Gerade geloescht: nichts mehr zu Google schicken.
        CustomerCard cc = customerCardRepo.findById(karte.getId())
                .orElseThrow(() -> new NoSuchElementException("Karte nicht gefunden"));

        String classId = classIdFor(cc.getCard());
        String objectId = objectIdFor(cc);

        // Welcher Schritt scheiterte, steht mit im Log: Klasse (Design des
        // Ladens) oder Objekt (die Kundenkarte).
        String schritt = "klasse";
        try {
            createOrUpdateClass(cc.getCard(), classId);
            schritt = "objekt";
            createOrUpdateObject(cc, classId, objectId);
        } catch (Exception e) {
            log.error("Google Wallet Fehler im Lifecycle: {} schritt={}", grund(cc, e), schritt);
        }

        return saveLink(objectId, classId);
    }

    /** Der signierte "Zu Google Wallet"-Link fuer ein Objekt (nur id und classId). */
    private String saveLink(String objectId, String classId) {
        PrivateKey privateKey = credentials.getPrivateKey();

        Map<String, Object> loyaltyObject = Map.of(
                "id", objectId,
                "classId", classId
        );
        Map<String, Object> payload = Map.of(
                "loyaltyObjects", List.of(loyaltyObject)
        );

        return SAVE_URL_BASE + Jwts.builder()
                .issuer(credentials.getClientEmail())
                .audience().single("google")
                .claim("typ", "savetowallet")
                .claim("origins", List.of(
                        "https://stempelkarte-backend.onrender.com",
                        "https://stempelkarte-frontend.vercel.app",
                        "https://stampit-app.de",
                        "https://www.stampit-app.de"
                ))
                .claim("payload", payload)
                .issuedAt(new Date())
                .signWith(privateKey, Jwts.SIG.RS256)
                .compact();
    }

    /**
     * Klasse der Testkarte aus dem Karten-Editor (WalletVorschau): eine eigene
     * je Karte, nie die Laden-Klasse "shop_...". Die teilen sich alle echten
     * Karten des Ladens - ein ungespeichertes Design daran stuende sofort bei
     * jedem Kunden. Klassen lassen sich bei Google nicht loeschen; es bleibt
     * also eine kleine Klasse je Karte, die nur Testkarten tragen.
     */
    String vorschauClassIdFor(Card card) {
        return props.google().issuerId() + ".vorschau_" + card.getId().replace("-", "_");
    }

    /**
     * Testkarte aus dem Karten-Editor fuer Google Wallet: eigene Klasse
     * (vorschauClassIdFor) mit dem Design aus dem Editor, eigenes Objekt
     * "VORSCHAU_<karte>", dann der Speichern-Link.
     *
     * Beruehrt nichts Echtes: keine Laden-Klasse, keine Kundenkarte, nicht
     * den Merker google_geholt und nicht GOOGLE_ALTKARTEN_STOPPEN_AKTIV - hier
     * wird nichts gelesen oder gespeichert. Fehler gehen an den Aufrufer
     * (der Laden sieht sie sofort), statt wie beim Kunden nur im Log.
     */
    public String vorschauSaveUrl(CustomerCard vorschau) {
        if (!istBereit()) {
            throw new IllegalStateException("Google Wallet ist auf dem Server gerade nicht eingerichtet.");
        }
        if (vorschau == null || !vorschau.istVorschau()) {
            throw new IllegalArgumentException("Keine Testkarte");
        }
        String classId = vorschauClassIdFor(vorschau.getCard());
        String objectId = objectIdFor(vorschau);
        try {
            createOrUpdateClass(vorschau.getCard(), classId);
            createOrUpdateObject(vorschau, classId, objectId);
        } catch (Exception e) {
            log.warn("[GOOGLE] VORSCHAU-FEHLER klasse={} objekt={} grund={}", classId, objectId, grund(vorschau, e));
            throw new IllegalStateException("Google Wallet hat die Testkarte gerade nicht angenommen. Bitte gleich noch einmal.");
        }
        return saveLink(objectId, classId);
    }

    /**
     * Was der Kunde nach einem Update als Mitteilung sieht. Google meldet
     * geaenderte Felder nur mit eigenem Text ("Points hat sich veraendert");
     * einen eigenen Text gibt es nur ueber addMessage.
     */
    public enum Meldung { KEINE, STEMPEL, VOLL, PUNKTE, BESUCH, PAKET, AUFGELADEN }

    @Async
    @Transactional
    public void notifyUpdate(String customerCardId) {
        notifyUpdateIntern(customerCardId, null, cc -> null);
    }

    @Async
    @Transactional
    public void notifyUpdate(String customerCardId, Meldung meldung) {
        boolean still = meldung == null || meldung == Meldung.KEINE;
        notifyUpdateIntern(customerCardId, still ? null : meldung.name(), cc -> still ? null : meldungText(cc, meldung));
    }

    /**
     * Nach einer Guthaben-Buchung: neuer Stand, dazu die Mitteilung mit dem
     * Betrag. Betrag und Stand der Mitteilung kommen aus der Buchung, nicht aus
     * dem Konto - sonst nannten zwei Buchungen kurz nacheinander zweimal
     * denselben Stand. Auf der Karte selbst steht immer der aus dem Konto.
     */
    @Async
    @Transactional
    public void notifyGuthaben(GuthabenMeldung.Aenderung a) {
        notifyUpdateIntern(a.customerCardId(), "GUTHABEN_" + a.art(), cc -> guthabenText(cc, a));
    }

    /** kennung null = nur still aktualisieren. text darf null liefern. */
    private void notifyUpdateIntern(String customerCardId, String kennung,
                                    java.util.function.Function<CustomerCard, String[]> text) {
        if (credentials == null || walletClient == null) return;
        CustomerCard cc = null;
        try {
            cc = customerCardRepo.findById(customerCardId)
                    .orElseThrow(() -> new NoSuchElementException("CustomerCard nicht gefunden: " + customerCardId));
            if (!liegtInGoogleWallet(cc)) return;
            String classId = classIdFor(cc.getCard());
            // Auch die Class aktualisieren, damit Design-Änderungen ankommen
            createOrUpdateClass(cc.getCard(), classId);
            updateObject(cc, classId, objectIdFor(cc));
        } catch (Exception e) {
            log.error("Google Wallet Update Fehler: {} karte={}", grund(cc, e), customerCardId);
            return;
        }
        // Erst nach dem Objekt: die Mitteilung soll nicht vor dem neuen Stand
        // auf dem Handy sein. Eigener try - der Stand ist hier schon bei Google.
        if (kennung != null) meldungSenden(cc, kennung, text.apply(cc));
    }

    /** Header und Text nach einer Guthaben-Buchung, null = nichts zu melden. Statisch fuer den Test. */
    static String[] guthabenText(CustomerCard cc, GuthabenMeldung.Aenderung a) {
        String lang = Texts.sprache(cc.getCustomer(), cc.getCard().getShop());
        String art = switch (a.art()) {
            case AUFLADUNG -> "topup";
            case ABBUCHUNG -> "debit";
            case STORNO -> "reversed";
            case GUTSCHEIN -> null;
        };
        if (art == null) return null;
        // Storno: ein Plus nimmt eine Abbuchung zurueck, ein Minus eine Aufladung.
        String text = !art.equals("reversed") ? art : a.deltaCents() > 0 ? "reversed_debit" : "reversed_topup";
        return new String[]{
                Texts.t(lang, "gw.balance_" + art + "_header", cc.getCard().getShop().getName()),
                Texts.t(lang, "gw.balance_" + text + "_body",
                        Geld.text(lang, Math.abs(a.deltaCents())), Geld.text(lang, a.standCents()))};
    }

    /**
     * Header und Text der Mitteilung. Statisch fuer den Test; null = nichts
     * zu melden.
     */
    static String[] meldungText(CustomerCard cc, Meldung meldung) {
        Card card = cc.getCard();
        String laden = card.getShop().getName();
        String lang = Texts.sprache(cc.getCustomer(), card.getShop());
        return switch (meldung) {
            case STEMPEL -> new String[]{
                    Texts.t(lang, "gw.stamp_header", laden),
                    Texts.t(lang, "gw.stamp_body", Math.min(cc.getStamps(), card.getRewardThreshold()), card.getRewardThreshold())};
            case VOLL -> new String[]{
                    Texts.t(lang, "gw.full_header"),
                    Texts.t(lang, "gw.full_body", card.getRewardText())};
            case PUNKTE -> new String[]{
                    Texts.t(lang, "gw.points_header", laden),
                    Texts.t(lang, "gw.points_body", PointsMath.formatiere(cc.getPointsX100()))};
            case BESUCH -> new String[]{
                    Texts.t(lang, "gw.visit_header", laden),
                    Texts.t(lang, "gw.visit_body", cc.getStamps())};
            case PAKET -> new String[]{
                    Texts.t(lang, "gw.debit_header", laden),
                    cc.getPaketRest() > 0
                            ? com.example.stemplekarte.service.PaketService.restText(lang, card, cc) + "."
                            : Texts.t(lang, "package.used_up")};
            case AUFGELADEN -> new String[]{
                    Texts.t(lang, "gw.loaded_header", laden),
                    Texts.t(lang, "gw.loaded_body", com.example.stemplekarte.service.PaketService.paketText(lang, card), com.example.stemplekarte.service.PaketService.restText(lang, card, cc))};
            case KEINE -> null;
        };
    }

    /**
     * TEXT_AND_NOTIFY: nur damit zeigt Android eine Mitteilung. Die Nachricht
     * verschwindet nach einem Tag wieder aus der Karte, sonst sammelte sich
     * dort bei jedem Stempel eine an. Google laesst hoechstens drei Mitteilungen
     * pro Karte und Tag durch; darueber lehnt es ab - dann bleibt es beim
     * stillen Update, das schon draussen ist.
     */
    private void meldungSenden(CustomerCard cc, String meldung, String[] text) {
        if (text == null) return;
        String objectId = objectIdFor(cc);
        try {
            java.time.Instant jetzt = java.time.Instant.now();
            Message message = new Message()
                    .setHeader(text[0])
                    .setBody(text[1])
                    .setMessageType("TEXT_AND_NOTIFY")
                    .setId(meldung.toLowerCase() + "-" + cc.getId() + "-" + jetzt.toEpochMilli())
                    .setDisplayInterval(new TimeInterval()
                            .setStart(new DateTime().setDate(jetzt.toString()))
                            .setEnd(new DateTime().setDate(jetzt.plus(java.time.Duration.ofDays(1)).toString())));
            walletClient.loyaltyobject()
                    .addmessage(objectId, new AddMessageRequest().setMessage(message))
                    .execute();
            log.info("Google Wallet Mitteilung {} gesendet: {}", meldung, objectId);
        } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
            // 404 = Karte liegt nicht in Google Wallet, Normalfall bei iPhone-Kunden.
            if (e.getStatusCode() != 404) {
                log.warn("Google Wallet Mitteilung {} abgelehnt ({}), Stand ist trotzdem aktuell: {}",
                        meldung, e.getStatusCode(), objectId);
            }
        } catch (Exception e) {
            log.warn("Google Wallet Mitteilung {} fehlgeschlagen: {}", meldung, grund(cc, e));
        }
    }

    /**
     * Sendet eine zusätzliche, eigenständige Benachrichtigung "Karte voll!"
     * an das Gerät — unabhängig vom normalen notifyUpdate() (Stempelstand).
     * Google Wallet zeigt Objekt-Feld-Änderungen NICHT automatisch als
     * Benachrichtigung an (anders als Apples changeMessage), daher der
     * explizite addMessage-Aufruf hier.
     */
    @Async
    @Transactional
    public void notifyCardFull(String customerCardId, String rewardText) {
        if (credentials == null || walletClient == null) return;
        CustomerCard cc = null;
        try {
            cc = customerCardRepo.findById(customerCardId)
                    .orElseThrow(() -> new NoSuchElementException("CustomerCard nicht gefunden: " + customerCardId));
            if (!liegtInGoogleWallet(cc)) return;
            String objectId = objectIdFor(cc);

            String lang = Texts.sprache(cc.getCustomer(), cc.getCard().getShop());
            Message message = new Message()
                    .setHeader(Texts.t(lang, "gw.full_header"))
                    .setBody(Texts.t(lang, "gw.full_body", rewardText))
                    .setMessageType("TEXT")
                    .setId("reward-" + customerCardId + "-" + System.currentTimeMillis());

            walletClient.loyaltyobject()
                    .addmessage(objectId, new AddMessageRequest().setMessage(message))
                    .execute();

            log.info("Google Wallet 'Karte voll'-Benachrichtigung gesendet: {}", objectId);
        } catch (Exception e) {
            log.error("Google Wallet 'Karte voll'-Benachrichtigung Fehler: {} karte={}", grund(cc, e), customerCardId);
        }
    }

    /**
     * "Karte freigeschaltet" nach dem Willkommensgeschenk. Wie notifyCardFull:
     * Google meldet geaenderte Felder nicht von selbst.
     */
    @Async
    @Transactional
    public void notifyFreigeschaltet(String customerCardId) {
        if (credentials == null || walletClient == null) return;
        CustomerCard cc = null;
        try {
            cc = customerCardRepo.findById(customerCardId)
                    .orElseThrow(() -> new NoSuchElementException("CustomerCard nicht gefunden: " + customerCardId));
            if (!liegtInGoogleWallet(cc)) return;
            String objectId = objectIdFor(cc);

            String lang = Texts.sprache(cc.getCustomer(), cc.getCard().getShop());
            Message message = new Message()
                    .setHeader(Texts.t(lang, "gw.unlocked_header"))
                    .setBody(Texts.t(lang, "gw.unlocked_body", cc.getCard().getShop().getName()))
                    .setMessageType("TEXT_AND_NOTIFY")
                    .setId("welcome-" + customerCardId + "-" + System.currentTimeMillis());

            walletClient.loyaltyobject()
                    .addmessage(objectId, new AddMessageRequest().setMessage(message))
                    .execute();
            log.info("Google Wallet 'Freigeschaltet'-Nachricht gesendet: {}", objectId);
        } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
            // 404 = Kunde hat die Karte nie in Google Wallet gelegt. Normalfall.
            if (e.getStatusCode() != 404) {
                log.error("Google Wallet 'Freigeschaltet' Fehler: {} karte={}", grund(cc, e), customerCardId);
            }
        } catch (Exception e) {
            log.error("Google Wallet 'Freigeschaltet' Fehler: {} karte={}", grund(cc, e), customerCardId);
        }
    }

    /**
     * Rueckhol-Nachricht (RueckholService). TEXT_AND_NOTIFY statt TEXT: nur
     * damit zeigt Android eine Benachrichtigung, sonst steht die Nachricht
     * nur still in der Karte. Google laesst davon hoechstens drei pro Tag
     * und Karte durch - eine pro Pause liegt weit darunter.
     */
    @Async
    @Transactional
    public void sendeNachricht(String customerCardId, String titel, String text) {
        sendeNachricht(customerCardId, titel, text, "winback");
    }

    /** kennung: Praefix der Message-ID, damit sich im Log Rueckhol und Kampagne unterscheiden lassen. */
    @Async
    @Transactional
    public void sendeNachricht(String customerCardId, String titel, String text, String kennung) {
        if (credentials == null || walletClient == null) return;
        CustomerCard cc = null;
        try {
            cc = customerCardRepo.findById(customerCardId)
                    .orElseThrow(() -> new NoSuchElementException("CustomerCard nicht gefunden: " + customerCardId));
            if (!liegtInGoogleWallet(cc)) return;
            String objectId = objectIdFor(cc);

            Message message = new Message()
                    .setHeader(titel)
                    .setBody(text)
                    .setMessageType("TEXT_AND_NOTIFY")
                    .setId(kennung + "-" + customerCardId + "-" + System.currentTimeMillis());

            walletClient.loyaltyobject()
                    .addmessage(objectId, new AddMessageRequest().setMessage(message))
                    .execute();
            log.info("Google Wallet Rueckhol-Nachricht gesendet: {}", objectId);
        } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
            // 404 = Kunde hat die Karte nie in Google Wallet gelegt. Normalfall.
            if (e.getStatusCode() != 404) {
                log.error("Google Wallet Rueckhol-Nachricht Fehler: {} karte={}", grund(cc, e), customerCardId);
            }
        } catch (Exception e) {
            log.error("Google Wallet Rueckhol-Nachricht Fehler: {} karte={}", grund(cc, e), customerCardId);
        }
    }

    /**
     * Schreibt das Design (Farbe, Logo, Hero, Name) einer Karte in die
     * Google Wallet Class neu — damit Änderungen aus dem Design-Panel
     * sofort bei allen bereits gespeicherten Karten ankommen.
     */
    @Async
    public void refreshClassForCard(Card card) {
        if (credentials == null || walletClient == null) return;
        try {
            String classId = classIdFor(card);
            createOrUpdateClass(card, classId);
            log.info("Google Wallet Class nach Design-Aenderung aktualisiert: {}", classId);
        } catch (Exception e) {
            log.error("Google Wallet Class Refresh Fehler: {}", grund(card, e));
        }
    }

    private void createOrUpdateClass(Card card, String classId) throws Exception {
        Shop shop = card.getShop();

        String logoUrl = (card.getLogoUrl() != null && !card.getLogoUrl().isBlank()) ? card.getLogoUrl() : shop.getLogoUrl();
        String heroUrl = (card.getHeroImageUrl() != null && !card.getHeroImageUrl().isBlank()) ? card.getHeroImageUrl() : shop.getHeroImageUrl();

        LoyaltyClass lc = new LoyaltyClass()
                .setId(classId)
                .setIssuerName(shop.getName())
                .setProgramName(card.getName())
                .setHexBackgroundColor(GoogleErsatzLogo.farbe(card))
                .setReviewStatus("underReview")
                .setCountryCode("DE");
        CallbackOptions rueckmeldung = rueckmeldungFuer(card, classId);
        if (rueckmeldung != null) lc.setCallbackOptions(rueckmeldung);

        // programLogo ist bei Google Pflicht: ohne lehnt insert die neue
        // Klasse mit 400 ab (siehe GoogleErsatzLogo). Ohne Logo ->
        // Anfangsbuchstaben des Ladens von unserem Server. Ist ein Logo
        // eingetragen, gerade aber nicht erreichbar (4 s Zeitlimit), bleibt
        // es bei einer bestehenden Klasse wie bisher stehen; nur das insert
        // bekommt dann das Ersatz-Logo (unten).
        boolean ohneLogo = logoUrl == null || logoUrl.isBlank();
        if (isImageReachable(logoUrl)) {
            lc.setProgramLogo(bild(logoUrl));
        } else if (ohneLogo) {
            lc.setProgramLogo(bild(GoogleErsatzLogo.url(props.baseUrl(), card)));
        }
        if (isImageReachable(heroUrl)) {
            lc.setHeroImage(new Image().setSourceUri(new ImageUri().setUri(heroUrl)));
        }

        try {
            walletClient.loyaltyclass().get(classId).execute();
            walletClient.loyaltyclass().patch(classId, lc).execute();
            log.info("Google Wallet Class aktualisiert: {}", classId);
        } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
            if (e.getStatusCode() == 404) {
                try {
                    if (lc.getProgramLogo() == null) {
                        lc.setProgramLogo(bild(GoogleErsatzLogo.url(props.baseUrl(), card)));
                    }
                    walletClient.loyaltyclass().insert(lc).execute();
                    log.info("Google Wallet Class erstellt: {}", classId);
                } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException ex) {
                    if (ex.getStatusCode() == 409) {
                        log.warn("Google Wallet Class parallel erstellt (409), wechsle zu Patch: {}", classId);
                        walletClient.loyaltyclass().patch(classId, lc).execute();
                    } else {
                        throw ex;
                    }
                }
            } else if (e.getStatusCode() == 409) {
                log.warn("Google Wallet Class Concurrency Conflict (409) bei Patch: {}", classId);
                walletClient.loyaltyclass().patch(classId, lc).execute();
            } else {
                throw e;
            }
        }
    }

    private static Image bild(String url) {
        return new Image().setSourceUri(new ImageUri().setUri(url));
    }

    /** Der heutige Stand der Kundenkarte als Google-Objekt. */
    private LoyaltyObject objektVon(CustomerCard cc, String classId, String objectId) {
        // Konstanter, kurzer QR-Inhalt "SK:<Kundenkarte>" (QrPayload.fuer), bei
        // der Guthabenkarte ihr geheimer Zahlcode.
        // Alte Karten mit {"cid","cardId"} liest der Scanner weiter.
        String qrValue = GuthabenWallet.qrInhalt(cc, guthabenWallet);

        Card card = cc.getCard();
        String lang = Texts.sprache(cc.getCustomer(), card.getShop());

        LoyaltyPoints haupt;
        LoyaltyPoints neben;
        // Immer gesetzt, auch leer: so wird ein alter Baustein bei einer
        // bestehenden Karte sauber mit nichts ueberschrieben.
        List<TextModuleData> module = new ArrayList<>();

        if (card.isMember()) {
            // Mitgliedskarte: Besuche und "Mitglied seit", kein Ziel.
            String seit = cc.getCreatedAt() != null
                    ? java.time.format.DateTimeFormatter.ofPattern("MM/yyyy")
                            .format(cc.getCreatedAt().atZone(java.time.ZoneId.of("Europe/Berlin")))
                    : "";
            haupt = new LoyaltyPoints()
                    .setLabel(Texts.t(lang, "gw.visits"))
                    .setBalance(new LoyaltyPointsBalance().setString(String.valueOf(cc.getStamps())));
            neben = new LoyaltyPoints()
                    .setLabel(Texts.t(lang, "gw.member_since"))
                    .setBalance(new LoyaltyPointsBalance().setString(seit));
        } else if (card.isPackage()) {
            // 10er-Karte: Rest und Paketgroesse.
            haupt = new LoyaltyPoints()
                    .setLabel(Texts.t(lang, "gw.left"))
                    .setBalance(new LoyaltyPointsBalance().setString(String.valueOf(cc.getPaketRest())));
            neben = new LoyaltyPoints()
                    .setLabel(Texts.t(lang, "gw.package"))
                    .setBalance(new LoyaltyPointsBalance().setString(com.example.stemplekarte.service.PaketService.paketText(lang, card)));
        } else if (card.isBalance()) {
            GuthabenWallet.Stand g = GuthabenWallet.von(cc, guthabenWallet);
            haupt = new LoyaltyPoints()
                    .setLabel(Texts.t(lang, "gw.balance"))
                    .setBalance(new LoyaltyPointsBalance().setString(Geld.text(lang, g.cents())));
            // Abgelaufen aendert nur die Beschriftung, nicht den Zustand des
            // Objekts: als EXPIRED raeumte Google die Karte samt Geld weg.
            neben = new LoyaltyPoints()
                    .setLabel(Texts.t(lang, g.abgelaufen() ? "gw.balance_expired" : "gw.balance_valid"))
                    .setBalance(new LoyaltyPointsBalance().setString(g.datum()));
            guthabenBausteine(module, card, g, lang);
        } else if (card.isPoints()) {
            long stand = cc.getPointsX100();
            List<Reward> katalog = rewardService.list(card);
            Reward ziel = RewardService.naechstesZiel(katalog, stand);

            haupt = new LoyaltyPoints()
                    .setLabel(Texts.t(lang, "gw.points"))
                    .setBalance(new LoyaltyPointsBalance()
                            .setString(PointsMath.formatiere(stand)));

            if (ziel != null) {
                long fehlend = Math.max(0, ziel.getCostPointsX100() - stand);
                neben = new LoyaltyPoints()
                        .setLabel(Texts.t(lang, "gw.next_reward"))
                        .setBalance(new LoyaltyPointsBalance()
                                .setString(fehlend > 0
                                        ? Texts.t(lang, "gw.next_reward_left", ziel.getName(), PointsMath.formatiere(fehlend))
                                        : Texts.t(lang, "gw.next_reward_ready", ziel.getName())));
            } else {
                neben = new LoyaltyPoints()
                        .setLabel(Texts.t(lang, "gw.rewards"))
                        .setBalance(new LoyaltyPointsBalance().setString(Texts.t(lang, "gw.rewards_none")));
            }

            // Der Katalog als Textbaustein - das Gegenstueck zur
            // Pass-Rueckseite bei Apple.
            if (!katalog.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (Reward r : katalog) {
                    boolean bezahlbar = r.getCostPointsX100() <= stand;
                    sb.append(bezahlbar ? "\u2713 " : "\u00b7 ")
                      .append(r.getName()).append(" - ")
                      .append(PointsMath.formatiere(r.getCostPointsX100()))
                      .append(" ").append(Texts.t(lang, "points.unit")).append("\n");
                }
                module.add(new TextModuleData()
                        .setId("katalog")
                        .setHeader(Texts.t(lang, "gw.rewards"))
                        .setBody(sb.toString().trim()));
            }
        } else if (cc.isWillkommenOffen()) {
            // Gesperrt: Geschenk statt Stempelstand. Der QR bleibt derselbe.
            LoyaltyPoints[] felder = willkommenFelder(cc);
            haupt = felder[0];
            neben = felder[1];
        } else {
            // Unveraendert der bisherige Stempel-Weg.
            haupt = new LoyaltyPoints()
                    .setLabel(Texts.t(lang, "gw.stamps"))
                    .setBalance(new LoyaltyPointsBalance()
                            // Gedeckelt: gesenkte Schwelle wuerde sonst "10/5" anzeigen.
                            .setString(Math.min(cc.getStamps(), card.getRewardThreshold())
                                    + "/" + card.getRewardThreshold()));
            neben = new LoyaltyPoints()
                    .setLabel(Texts.t(lang, "gw.reward"))
                    .setBalance(new LoyaltyPointsBalance()
                            .setString(card.getRewardText()));
        }

        // Testkarte aus dem Editor: zuerst der Hinweis, was sie ist.
        if (cc.istVorschau()) {
            module.add(new TextModuleData().setId("vorschau")
                    .setHeader(Texts.t(lang, "pass.preview_label"))
                    // Eigener Text: anders als die Apple-Testkarte aendert sich
                    // die Google-Testkarte, wenn der Laden erneut testet
                    // (gleiches Objekt).
                    .setBody(Texts.t(lang, "pass.preview_text_google")));
        }
        // Tagesangebot als Textbaustein, nur solange es gilt. Die Mitteilung
        // dazu kommt ueber die Kampagne; abgelaufen faellt der Baustein beim
        // naechsten Objekt-Update von selbst weg (module wird komplett gesetzt).
        String heute = card.getShop() != null ? card.getShop().tagesangebot(java.time.Instant.now()) : null;
        if (heute != null) {
            module.add(new TextModuleData().setId("heute").setHeader(Texts.t(lang, "gw.today")).setBody(heute));
        }
        // Stufe (Bronze, Silber, Gold), nur bei Karten mit Stufen.
        com.example.stemplekarte.service.Stufen.Stufe stufe = com.example.stemplekarte.service.Stufen.von(lang, card, cc);
        if (stufe != null) {
            module.add(new TextModuleData().setId("status").setHeader(Texts.t(lang, "gw.status"))
                    .setBody(com.example.stemplekarte.service.Stufen.text(
                            lang, stufe, com.example.stemplekarte.service.Stufen.besuche(card, cc))));
        }

        LoyaltyObject loyaltyObject = new LoyaltyObject()
                .setId(objectId)
                .setClassId(classId)
                // Vom Laden geloeschte (deaktivierte) Karte bleibt abgelaufen,
                // auch wenn sie spaeter noch einmal aktualisiert wird.
                .setState(objektZustand(card))
                // Ohne Namen (Karte ohne Anmeldung): ausdruecklich leeren. Ein
                // weggelassenes Feld bliebe beim Patch mit dem alten Wert stehen.
                .setAccountName(cc.getCustomer().getName() == null || cc.getCustomer().getName().isBlank()
                        ? Data.NULL_STRING : cc.getCustomer().getName())
                .setAccountId(cc.getId())
                .setLoyaltyPoints(haupt)
                .setSecondaryLoyaltyPoints(neben)
                .setTextModulesData(module)
                // Link "Karte oeffnen" in den Details - Gegenstueck zum
                // Rueckseitenfeld bei Apple (ApplePassService#kartenLinkFeld).
                .setLinksModuleData(kartenLinks(cc, props.baseUrl(), lang, guthabenWallet))
                // setAlternateText("") überschreibt den alten CUST-Text bei bestehenden Karten mit leer
                .setBarcode(new Barcode()
                        .setType("QR_CODE")
                        .setValue(qrValue)
                        .setAlternateText(""));

        // Willkommensbild nur am Objekt dieses Kunden, nie an der Klasse
        // (die teilen sich alle Karten des Ladens). Der HEAD-Abruf laeuft nur,
        // wenn ueberhaupt ein Bild in Frage kommt.
        boolean bildErreichbar = cc.isWillkommenOffen() && isImageReachable(card.getWelcomeImageUrl());
        Image hero = willkommenHero(cc, bildErreichbar);
        if (hero != null) loyaltyObject.setHeroImage(hero);
        return loyaltyObject;
    }

    /**
     * Details der Guthabenkarte, wie die Rueckseite bei Apple. Nachricht und
     * Name nur hier am Objekt des Kunden, nie an der Klasse: die ist fuer alle
     * Karten dieselbe.
     */
    private static void guthabenBausteine(List<TextModuleData> module, Card card, GuthabenWallet.Stand g, String lang) {
        if (g.nachricht() != null) {
            module.add(new TextModuleData().setId("geschenk")
                    .setHeader(g.nachrichtVon() != null
                            ? Texts.t(lang, "pass.balance_gift_from_label", g.nachrichtVon())
                            : Texts.t(lang, "pass.balance_gift_label"))
                    .setBody(g.nachricht()));
        } else if (g.nachrichtVon() != null) {
            module.add(new TextModuleData().setId("geschenk")
                    .setHeader(Texts.t(lang, "pass.balance_gift_by_label")).setBody(g.nachrichtVon()));
        }
        module.add(new TextModuleData().setId("gueltigkeit")
                .setHeader(Texts.t(lang, "pass.balance_validity_label"))
                .setBody(Texts.t(lang, g.abgelaufen() ? "pass.balance_validity_expired" : "pass.balance_validity_text",
                        g.datum())));
        module.add(new TextModuleData().setId("anbieter")
                .setHeader(Texts.t(lang, "pass.balance_provider_label"))
                .setBody(Texts.t(lang, "pass.balance_provider_text", card.getShop().getName())));
    }

    /**
     * Nur aendern, nie anlegen (Stempel, Buchung, Design). 404 = Objekt gibt
     * es nicht, also hat der Kunde die Karte nicht in Google Wallet.
     */
    private void updateObject(CustomerCard cc, String classId, String objectId) throws Exception {
        synchronized (sperreFuer(cc)) {
            updateObjectIntern(cc, classId, objectId);
        }
    }

    private void updateObjectIntern(CustomerCard cc, String classId, String objectId) throws Exception {
        LoyaltyObject loyaltyObject = objektVon(cc, classId, objectId);
        try {
            walletClient.loyaltyobject().patch(objectId, loyaltyObject).execute();
            log.info("Google Wallet Objekt aktualisiert: {}", objectId);
        } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
            if (e.getStatusCode() == 404) return;
            if (e.getStatusCode() != 409) throw e;
            log.warn("Google Wallet Objekt Concurrency Conflict (409) bei Patch: {}", objectId);
            walletClient.loyaltyobject().patch(objectId, loyaltyObject).execute();
        }
    }

    /** Anlegen oder auffrischen. Nur fuer generateSaveUrl (Kunde will die Karte in Google Wallet). */
    private void createOrUpdateObject(CustomerCard cc, String classId, String objectId) throws Exception {
        synchronized (sperreFuer(cc)) {
            createOrUpdateObjectIntern(cc, classId, objectId);
        }
    }

    private void createOrUpdateObjectIntern(CustomerCard cc, String classId, String objectId) throws Exception {
        LoyaltyObject loyaltyObject = objektVon(cc, classId, objectId);

        try {
            walletClient.loyaltyobject().get(objectId).execute();
            walletClient.loyaltyobject().patch(objectId, loyaltyObject).execute();
            log.info("Google Wallet Objekt aktualisiert: {}", objectId);
        } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException e) {
            if (e.getStatusCode() == 404) {
                try {
                    walletClient.loyaltyobject().insert(loyaltyObject).execute();
                    log.info("Google Wallet Objekt erstellt: {}", objectId);
                } catch (com.google.api.client.googleapis.json.GoogleJsonResponseException ex) {
                    if (ex.getStatusCode() == 409) {
                        log.warn("Google Wallet Objekt parallel erstellt (409), wechsle zu Patch: {}", objectId);
                        walletClient.loyaltyobject().patch(objectId, loyaltyObject).execute();
                    } else {
                        throw ex;
                    }
                }
            } else if (e.getStatusCode() == 409) {
                log.warn("Google Wallet Objekt Concurrency Conflict (409) bei Patch: {}", objectId);
                walletClient.loyaltyobject().patch(objectId, loyaltyObject).execute();
            } else {
                throw e;
            }
        }
    }

    /**
     * Link-Baustein mit der Kartenseite des Kunden auf der Kundenadresse
     * (KundenLink). Paketsichtbar fuer den Test.
     *
     * Die Adresse ist der Schluessel zur Karte (Kunden-ID darin), aber kein
     * neues Leck: wer die Karte in der Wallet hat, ist der Kunde, und
     * dieselbe Adresse steht schon in der Bestaetigungs-Mail.
     *
     * Immer mit kompletter Liste: ein Patch ersetzt die Liste, so steht nach
     * einem Wechsel der Kundenadresse nicht der alte Link daneben. null =
     * Feld nicht senden (fehlt etwas, bleibt die Karte wie bisher).
     */
    static LinksModuleData kartenLinks(CustomerCard cc, String baseUrl, String lang, GuthabenWallet wallet) {
        String url = GuthabenWallet.kartenLink(cc, baseUrl, wallet);
        if (url == null) return null;
        return new LinksModuleData().setUris(List.of(new Uri()
                .setId("karte")
                .setUri(url)
                .setDescription(Texts.t(lang, "gw.card_link"))));
    }

    /**
     * Haupt- und Nebenfeld einer gesperrten Karte. Paketsichtbar fuer den Test.
     *
     * Abgeschaltetes wird explizit null gesetzt statt weggelassen: beim Patch
     * bliebe ein weggelassenes Feld mit seinem alten Text stehen.
     */
    static LoyaltyPoints[] willkommenFelder(CustomerCard cc) {
        String geschenk = cc.getWillkommenText() != null ? cc.getWillkommenText() : Card.WILLKOMMEN_STANDARD;
        Card card = cc.getCard();
        String titel = card.zeigtWillkommenTitel() ? card.getWillkommenTitel() : null;

        LoyaltyPoints haupt;
        if (card.zeigtWillkommenGeschenk()) {
            haupt = new LoyaltyPoints()
                    .setLabel(titel != null ? titel : Data.NULL_STRING)
                    .setBalance(new LoyaltyPointsBalance().setString(geschenk));
        } else if (titel != null) {
            haupt = new LoyaltyPoints()
                    .setLabel(Data.NULL_STRING)
                    .setBalance(new LoyaltyPointsBalance().setString(titel));
        } else {
            haupt = Data.nullOf(LoyaltyPoints.class);
        }

        LoyaltyPoints neben = card.zeigtWillkommenHinweis()
                ? new LoyaltyPoints()
                        .setLabel("So geht's")
                        .setBalance(new LoyaltyPointsBalance().setString(card.getWillkommenHinweis()))
                : Data.nullOf(LoyaltyPoints.class);
        return new LoyaltyPoints[] { haupt, neben };
    }

    /**
     * Hero-Bild am Objekt.
     *
     * null = Feld nicht senden: Karten ohne Willkommens-Historie bleiben
     * genau wie bisher. Gesperrt mit erreichbarem Bild = das Bild. Sonst ein
     * explizites JSON-null: beim Patch bliebe ein weggelassenes Feld stehen,
     * und das Willkommensbild klebte nach dem Freischalten auf der
     * Stempelkarte. Ohne Objekt-Bild zeigt Google wieder das der Klasse.
     */
    static Image willkommenHero(CustomerCard cc, boolean bildErreichbar) {
        boolean historie = cc.isWillkommenOffen() || cc.getWillkommenEingeloestAt() != null;
        if (!historie) return null;
        if (cc.isWillkommenOffen() && bildErreichbar) {
            return new Image().setSourceUri(new ImageUri().setUri(cc.getCard().getWelcomeImageUrl()));
        }
        return Data.nullOf(Image.class);
    }

    private boolean isHttps(String url) {
        return url != null && url.startsWith("https://");
    }

    // Paketweit sichtbar: Tests ersetzen die Pruefung (kein Netz im Test).
    boolean isImageReachable(String url) {
        if (!isHttps(url)) return false;
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("HEAD");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            int code = conn.getResponseCode();
            conn.disconnect();
            return code == 200;
        } catch (Exception e) {
            return false;
        }
    }

}