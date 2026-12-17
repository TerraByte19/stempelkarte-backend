package com.example.stemplekarte.wallet;

import com.example.stemplekarte.i18n.Texts;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Reward;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.Geld;
import com.example.stemplekarte.service.KartenFortschritt;
import com.example.stemplekarte.service.PointsMath;
import com.example.stemplekarte.service.RewardService;
import de.brendamour.jpasskit.PKBarcode;
import de.brendamour.jpasskit.PKField;
import de.brendamour.jpasskit.PKLocation;
import de.brendamour.jpasskit.PKPass;
import de.brendamour.jpasskit.enums.PKBarcodeFormat;
import de.brendamour.jpasskit.enums.PKPassType;
import de.brendamour.jpasskit.passes.PKGenericPass;
import de.brendamour.jpasskit.passes.PKGenericPassBuilder;
import de.brendamour.jpasskit.signing.PKFileBasedSigningUtil;
import de.brendamour.jpasskit.signing.PKPassTemplateFolder;
import de.brendamour.jpasskit.signing.PKSigningInformation;
import de.brendamour.jpasskit.signing.PKSigningInformationUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class ApplePassService {

    private static final Logger log = LoggerFactory.getLogger(ApplePassService.class);

    private static final String B64_PATH = "/etc/secrets/pass-certificate.b64";
    private static final String P12_PATH = "/tmp/pass-certificate.p12";
    private static final String WWDR_PATH = "/etc/secrets/apple-wwdr.pem";

    private final AppProperties props;
    private final PassTemplateGenerator templateGenerator;
    private final RewardService rewardService;
    // Nicht final: Tests setzen ein selbst erzeugtes Zertifikat (signingInfo(...)),
    // damit der echte Weg Vorlage -> Signatur -> Zip einmal durchlaeuft.
    private PKSigningInformation signingInfo;

    // Fertig signierte .pkpass-Bytes zwischenspeichern. iOS holt denselben Pass
    // nach einem Push oft mehrfach kurz hintereinander - jedes Mal neu zu bauen
    // (Stempel-PNG zeichnen + signieren + zippen) kostet auf der kleinen Instanz
    // 1-3 s. Schluessel = customerCard-ID, Eintrag gilt nur solange updatedAt
    // gleich bleibt UND hoechstens 5 Min (Sicherheitsnetz fuer Design-Aenderungen
    // am Laden, die updatedAt der Karte nicht anfassen).
    // guthaben: bei der Guthabenkarte gehoert der Stand selbst zum Schluessel,
    // bei allen anderen null. Er liegt in einer eigenen Tabelle (GuthabenKonto),
    // updatedAt der Kundenkarte kann also stehen bleiben oder zurueckspringen.
    private record PassCacheEntry(long updatedAtMillis, long cachedAtMillis, byte[] bytes,
                                  GuthabenWallet.Stand guthaben) {}
    // Nur ein kurzer Burst-Schutz: iOS holt denselben Pass nach einem Push oft
    // 2-3x in wenigen Sekunden. TTL bewusst klein, damit kein veralteter Pass
    // haengen bleibt (frueher 5 Min - zu lang).
    private static final long PASS_CACHE_TTL_MS = 20 * 1000L;
    private static final int PASS_CACHE_MAX = 1000;
    private final Map<String, PassCacheEntry> passCache = new ConcurrentHashMap<>();

    // Weitere Orte (ShopOrt). Null in den Tests, die den Dienst von Hand
    // bauen - dann gibt es nur den Hauptort.
    private final com.example.stemplekarte.repository.ShopOrtRepository ortRepo;

    // Besuche des Kunden je Filiale - nur fuer Ketten (KettenOrte). Als Feld
    // und optional, damit Konstruktor und bestehende Tests bleiben, wie sie sind.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.repository.ScanLogRepository scanLogRepo;

    /** Nur fuer Tests. */
    void setScanLogRepo(com.example.stemplekarte.repository.ScanLogRepository scanLogRepo) {
        this.scanLogRepo = scanLogRepo;
    }

    // Stand der Guthabenkarten. Optional aus demselben Grund.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private GuthabenWallet guthabenWallet;

    /** Nur fuer Tests. */
    void guthabenWallet(GuthabenWallet g) { this.guthabenWallet = g; }

    public ApplePassService(AppProperties props, PassTemplateGenerator templateGenerator,
                            RewardService rewardService) {
        this(props, templateGenerator, rewardService, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ApplePassService(AppProperties props, PassTemplateGenerator templateGenerator,
                            RewardService rewardService,
                            com.example.stemplekarte.repository.ShopOrtRepository ortRepo) {
        this.props = props;
        this.templateGenerator = templateGenerator;
        this.rewardService = rewardService;
        this.ortRepo = ortRepo;
        this.signingInfo = loadSigningInfo();
    }

    private PKSigningInformation loadSigningInfo() {
        try {
            Path b64Path = Paths.get(B64_PATH);
            Path p12Path = Paths.get(P12_PATH);
            Path wwdrPath = Paths.get(WWDR_PATH);

            if (Files.exists(b64Path)) {
                String b64 = Files.readString(b64Path).trim().replaceAll("\\s", "");
                byte[] decoded = Base64.getDecoder().decode(b64);
                Files.write(p12Path, decoded);
                log.info("Apple Pass Zertifikat decodiert ({} bytes) -> {}", decoded.length, p12Path);
            } else {
                log.warn("Apple Pass base64 Datei nicht gefunden: {}", b64Path);
                return null;
            }

            if (!Files.exists(wwdrPath)) {
                log.warn("Apple WWDR Zertifikat nicht gefunden: {}", wwdrPath);
                return null;
            }

            String password = props.apple().certPassword();
            if (password == null || password.isBlank()) {
                log.warn("Apple Cert Passwort fehlt (APPLE_CERT_PASSWORD).");
                return null;
            }

            PKSigningInformation info = new PKSigningInformationUtil()
                    .loadSigningInformationFromPKCS12AndIntermediateCertificate(
                            p12Path.toString(), password, wwdrPath.toString());
            log.info("Apple Pass Signing Information erfolgreich geladen.");
            return info;
        } catch (Exception e) {
            log.warn("Apple Pass Zertifikate nicht geladen ({}). Pass-Generierung wird fehlschlagen.",
                    e.getMessage());
            return null;
        }
    }

    /** Nur fuer Tests. */
    void signingInfo(PKSigningInformation info) {
        this.signingInfo = info;
    }

    public boolean isReady() {
        return signingInfo != null;
    }

    public byte[] generatePass(CustomerCard cc) throws Exception {
        if (signingInfo == null) {
            throw new IllegalStateException("Apple Wallet Zertifikate nicht konfiguriert.");
        }

        long updatedAt = cc.getUpdatedAt() != null ? cc.getUpdatedAt().toEpochMilli() : 0L;
        long now = System.currentTimeMillis();
        // Immer frisch gelesen, auch vor einem Cache-Treffer: es geht um Geld.
        GuthabenWallet.Stand guthaben = cc.getCard().isBalance() && cc.getCard().isActive()
                ? GuthabenWallet.von(cc, guthabenWallet) : null;

        PassCacheEntry cached = passCache.get(cc.getId());
        if (cached != null
                && cached.updatedAtMillis() == updatedAt
                && java.util.Objects.equals(cached.guthaben(), guthaben)
                && (now - cached.cachedAtMillis()) < PASS_CACHE_TTL_MS) {
            // Bei einem Treffer wird NICHT neu gebaut. Steht hier ein Treffer
            // mit veraltetem Stempelstand, liegt der Fehler im Cache-Schluessel.
            log.info("[WALLET] PASS-BAU-CACHE serial={} stempel={} updatedAt={} alterMs={}",
                    cc.getId(), cc.getStamps(), updatedAt, now - cached.cachedAtMillis());
            return cached.bytes();
        }

        log.info("[WALLET] PASS-BAU-START serial={} stempel={} updatedAt={}",
                cc.getId(), cc.getStamps(), updatedAt);
        long t0 = System.nanoTime();
        byte[] bytes;
        try {
            bytes = buildPass(cc);
        } catch (Exception e) {
            throw cc.getCard().isBalance() ? new PassFehler(e) : e;
        }
        long dauerMs = (System.nanoTime() - t0) / 1_000_000L;
        // Dauert der Bau auffaellig lange, haengt fast immer ein Bild-Abruf
        // (siehe [WALLET] BILD-* aus dem PassTemplateGenerator).
        log.info("[WALLET] PASS-BAU-FERTIG serial={} bytes={} dauerMs={}",
                cc.getId(), bytes.length, dauerMs);

        if (passCache.size() >= PASS_CACHE_MAX) passCache.clear();
        passCache.put(cc.getId(), new PassCacheEntry(updatedAt, now, bytes, guthaben));
        return bytes;
    }

    /**
     * Fehler beim Bau eines Guthaben-Passes. Die Aufrufer loggen ihn mit
     * Stacktrace, und der Text der Ursache koennte Pass-Inhalt zitieren, also
     * die private Nachricht. Deshalb nur die Fehlerarten und die Stelle im
     * Code, die Ursache selbst haengt nicht daran.
     */
    static class PassFehler extends RuntimeException {
        PassFehler(Exception e) {
            super(arten(e));
            Throwable tiefste = e;
            while (tiefste.getCause() != null) tiefste = tiefste.getCause();
            setStackTrace(tiefste.getStackTrace());
        }

        private static String arten(Throwable e) {
            StringBuilder s = new StringBuilder("Guthaben-Pass nicht gebaut: ").append(e.getClass().getName());
            for (Throwable u = e.getCause(); u != null; u = u.getCause()) s.append(" <- ").append(u.getClass().getName());
            return s.toString();
        }
    }

    private byte[] buildPass(CustomerCard cc) throws Exception {
        Card card = cc.getCard();
        Shop shop = card.getShop();

        // Vom Laden geloeschte (deaktivierte) Karte: stempeln geht nicht mehr
        // (CustomerService#stempeln), also auch kein QR-Code mehr, sondern
        // der ungueltige Pass. Vorher sah die Karte in der Wallet aus wie immer.
        // Name wie im lebenden Pass: eigener Wallet-Name der Karte, sonst Laden.
        if (!card.isActive()) {
            log.info("[WALLET] PASS-BAU-UNGUELTIG serial={} grund=KARTE_DEAKTIVIERT", cc.getId());
            return signiereEntwertet(entwertetPass(cc.getId(), cc.getAuthToken(),
                    Texts.sprache(cc.getCustomer(), shop), card.walletNameOderLaden(), card.getName()));
        }

        String walletStyle = (card.getWalletStyle() != null && !card.getWalletStyle().isBlank())
                ? card.getWalletStyle() : shop.getWalletStyle();
        boolean grid = "grid".equalsIgnoreCase(walletStyle);

        // Gesperrt mit eigenen Willkommensfarben, sonst wie bisher Karte vor Laden.
        String[] farben = PassTemplateGenerator.passFarben(card, shop, cc);
        String bgColor = farben[0];
        String fgColor = farben[1];
        String labelColor = farben[2];

        // Konstanter, kurzer QR-Inhalt "SK:<Kundenkarte>" (QrPayload.fuer):
        // kleiner Code mit groben Punkten, aendert sich nie. Alte Karten mit
        // {"cid","cardId"} liest der Scanner weiter. Guthabenkarte: ihr
        // geheimer Zahlcode.
        String qrPayload = GuthabenWallet.qrInhalt(cc, guthabenWallet);

        String templatePath = templateGenerator.generateTemplate(cc);

        // KEIN altText mehr → unter dem QR-Code wird die CUST-ID NICHT mehr angezeigt
        PKBarcode barcode = PKBarcode.builder()
                .format(PKBarcodeFormat.PKBarcodeFormatQR)
                .message(qrPayload)
                .messageEncoding(StandardCharsets.UTF_8)
                .build();

        PKGenericPass genericPass = baueFelder(card, cc, grid);

        var passBuilder = PKPass.builder()
                .formatVersion(1)
                .passTypeIdentifier(props.apple().passTypeIdentifier())
                .teamIdentifier(props.apple().teamIdentifier())
                .organizationName(shop.getName())
                .serialNumber(cc.getId())
                .description(card.getName())
                .logoText(logoTextFuer(card))
                // KEIN groupingIdentifier: laut Apple nur fuer Bordkarten und
                // Event-Tickets zulaessig. Auf einer StoreCard koennen neuere
                // iOS den aktualisierten Pass bei der Validierung ablehnen ->
                // Karte installiert, aktualisiert aber nie.
                .foregroundColor(hexToRgb(fgColor))
                .backgroundColor(hexToRgb(bgColor))
                .labelColor(hexToRgb(labelColor))
                .webServiceURL(new URL(props.baseUrl() + "/wallet/"))
                .authenticationToken(cc.getAuthToken())
                // Inhaber-Entscheidung: kein Teilen-Knopf in der Wallet (AirDrop,
                // Nachricht). Eine weitergegebene Karte waere dieselbe Kundenkarte
                // mit demselben QR-Code - zwei Leute sammelten auf ein Konto.
                // Der Link "Karte oeffnen" auf der Rueckseite bleibt.
                .sharingProhibited(true)
                .barcodes(List.of(barcode))
                .pass(genericPass);

        // Ortsfelder NUR anhaengen, wenn es wirklich einen Ort gibt. Jedes Feld,
        // das ohne Not im Pass steht, ist ein Risiko - siehe groupingIdentifier:
        // ein einziges unpassendes Feld liess iOS den aktualisierten Pass
        // verwerfen. Laeden ohne diese Funktion bekommen denselben Pass wie vorher.
        List<PKLocation> orte = sperrbildschirmOrte(shop, card, cc);
        if (!orte.isEmpty()) {
            passBuilder.maxDistance(radiusFuer(shop)).locations(orte);
        }

        PKPass pass = passBuilder.build();

        PKPassTemplateFolder template = new PKPassTemplateFolder(templatePath);
        return new PKFileBasedSigningUtil()
                .createSignedAndZippedPkPassArchive(pass, template, signingInfo);
    }

    // Je Testkarte nur ein Bau zur Zeit: die Vorlage liegt in einem Ordner je
    // Seriennummer, zwei gleichzeitige Baue (zwei Tabs) schrieben sonst
    // durcheinander.
    private final Map<String, Object> vorschauSperren = new ConcurrentHashMap<>();

    /**
     * Testkarte, die der Laden aus dem Karten-Editor in sein eigenes Wallet
     * legt (WalletVorschau). Gebaut wie der echte Pass - dieselbe Vorlage,
     * dieselben Felder, dieselbe Signatur -, mit diesen Unterschieden:
     *
     * - KEIN webServiceURL und KEIN authenticationToken: das iPhone meldet
     *   sich nirgends an und fragt nie nach Updates. Wer das Design aendert,
     *   drueckt den Knopf noch einmal; gleiche Seriennummer = das Wallet
     *   ersetzt die alte Testkarte.
     * - Keine Orte: die Karte soll nicht jedes Mal am eigenen Tresen auf dem
     *   Sperrbildschirm auftauchen.
     * - Sichtbar als TEST markiert (Kundenname, Beschreibung, Rueckseite);
     *   statt des Links zur Kartenseite steht dort der Hinweis.
     * - Kein Zwischenspeicher, die Vorlage wird danach geloescht.
     */
    public byte[] generateVorschau(CustomerCard vorschau) throws Exception {
        if (signingInfo == null) {
            throw new IllegalStateException("Apple Wallet Zertifikate nicht konfiguriert.");
        }
        if (vorschau == null || !vorschau.istVorschau()) {
            throw new IllegalArgumentException("Keine Testkarte");
        }
        synchronized (vorschauSperren.computeIfAbsent(vorschau.getId(), k -> new Object())) {
            // Ordner vorher bestimmen: wirft generateTemplate mittendrin,
            // bleibt sonst ein halber VORSCHAU-Ordner liegen.
            String ordner = templateGenerator.vorlagenOrdner(vorschau);
            try {
                String templatePath = templateGenerator.generateTemplate(vorschau);
                PKPass pass = vorschauPass(vorschau);
                return new PKFileBasedSigningUtil()
                        .createSignedAndZippedPkPassArchive(pass, new PKPassTemplateFolder(templatePath), signingInfo);
            } finally {
                templateGenerator.vorschauVorlageLoeschen(ordner);
            }
        }
    }

    /** Das PKPass-Objekt der Testkarte, ohne Signatur. Paketsichtbar fuer den Test. */
    PKPass vorschauPass(CustomerCard vorschau) {
        Card card = vorschau.getCard();
        Shop shop = card.getShop();
        String lang = Texts.sprache(vorschau.getCustomer(), shop);
        String walletStyle = (card.getWalletStyle() != null && !card.getWalletStyle().isBlank())
                ? card.getWalletStyle() : shop.getWalletStyle();
        String[] farben = PassTemplateGenerator.passFarben(card, shop, vorschau);
        PKBarcode barcode = PKBarcode.builder()
                .format(PKBarcodeFormat.PKBarcodeFormatQR)
                .message(GuthabenWallet.qrInhalt(vorschau, guthabenWallet))
                .messageEncoding(StandardCharsets.UTF_8)
                .build();
        return PKPass.builder()
                .formatVersion(1)
                .passTypeIdentifier(props.apple().passTypeIdentifier())
                .teamIdentifier(props.apple().teamIdentifier())
                .organizationName(shop.getName())
                .serialNumber(vorschau.getId())
                .description(Texts.t(lang, "pass.preview_description", card.getName()))
                .logoText(logoTextFuer(card))
                .foregroundColor(hexToRgb(farben[1]))
                .backgroundColor(hexToRgb(farben[0]))
                .labelColor(hexToRgb(farben[2]))
                .sharingProhibited(true)
                .barcodes(List.of(barcode))
                .pass(baueFelder(card, vorschau, "grid".equalsIgnoreCase(walletStyle)))
                .build();
    }

    /**
     * Letzter Stand einer geloeschten Kundenkarte (Grabstein). authToken ist
     * der Token, den das iPhone gerade geschickt hat und der gegen den Hash
     * im Grabstein geprueft wurde - der Token selbst ist nicht gespeichert.
     */
    public byte[] generateEntwertetPass(com.example.stemplekarte.model.WalletGrabstein g, String authToken)
            throws Exception {
        log.info("[WALLET] PASS-BAU-UNGUELTIG serial={} grund=KARTE_GELOESCHT", g.getSerialNumber());
        return signiereEntwertet(entwertetPass(g.getSerialNumber(), authToken, g.getSprache(),
                g.getLadenName(), g.getKartenName()));
    }

    private byte[] signiereEntwertet(PKPass pass) throws Exception {
        if (signingInfo == null) {
            throw new IllegalStateException("Apple Wallet Zertifikate nicht konfiguriert.");
        }
        PKPassTemplateFolder template = new PKPassTemplateFolder(
                templateGenerator.entwertetTemplate(pass.getSerialNumber()));
        return new PKFileBasedSigningUtil().createSignedAndZippedPkPassArchive(pass, template, signingInfo);
    }

    /**
     * Ungueltiger Pass: voided=true - iOS zeigt die Karte als "ungueltig" an
     * und bietet sie nicht mehr am Sperrbildschirm an. Dazu grau und mit
     * Hinweis in der Sprache des Kunden, damit es auch ohne den iOS-Hinweis
     * klar ist.
     *
     * Was bleibt wie im lebenden Pass: Typ, Team, Seriennummer, webServiceURL
     * und authenticationToken. Weicht eins davon ab, verwirft iOS das Update
     * oder meldet das Geraet danach nicht mehr korrekt ab.
     *
     * Bewusst weg: QR-Code (es gibt nichts mehr zu stempeln), Orte (kein
     * Sperrbildschirm-Hinweis mehr am Laden), Kundenname, Stempelstand,
     * Bilder. Ohne changeMessage: der Pass wird still ungueltig, es klingelt
     * nichts - die Felder des alten Passes kennen wir beim Grabstein nicht.
     */
    PKPass entwertetPass(String serial, String authToken, String lang,
                         String ladenName, String kartenName) throws java.net.MalformedURLException {
        String name = (ladenName != null && !ladenName.isBlank()) ? ladenName : "Stampit";
        PKGenericPass felder = PKGenericPass.builder()
                .passType(PKPassType.PKStoreCard)
                .primaryFieldBuilder(PKField.builder()
                        .key("ungueltig").label(Texts.t(lang, "pass.void_label"))
                        .value(Texts.t(lang, "pass.void_value")))
                .backFieldBuilder(PKField.builder()
                        .key("ungueltig-hinweis").label(Texts.t(lang, "pass.void_back_label"))
                        .value(Texts.t(lang, "pass.void_back")))
                .build();
        String grau = hexToRgb(PassTemplateGenerator.ENTWERTET_FARBE);
        return PKPass.builder()
                .formatVersion(1)
                .passTypeIdentifier(props.apple().passTypeIdentifier())
                .teamIdentifier(props.apple().teamIdentifier())
                .organizationName(name)
                .serialNumber(serial)
                .description(kartenName != null && !kartenName.isBlank() ? kartenName : name)
                .logoText(name)
                .foregroundColor("rgb(255,255,255)")
                .backgroundColor(grau)
                .labelColor("rgb(235,235,240)")
                .webServiceURL(new URL(props.baseUrl() + "/wallet/"))
                .authenticationToken(authToken)
                .voided(true)
                // Wie beim lebenden Pass: auch der ungueltige wird nicht weitergegeben.
                .sharingProhibited(true)
                .pass(felder)
                .build();
    }

    // Ab welcher Entfernung zum Laden iOS die Karte auf dem Sperrbildschirm
    // anbietet. Der Laden waehlt im Profil. maxDistance kann den Radius nur
    // verkleinern: iOS nimmt den kleineren Wert aus unserem und seinem
    // eigenen, und der liegt bei einer StoreCard bei rund 100 m. Mehr als
    // 100 anzubieten waere deshalb Augenwischerei.
    /**
     * Mit eigener Namensfarbe steckt der Name im Logo-Bild
     * (PassTemplateGenerator#logoMitName). Apple faerbt logoText immer in der
     * Textfarbe der Karte - stuende er zusaetzlich da, kaeme der Name doppelt.
     *
     * Der Name ist der eigene Wallet-Name der Karte, sonst der Ladenname
     * (Card#walletNameOderLaden) - derselbe, den das Logo-Bild zeichnet.
     */
    static String logoTextFuer(Card card) {
        return PassTemplateGenerator.eigeneNamensFarbe(card.getShop()) != null
                ? null : card.walletNameOderLaden();
    }

    public static final long LOCK_SCREEN_RADIUS_M = 100L;
    public static final List<Integer> ERLAUBTE_RADIEN = List.of(50, 75, 100);

    /** Radius des Ladens. Fehlt er oder ist er keiner der erlaubten, gilt der Standard. */
    public static long radiusFuer(Shop shop) {
        Integer r = shop.getLockScreenRadiusMeter();
        return (r != null && ERLAUBTE_RADIEN.contains(r)) ? r : LOCK_SCREEN_RADIUS_M;
    }

    /**
     * Orte fuer die Sperrbildschirm-Erinnerung.
     *
     * Die Karte meldet sich in Ladennaehe IMMER, nicht nur wenn sie voll ist -
     * eine halbvolle Karte am Sperrbildschirm ist genau der Anstoss, nochmal
     * reinzugehen. Das ist auch kein Dauerfeuer: iOS zeigt die Karte nur als
     * Vorschlag zum Hochwischen, ohne Ton und ohne Banner.
     *
     * Der Text passt sich dem Stand an, damit der Hinweis etwas aussagt statt
     * nur die Karte zu zeigen.
     *
     * Leere Liste = keine Ortsbindung, iOS zeigt dann nichts an. Das ist der
     * Fall, wenn der Laden die Funktion aus hat oder keine Koordinaten
     * hinterlegt sind.
     */
    /**
     * Baut die sichtbaren Felder des Passes.
     *
     * Bewusst getrennt von buildPass: das signiert am Ende und braucht
     * Zertifikate, die im Test nicht liegen. Die Felder sind reine
     * Datenstruktur und dadurch pruefbar - und genau sie sind der Teil, bei
     * dem ein Fehler teuer wird. Ein unpassendes Feld hat iOS schon einmal
     * den aktualisierten Pass verwerfen lassen (damals groupingIdentifier):
     * Karte installiert, aktualisiert aber nie, und gemerkt wird es erst,
     * wenn ein Kunde sich beschwert.
     *
     * Paketsichtbar, damit der Test drankommt, ohne die Klasse nach aussen
     * zu oeffnen.
     */
    PKGenericPass baueFelder(Card card, CustomerCard cc, boolean grid) {
        // Der Stempel-Weg darunter wird nicht angefasst. Das ist die harte
        // Regel dieses Umbaus: die Pässe, die gerade in echten Laeden liegen,
        // bleiben Feld fuer Feld wie sie sind.
        if (card.isPoints()) {
            var punkte = baueFelderPunkte(card, cc);
            nachrichtFeld(punkte, card.getShop(), cc);
            tagesangebotFeld(punkte, card.getShop(), cc);
            statusFeld(punkte, card, cc);
            kartenLinkFeld(punkte, card, cc);
            return punkte.build();
        }

        // Mitgliedskarte: eigener Zweig, kein Stempelraster, keine Praemie.
        if (card.isMember()) {
            var mitglied = baueFelderMitglied(cc);
            nachrichtFeld(mitglied, card.getShop(), cc);
            tagesangebotFeld(mitglied, card.getShop(), cc);
            statusFeld(mitglied, card, cc);
            kartenLinkFeld(mitglied, card, cc);
            return mitglied.build();
        }

        // 10er-Karte: eigener Zweig, zaehlt runter statt hoch.
        if (card.isPackage()) {
            var paket = baueFelderPaket(card, cc);
            nachrichtFeld(paket, card.getShop(), cc);
            tagesangebotFeld(paket, card.getShop(), cc);
            statusFeld(paket, card, cc);
            kartenLinkFeld(paket, card, cc);
            return paket.build();
        }

        // Guthabenkarte: Geld statt Stempel, kein Ziel und keine Stufe.
        if (card.isBalance()) {
            var guthaben = baueFelderGuthaben(card, cc);
            nachrichtFeld(guthaben, card.getShop(), cc);
            tagesangebotFeld(guthaben, card.getShop(), cc);
            kartenLinkFeld(guthaben, card, cc);
            return guthaben.build();
        }

        // Willkommensgeschenk offen: eigener Zweig, der normale Weg darunter
        // bleibt unberuehrt. Kommt nur bei Karten vor, die nach dem Einschalten
        // des Angebots neu angemeldet wurden.
        if (cc.isWillkommenOffen()) {
            var gesperrt = baueFelderGesperrt(card, cc, grid);
            nachrichtFeld(gesperrt, card.getShop(), cc);
            tagesangebotFeld(gesperrt, card.getShop(), cc);
            statusFeld(gesperrt, card, cc);
            kartenLinkFeld(gesperrt, card, cc);
            return gesperrt.build();
        }

        String lang = Texts.sprache(cc.getCustomer(), card.getShop());
        int threshold = card.getRewardThreshold();
        String reward = rewardText(lang, cc.getStamps(), threshold, card.getRewardText());

        // Fortschritts-Verhältnis als String bauen (z.B. "3/10"). Gedeckelt,
        // weil ein nachtraeglich gesenkter Schwellwert sonst "10/5" anzeigt.
        String stampRatio = Math.min(cc.getStamps(), threshold) + "/" + threshold;

        // Countdown fuer das grosse Mittelfeld: wie viele Stempel noch bis zur Belohnung.
        // Zaehlt 10 -> 9 -> ... -> 1 runter, danach "Bereit!".
        int remaining = Math.max(0, threshold - cc.getStamps());
        String countdownLabel = remaining > 0 ? Texts.t(lang, "pass.countdown_label") : Texts.t(lang, "pass.reward_label");
        String countdownValue = remaining > 0 ? String.valueOf(remaining) : Texts.t(lang, "pass.ready");

        // Push-Nachricht fürs Handy beim Stempelstand-Update.
        // %@ ersetzt Apple durch den neuen Stempelstand (stampRatio).
        // istFrischFreigeschaltet ist bei jeder Karte ohne Willkommensgeschenk
        // false - fuer sie bleibt der Text wie er war.
        String changeMsg = (cc.getStamps() >= threshold)
                ? Texts.t(lang, "pass.msg_reward", card.getRewardText())
                : cc.istFrischFreigeschaltet()
                        ? Texts.t(lang, "pass.msg_unlocked")
                        : Texts.t(lang, "pass.msg_update");

        var genericPass = PKGenericPass.builder()
                .passType(PKPassType.PKStoreCard);

        if (grid) {
            genericPass
                    .headerFieldBuilder(PKField.builder()
                            .key("stamps").label(Texts.t(lang, "pass.stamps_label"))
                            .value(stampRatio)
                            .changeMessage(changeMsg))
                    .secondaryFieldBuilder(PKField.builder()
                            .key("reward").label(Texts.t(lang, "pass.reward_label")).value(reward));
        } else {
            genericPass
                    .headerFieldBuilder(PKField.builder()
                            .key("stamps-header").label(Texts.t(lang, "pass.stamps_label"))
                            .value(stampRatio)
                            .changeMessage(changeMsg))
                    .primaryFieldBuilder(PKField.builder()
                            .key("stamps-big").label(countdownLabel).value(countdownValue))
                    .secondaryFieldBuilder(PKField.builder()
                            .key("reward").label(Texts.t(lang, "pass.reward_label")).value(reward));
        }
        kundenFeld(genericPass, cc, lang);

        nachrichtFeld(genericPass, card.getShop(), cc);
        tagesangebotFeld(genericPass, card.getShop(), cc);
        statusFeld(genericPass, card, cc);
        kartenLinkFeld(genericPass, card, cc);
        return genericPass.build();
    }

    /**
     * Felder der Mitgliedskarte: Besuche im Kopf (mit changeMessage, damit
     * der Scan eine Mitteilung ausloest), Name gross, Mitglied seit und
     * eine kurze Nummer. Kein Raster, kein Ziel.
     */
    /**
     * Felder der 10er-Karte: Rest im Kopf (mit changeMessage - Abbuchen und
     * Aufladen loesen die Mitteilung aus; der Text haengt am Zustand des
     * neuen Passes), Rest gross in der Mitte, Paketgroesse, Kundenname.
     * Kein Raster, kein Streifen. Der Kopf-Key bleibt bei jedem Update
     * gleich, sonst meldet iOS nichts.
     */
    private PKGenericPassBuilder baueFelderPaket(Card card, CustomerCard cc) {
        String lang = Texts.sprache(cc.getCustomer(), card.getShop());
        int rest = cc.getPaketRest();
        String einheit = com.example.stemplekarte.service.PaketService.einheit(lang, card, rest);
        String changeMsg = rest <= 0
                ? Texts.t(lang, "pass.msg_package_empty")
                : cc.paketFrischAufgeladen()
                        ? Texts.t(lang, "pass.msg_package_loaded", einheit)
                        : Texts.t(lang, "pass.msg_package_debit", einheit);
        PKGenericPassBuilder pass = PKGenericPass.builder()
                .passType(PKPassType.PKStoreCard)
                .headerFieldBuilder(PKField.builder()
                        .key("rest-header").label(Texts.t(lang, "pass.left_label"))
                        .value(String.valueOf(rest))
                        .changeMessage(changeMsg))
                .primaryFieldBuilder(PKField.builder()
                        .key("rest-big").label(Texts.t(lang, rest > 0 ? "pass.left_big_label" : "pass.package_label"))
                        .value(rest > 0 ? String.valueOf(rest) : Texts.t(lang, "pass.package_empty")))
                .secondaryFieldBuilder(PKField.builder()
                        .key("paket").label(Texts.t(lang, "pass.package_label")).value(com.example.stemplekarte.service.PaketService.paketText(lang, card)));
        kundenFeld(pass, cc, lang);
        return pass;
    }

    /**
     * Felder der Guthabenkarte: Stand im Kopf (mit changeMessage, jede Buchung
     * loest genau eine Mitteilung aus) und noch einmal gross. Der Kopf-Key
     * bleibt immer gleich, auch nach dem Ablauf - sonst meldet iOS nichts.
     *
     * Der Betrag ist fertiger Text aus ganzen Cent. numberStyle/currencyCode
     * von Apple richten sich nach der Sprache des iPhones, nicht nach der, die
     * der Kunde auf der Karte gewaehlt hat, und braeuchten eine Kommazahl.
     *
     * Ohne expirationDate: iOS raeumt abgelaufene Karten aus der Uebersicht,
     * der Kunde soll sein abgelaufenes Guthaben aber sehen (und der Laden
     * kann wieder aufladen).
     *
     * Die Nachricht zum Geschenk steht nur hier hinten, ohne changeMessage.
     * dataDetectorTypes leer: sie ist Fremdtext, iOS machte aus Adressen darin
     * sonst Links, die aussehen, als kaemen sie vom Laden.
     */
    private PKGenericPassBuilder baueFelderGuthaben(Card card, CustomerCard cc) {
        String lang = Texts.sprache(cc.getCustomer(), card.getShop());
        GuthabenWallet.Stand g = GuthabenWallet.von(cc, guthabenWallet);
        String stand = Geld.text(lang, g.cents());
        String laden = card.getShop().getName();
        PKGenericPassBuilder pass = PKGenericPass.builder()
                .passType(PKPassType.PKStoreCard)
                .headerFieldBuilder(PKField.builder()
                        .key("balance-header").label(Texts.t(lang, "pass.balance_label"))
                        .value(stand)
                        .changeMessage(Texts.t(lang, "pass.balance_msg")))
                .primaryFieldBuilder(PKField.builder()
                        .key("balance-big")
                        .label(Texts.t(lang, g.abgelaufen() ? "pass.balance_big_expired_label" : "pass.balance_big_label"))
                        .value(stand))
                .secondaryFieldBuilder(PKField.builder()
                        .key("balance-valid")
                        .label(Texts.t(lang, g.abgelaufen() ? "pass.balance_expired_label" : "pass.balance_valid_label"))
                        .value(g.datum()));
        // Kein Feld "Laden" vorne: der Name steht schon im Kopf (logoText).
        String ganzerName = kundeMitVorname(pass, cc, lang);

        if (g.nachricht() != null) {
            pass.backFieldBuilder(PKField.builder()
                    .key("balance-gift")
                    .label(g.nachrichtVon() != null
                            ? Texts.t(lang, "pass.balance_gift_from_label", g.nachrichtVon())
                            : Texts.t(lang, "pass.balance_gift_label"))
                    .value(g.nachricht())
                    .dataDetectorTypes(List.of()));
        } else if (g.nachrichtVon() != null) {
            pass.backFieldBuilder(PKField.builder()
                    .key("balance-gift").label(Texts.t(lang, "pass.balance_gift_by_label"))
                    .value(g.nachrichtVon())
                    .dataDetectorTypes(List.of()));
        }
        pass.backFieldBuilder(PKField.builder()
                .key("balance-validity").label(Texts.t(lang, "pass.balance_validity_label"))
                .value(Texts.t(lang, g.abgelaufen() ? "pass.balance_validity_expired" : "pass.balance_validity_text",
                        g.datum())));
        pass.backFieldBuilder(PKField.builder()
                .key("balance-provider").label(Texts.t(lang, "pass.balance_provider_label"))
                .value(Texts.t(lang, "pass.balance_provider_text", laden)));
        if (ganzerName != null) {
            pass.backFieldBuilder(PKField.builder()
                    .key("name-ganz").label(Texts.t(lang, "pass.customer_label")).value(ganzerName));
        }
        return pass;
    }

    /**
     * Feld "Kunde" der Guthabenkarte: vorne nur der Vorname. Bei einer
     * StoreCard teilen sich secondary- und auxiliaryFields eine Zeile; neben
     * "Gueltig bis" schnitt iOS lange Namen ab ("Maximilian Musterm...").
     * Rueckgabe: der ganze Name, wenn vorne gekuerzt wurde (er kommt dann
     * auf die Rueckseite), sonst null. Die anderen Karten bleiben bei
     * kundenFeld - dort aendert sich nichts.
     */
    private static String kundeMitVorname(PKGenericPassBuilder pass, CustomerCard cc, String lang) {
        String name = cc.getCustomer() != null ? cc.getCustomer().getName() : null;
        if (name == null || name.isBlank()) return null;
        String ganz = name.strip();
        String vorname = ganz.split("\\s+", 2)[0];
        pass.auxiliaryFieldBuilder(PKField.builder()
                .key("name").label(Texts.t(lang, "pass.customer_label")).value(vorname));
        return vorname.equals(ganz) ? null : ganz;
    }

    /**
     * Feld "Kunde" mit dem Namen - nur wenn es einen gibt. Kunden ohne
     * Anmeldung haben keinen; ein Feld "KUNDE" ohne Wert (oder mit einer
     * erfundenen Nummer) saehe auf der Karte nach einem Fehler aus.
     */
    private static void kundenFeld(PKGenericPassBuilder pass, CustomerCard cc, String lang) {
        String name = cc.getCustomer() != null ? cc.getCustomer().getName() : null;
        if (name == null || name.isBlank()) return;
        pass.auxiliaryFieldBuilder(PKField.builder()
                .key("name").label(Texts.t(lang, "pass.customer_label")).value(name));
    }

    private PKGenericPassBuilder baueFelderMitglied(CustomerCard cc) {
        String seit = cc.getCreatedAt() != null
                ? java.time.format.DateTimeFormatter.ofPattern("MM/yyyy")
                        .format(cc.getCreatedAt().atZone(java.time.ZoneId.of("Europe/Berlin")))
                : "";
        String nummer = cc.istVorschau() ? "TEST"
                : cc.getId() != null && cc.getId().startsWith("CC-") ? cc.getId().substring(3) : cc.getId();
        String lang = Texts.sprache(cc.getCustomer(), cc.getCard() != null ? cc.getCard().getShop() : null);
        PKGenericPassBuilder pass = PKGenericPass.builder()
                .passType(PKPassType.PKStoreCard)
                .headerFieldBuilder(PKField.builder()
                        .key("visits-header").label(Texts.t(lang, "pass.visits_label"))
                        .value(String.valueOf(cc.getStamps()))
                        .changeMessage(Texts.t(lang, "pass.msg_visit")));
        // Ohne Namen (Karte ohne Anmeldung) bleibt die Mitte frei.
        String mitgliedName = cc.getCustomer() != null ? cc.getCustomer().getName() : null;
        if (mitgliedName != null && !mitgliedName.isBlank()) {
            pass.primaryFieldBuilder(PKField.builder()
                    .key("member-name").label(Texts.t(lang, "pass.member_label")).value(mitgliedName));
        }
        return pass
                .secondaryFieldBuilder(PKField.builder()
                        .key("member-since").label(Texts.t(lang, "pass.member_since_label")).value(seit))
                .auxiliaryFieldBuilder(PKField.builder()
                        .key("member-no").label(Texts.t(lang, "pass.member_no_label")).value(nummer != null ? nummer : ""));
    }

    /**
     * Stufe (Bronze, Silber, Gold) auf der Rueckseite, nur bei Karten mit
     * Stufen. Ohne changeMessage: der Gluckwunsch zum Aufstieg kommt ueber
     * den Automaten (AutoNachrichtTyp.STUFE), nicht ueber dieses Feld.
     */
    private void statusFeld(PKGenericPassBuilder pass, Card card, CustomerCard cc) {
        String lang = Texts.sprache(cc.getCustomer(), card.getShop());
        com.example.stemplekarte.service.Stufen.Stufe s = com.example.stemplekarte.service.Stufen.von(lang, card, cc);
        if (s == null) return;
        pass.backFieldBuilder(PKField.builder()
                .key("status").label(Texts.t(lang, "pass.status_label"))
                .value(com.example.stemplekarte.service.Stufen.text(
                        lang, s, com.example.stemplekarte.service.Stufen.besuche(card, cc))));
    }

    /**
     * Link "Karte oeffnen" auf der Rueckseite: die Kartenseite des Kunden im
     * Browser, auf der Kundenadresse (KundenLink), nicht auf onrender.com.
     *
     * Die Adresse traegt die Kunden-ID und ist damit der Schluessel zur
     * Karte (siehe LandingController#landingPage). Das ist hier kein neues
     * Leck: wer die Rueckseite sieht, haelt den Pass samt authToken ohnehin
     * in der Hand, und dieselbe Adresse steht schon in der Bestaetigungs-Mail
     * und ist die Seite, auf der jeder Kunde nach der Anmeldung landet.
     * Stempeln kann man mit ihr nicht - das geht nur ueber den Laden.
     *
     * attributedValue macht den Text "Karte oeffnen" zum Link. value traegt
     * die nackte Adresse: Wallet-Versionen, die attributedValue nicht
     * kennen, zeigen sie und machen sie ueber die Link-Erkennung klickbar
     * (so lief auch der fruehere Rueckmeldungs-Link).
     *
     * Ohne Changemessage: das Feld soll nie klingeln. Bestehende Paesse
     * bekommen es erst mit ihrem naechsten Update.
     */
    private void kartenLinkFeld(PKGenericPassBuilder pass, Card card, CustomerCard cc) {
        String lang = Texts.sprache(cc.getCustomer(), card.getShop());
        // Testkarte: es gibt keine Kartenseite, dafuer steht hier, was sie ist.
        if (cc.istVorschau()) {
            pass.backFieldBuilder(PKField.builder()
                    .key("vorschau").label(Texts.t(lang, "pass.preview_label"))
                    .value(Texts.t(lang, "pass.preview_text")));
            return;
        }
        String url = kartenLink(cc);
        if (url == null) return;
        pass.backFieldBuilder(PKField.builder()
                .key("karte-link").label(Texts.t(lang, "pass.card_link_label"))
                .value(url)
                .attributedValue("<a href='" + attributEscape(url) + "'>"
                        + attributEscape(Texts.t(lang, "pass.card_link_text")) + "</a>"));
    }

    /** Adresse der Kartenseite oder null, wenn Kunde, Karte oder Serveradresse fehlen. */
    private String kartenLink(CustomerCard cc) {
        return GuthabenWallet.kartenLink(cc, props.baseUrl(), guthabenWallet);
    }

    // Apple nimmt im attributedValue nur <a href>, der Rest ist Text. IDs und
    // Texte sind unsere eigenen, trotzdem kein Zeichen, das das Tag sprengt.
    private static String attributEscape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("'", "&#39;").replace("\"", "&quot;");
    }

    /**
     * Tagesangebot auf der Rueckseite - nur bei Laeden, die es je benutzt
     * haben, dann dauerhaft (leer = Ruhetext), damit iOS den alten Wert
     * kennt. Ohne changeMessage: die Mitteilung kommt ueber das
     * Nachrichtenfeld der Kampagne "Heute: ...", sonst klingelt es doppelt.
     */
    private void tagesangebotFeld(PKGenericPassBuilder pass, Shop shop, CustomerCard cc) {
        if (shop == null || !shop.hatTagesangebotFeld()) return;
        String lang = Texts.sprache(cc.getCustomer(), shop);
        String angebot = shop.tagesangebot(java.time.Instant.now());
        pass.backFieldBuilder(PKField.builder()
                .key("heute").label(Texts.t(lang, "pass.today_label"))
                .value(angebot != null ? angebot : Texts.t(lang, "pass.today_none")));
    }


    /**
     * Gesperrte Karte: nur Geschenk und QR, keine Stempel.
     *
     * Der Kopf traegt denselben Key wie im freigeschalteten Pass ("stamps"
     * im Raster-Stil, sonst "stamps-header"). Das ist der Trick: iOS meldet
     * nur Aenderungen an einem Feld, das es schon kennt. Beim Freischalten
     * springt genau dieses Feld vom Titel auf "0/10", und das changeMessage
     * des neuen Passes ("Karte freigeschaltet") erscheint als Mitteilung.
     *
     * Kein Primary-Feld: es stand gross ueber dem Streifen und verdeckte das
     * Willkommensbild. Das Geschenk steht klein in der Zeile darunter.
     * Titel und Hinweis kommen live von der Karte, das Geschenk vom Kunden.
     *
     * Jeder Text ist abschaltbar. Der Kopf bleibt dann mit leerem Wert stehen:
     * ohne ihn gaebe es beim Freischalten keinen alten Wert und keine Mitteilung.
     */
    private PKGenericPassBuilder baueFelderGesperrt(Card card, CustomerCard cc, boolean grid) {
        String geschenk = cc.getWillkommenText() != null ? cc.getWillkommenText() : Card.WILLKOMMEN_STANDARD;
        String lang = Texts.sprache(cc.getCustomer(), card.getShop());
        var pass = PKGenericPass.builder()
                .passType(PKPassType.PKStoreCard)
                .headerFieldBuilder(PKField.builder()
                        .key(grid ? "stamps" : "stamps-header")
                        .value(card.zeigtWillkommenTitel() ? card.getWillkommenTitel() : ""));
        if (card.zeigtWillkommenGeschenk()) {
            pass.secondaryFieldBuilder(PKField.builder()
                    .key("welcome").label(Texts.t(lang, "pass.gift_label")).value(geschenk));
        }
        if (card.zeigtWillkommenHinweis()) {
            pass.secondaryFieldBuilder(PKField.builder()
                    .key("welcome-how").label(Texts.t(lang, "pass.gift_how_label")).value(card.getWillkommenHinweis()));
        }
        kundenFeld(pass, cc, lang);
        return pass;
    }

    /**
     * Rueckseitenfeld fuer die Rueckhol-Nachricht (RueckholService).
     *
     * Nur bei Laeden, die die Funktion an haben - alle anderen Paesse bleiben
     * Feld fuer Feld wie sie sind. Das Feld steht dann IMMER im Pass, nicht
     * nur waehrend einer Nachricht: iOS meldet eine Aenderung nur sicher, wenn
     * es den alten Wert kennt. Ein Feld, das erst mit der Nachricht
     * auftaucht, kann still bleiben.
     *
     * Das changeMessage haengt nur am Feld, solange die Nachricht gilt. Kommt
     * der Kunde wieder, faellt das Feld auf den Ruhetext zurueck, ohne
     * changeMessage - sonst gaebe es beim Stempeln eine zweite Meldung.
     */
    private void nachrichtFeld(PKGenericPassBuilder pass, Shop shop, CustomerCard cc) {
        // Rueckhol an ODER schon einmal eine Kampagne verschickt: dann traegt
        // jeder Pass das Feld, dauerhaft (Shop#hatNachrichtenFeld).
        if (shop == null || !shop.hatNachrichtenFeld()) return;
        String lang = Texts.sprache(cc.getCustomer(), shop);
        var feld = PKField.builder().key("nachricht").label(Texts.t(lang, "pass.message_label"));
        String text = cc.nachrichtText();
        if (text != null) {
            feld.value(text);
            // Nur solange der Kunde seit der Nachricht nicht da war. Danach
            // steht der Text zwar noch, aber ohne changeMessage - sonst gaebe
            // es beim naechsten Stempel eine zweite Meldung.
            if (cc.nachrichtFrisch()) feld.changeMessage("%@");
        } else {
            feld.value(Texts.t(lang, "pass.message_none", shop.getName()));
        }
        pass.backFieldBuilder(feld);
    }

    /**
     * Felder einer Punktekarte.
     *
     * Vorne Stand und Ziel, hinten der ganze Katalog: der Kunde soll auf
     * einen Blick sehen, was zu holen ist, und trotzdem ein konkretes
     * naechstes Ziel haben. Ohne das Ziel verschwindet der Zugreiz, der die
     * Stempelkarte traegt ("noch zwei, dann ist der Kuchen drin").
     *
     * Das changeMessage uebernimmt die Rolle von "Karte voll": es meldet
     * sich, wenn ueberhaupt etwas einloesbar ist - nicht bei jeder Buchung,
     * sonst wird die Sperrbildschirm-Meldung zum Rauschen.
     */
    private PKGenericPassBuilder baueFelderPunkte(Card card, CustomerCard cc) {
        long stand = cc.getPointsX100();
        List<Reward> katalog = rewardService.list(card);
        Reward ziel = RewardService.naechstesZiel(katalog, stand);

        String lang = Texts.sprache(cc.getCustomer(), card.getShop());
        String standText = PointsMath.formatiere(stand);
        boolean etwasErreichbar = katalog.stream()
                .anyMatch(r -> r.getCostPointsX100() <= stand);

        // %@ ersetzt Apple durch den neuen Wert des Feldes.
        String changeMsg = etwasErreichbar
                ? Texts.t(lang, "pass.msg_points_ready")
                : Texts.t(lang, "pass.msg_points_update");

        var genericPass = PKGenericPass.builder()
                .passType(PKPassType.PKStoreCard)
                .headerFieldBuilder(PKField.builder()
                        .key("points-header").label(Texts.t(lang, "pass.points_label"))
                        .value(standText)
                        .changeMessage(changeMsg));

        if (ziel != null) {
            long fehlend = Math.max(0, ziel.getCostPointsX100() - stand);
            genericPass
                    .primaryFieldBuilder(PKField.builder()
                            .key("points-goal")
                            .label(fehlend > 0 ? Texts.t(lang, "pass.points_until_label") : Texts.t(lang, "pass.ready_label"))
                            .value(fehlend > 0
                                    ? PointsMath.formatiere(fehlend)
                                    : Texts.t(lang, "pass.ready")))
                    .secondaryFieldBuilder(PKField.builder()
                            .key("reward").label(Texts.t(lang, "pass.next_reward_label"))
                            .value(ziel.getName()));
        } else {
            // Leerer Katalog: nur der Stand, kein erfundenes Ziel. Ein Laden
            // ohne Praemien hat schlicht noch keines.
            genericPass.primaryFieldBuilder(PKField.builder()
                    .key("points-big").label(Texts.t(lang, "pass.points_label")).value(standText));
        }

        kundenFeld(genericPass, cc, lang);

        // ── Rueckseite: der ganze Katalog ─────────────────────────────────
        // Das sind die ERSTEN Rueckseitenfelder ueberhaupt in diesem Pass.
        // Sie liegen bewusst nur in diesem Zweig.
        for (Reward r : katalog) {
            boolean bezahlbar = r.getCostPointsX100() <= stand;
            genericPass.backFieldBuilder(PKField.builder()
                    .key("reward-" + r.getId())
                    .label(bezahlbar ? "\u2713 " + r.getName() : r.getName())
                    .value(PointsMath.formatiere(r.getCostPointsX100()) + " " + Texts.t(lang, "points.unit")));
        }

        genericPass.backFieldBuilder(PKField.builder()
                .key("rate").label(Texts.t(lang, "pass.rate_label"))
                .value(kursText(lang, card)));

        return genericPass;
    }

    /** Der Kurs im Klartext, damit der Kunde seine Punkte selbst nachrechnen
     *  kann. Unter einem Punkt pro Euro liest sich der Kehrwert besser. */
    private String kursText(String lang, Card card) {
        int kurs = card.getPointsPerEuroX100();
        if (kurs >= 100) {
            return Texts.t(lang, "pass.rate_per_euro", PointsMath.formatiere(kurs));
        }
        long euroProPunktX100 = Math.round(10000.0 / kurs);
        return Texts.t(lang, "pass.rate_inverse", PointsMath.formatiere(euroProPunktX100));
    }

    List<PKLocation> sperrbildschirmOrte(Shop shop, Card card, CustomerCard cc) {
        if (!shop.isLockScreenActive()) {
            return List.of();
        }
        String lang = Texts.sprache(cc.getCustomer(), shop);

        // Gesperrt: in Ladennaehe an das Geschenk erinnern - genau der Moment,
        // in dem der Kunde reingehen koennte. Die Stempel-Texte des Ladens
        // passen hier nicht ("Noch 10 Stempel bis ...").
        if (cc.isWillkommenOffen()) {
            String geschenk = cc.getWillkommenText() != null
                    ? cc.getWillkommenText() : Card.WILLKOMMEN_STANDARD;
            return orte(shop, cc, Texts.t(lang, "geo.gift", geschenk));
        }

        KartenFortschritt f = KartenFortschritt.von(card, cc, rewardService);
        // Ohne Praemie gibt es nichts Sinnvolles zu melden. Lieber keine
        // Ortsbindung als "Noch 0 Punkte bis: null".
        if (f == null) return List.of();

        String eigener = f.erreicht()
                ? shop.getLockScreenTextFull()
                : shop.getLockScreenTextProgress();

        String hinweis;
        if (eigener != null && !eigener.isBlank()) {
            hinweis = f.ersetze(eigener);
        } else {
            hinweis = f.erreicht()
                    ? Texts.t(lang, "geo.ready", f.belohnung())
                    : Texts.t(lang, "geo.progress", f.offen(), f.einheit(lang), f.belohnung());
        }

        return orte(shop, cc, hinweis);
    }

    /** Apple nimmt hoechstens zehn Orte pro Pass. */
    static final int MAX_ORTE = 10;

    /**
     * Hauptort plus weitere Orte (ShopOrt), alle mit demselben Text. Mehr als
     * zehn verwirft iOS - dann lieber die ersten zehn als gar keinen.
     */
    private List<PKLocation> orte(Shop shop, CustomerCard cc, String text) {
        if (ortRepo != null && scanLogRepo != null
                && com.example.stemplekarte.service.OrteService.kette(shop)) {
            return kettenOrte(shop, cc, text);
        }
        List<PKLocation> orte = new java.util.ArrayList<>();
        orte.add(PKLocation.builder()
                .latitude(shop.getLatitude())
                .longitude(shop.getLongitude())
                .relevantText(text)
                .build());
        if (ortRepo != null) {
            // Nur die geltenden Orte: senkt der Admin die Zahl (oder schaltet
            // eine Kette eine Filiale aus), verschwinden sie aus dem Pass,
            // ohne dass jemand sie loeschen muss.
            for (com.example.stemplekarte.model.ShopOrt o
                    : com.example.stemplekarte.service.OrteService.geltende(
                            shop, ortRepo.findByShopOrderByCreatedAtAsc(shop))) {
                if (orte.size() >= MAX_ORTE) break;
                orte.add(PKLocation.builder()
                        .latitude(o.getLatitude())
                        .longitude(o.getLongitude())
                        .relevantText(text)
                        .build());
            }
        }
        return orte;
    }

    /**
     * Kette: die zehn Filialen, die zu DIESEM Kunden passen (KettenOrte).
     * Vor dem ersten Stempel keine. Eine Abfrage je Pass, gedeckt durch den
     * Index idx_scanlog_kunde.
     */
    private List<PKLocation> kettenOrte(Shop shop, CustomerCard cc, String text) {
        String haupt = com.example.stemplekarte.service.FilialenService.HAUPT;
        List<KettenOrte.Filiale> waehlbar = new java.util.ArrayList<>();
        com.example.stemplekarte.model.Card karte = cc.getCard();
        if (shop.isHauptIstFiliale() && karte.giltIn(null)
                && shop.getLatitude() != null && shop.getLongitude() != null) {
            waehlbar.add(new KettenOrte.Filiale(haupt, shop.getLatitude(), shop.getLongitude()));
        }
        for (com.example.stemplekarte.model.ShopOrt o
                : com.example.stemplekarte.service.OrteService.geltende(
                        shop, ortRepo.findByShopOrderByCreatedAtAsc(shop))) {
            if (!karte.giltIn(o.getId())) continue;
            waehlbar.add(new KettenOrte.Filiale(o.getId(), o.getLatitude(), o.getLongitude()));
        }
        List<KettenOrte.Besuch> besuche = new java.util.ArrayList<>();
        for (Object[] r : scanLogRepo.besucheJeFiliale(
                shop.getId(), cc.getCustomer().getId(), cc.getCard().getId())) {
            besuche.add(new KettenOrte.Besuch(r[0] == null ? haupt : r[0].toString(),
                    ((Number) r[1]).longValue(), (java.time.Instant) r[2]));
        }
        List<PKLocation> orte = new java.util.ArrayList<>();
        for (KettenOrte.Filiale f : KettenOrte.waehle(waehlbar, besuche, MAX_ORTE)) {
            orte.add(PKLocation.builder()
                    .latitude(f.latitude())
                    .longitude(f.longitude())
                    .relevantText(text)
                    .build());
        }
        return orte;
    }

    private String rewardText(String lang, int stamps, int threshold, String rewardText) {
        return stamps >= threshold
                ? Texts.t(lang, "pass.reward_available", rewardText)
                : rewardText;
    }

    /**
     * #RRGGBB -> rgb(r,g,b), wie Apple es verlangt. Getrimmt und geprueft:
     * ' #8C0A0D' aus der Datenbank ging frueher roh in den Pass, Apple nahm
     * dann still seine Standardfarbe. Unsinn wird zur Kartenfarbe von Stampit.
     */
    /** null oder leer = null (Feld fehlt im Pass, Apple-Standard); Unsinn = Standardlila. */
    static String hexToRgb(String hex) {
        if (hex == null || hex.isBlank()) return null;
        String f = com.example.stemplekarte.model.Farbe.oder(hex, "#3C3489");
        int r = Integer.parseInt(f.substring(1, 3), 16);
        int g = Integer.parseInt(f.substring(3, 5), 16);
        int b = Integer.parseInt(f.substring(5, 7), 16);
        return "rgb(%d,%d,%d)".formatted(r, g, b);
    }
}