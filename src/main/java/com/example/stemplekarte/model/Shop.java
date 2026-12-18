package com.example.stemplekarte.model;

import jakarta.persistence.*;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "shops")
public class Shop {

    @Id
    @Column(length = 64)
    private String id;

    @Column(nullable = false, unique = true)
    private String email;

    // Nur ueber ShopRepository.passwortSetzen, zusammen mit tokenVersion: ein
    // frueher geladener Laden schriebe beim Speichern sonst das alte Passwort
    // zurueck und machte die alten Logins wieder gueltig.
    @Column(name = "password_hash", nullable = false, updatable = false)
    private String passwordHash;

    @Column(nullable = false)
    private String name;

    @Column(name = "logo_url")
    private String logoUrl;

    @Column(name = "hero_image_url")
    private String heroImageUrl;

    // Unbeschnittene Ausgangsbilder - fuer spaeteres erneutes Zuschneiden.
    @Column(name = "logo_original_url")
    private String logoOriginalUrl;

    @Column(name = "hero_original_url")
    private String heroOriginalUrl;

    @Column(name = "stamp_icon_original_url")
    private String stampIconOriginalUrl;

    @Column(name = "color_background", length = 32)
    private String colorBackground;

    @Column(name = "color_foreground", length = 32)
    private String colorForeground;

    @Column(name = "color_label", length = 32)
    private String colorLabel;

    // --- Karten-Design ---
    @Column(name = "wallet_style", length = 16)
    private String walletStyle;        // "grid" oder "number"

    @Column(name = "stamp_icon_type", length = 16)
    private String stampIconType;      // "preset" oder "upload"

    @Column(name = "stamp_preset", length = 32)
    private String stampPreset;        // "coffee","star","heart","dot","square"

    @Column(name = "stamp_icon_url")
    private String stampIconUrl;       // bei eigenem Bild

    @Column(name = "stamp_color", length = 32)
    private String stampColor;

    @Column(name = "empty_stamp_style", length = 16)
    private String emptyStampStyle;    // "number" oder "faded"

    @Column(nullable = false)
    private boolean active;

    @Column(name = "max_tokens", nullable = false, columnDefinition = "integer default 3")
    private int maxTokens = 3;

    // Reihenfolge im Admin-Panel, per Drag and Drop gesetzt. Ohne das kam
    // die Liste in der Reihenfolge der Datenbank - also praktisch zufaellig
    // und bei jedem Aufruf womoeglich anders.
    @Column(name = "sort_order", nullable = false, columnDefinition = "integer default 0")
    private int sortOrder = 0;

    // Sprache des Ladens: "de" oder "ar". null/leer = "de" (alle Bestandslaeden).
    // Steuert Kundenkarte, Anmeldeseite, Bestaetigungsseiten und E-Mails.
    // Nullable -> ddl-auto:update braucht keinen DB-Reset.
    @Column(name = "language", length = 5)
    private String language;

    // ── Sperrbildschirm-Erinnerung ────────────────────────────────────────
    // Ist die Karte voll, soll sie sich in Ladennaehe von selbst auf dem
    // Sperrbildschirm melden. Technisch: "locations" im Apple-Pass. Das Handy
    // erledigt den Rest, wir schicken keine Benachrichtigung.
    //
    // Pro Laden abschaltbar, weil es ohne Koordinaten nicht geht und nicht
    // jeder Laden das will. Alle drei Felder nullable -> ddl-auto:update
    // braucht keinen DB-Reset, Bestandslaeden bleiben unberuehrt (= aus).
    @Column(name = "lock_screen_enabled")
    private Boolean lockScreenEnabled;

    @Column(name = "latitude")
    private Double latitude;

    @Column(name = "longitude")
    private Double longitude;

    // Eigener Text fuer die Sperrbildschirm-Erinnerung. Zwei Faelle, weil die
    // Karte in beiden Zustaenden in Ladennaehe auftaucht: volle Karte und noch
    // am Sammeln. Leer/null = Standardtext (siehe ApplePassService).
    // Platzhalter: {belohnung} = Belohnungstext, {stempel} = fehlende Stempel.
    @Column(name = "lock_screen_text_full", length = 120)
    private String lockScreenTextFull;

    @Column(name = "lock_screen_text_progress", length = 120)
    private String lockScreenTextProgress;

    // Ab welcher Naehe iOS die Karte auf dem Sperrbildschirm anbietet, in
    // Metern (ApplePassService.ERLAUBTE_RADIEN). Null = Standard.
    @Column(name = "lock_screen_radius_meter")
    private Integer lockScreenRadiusMeter;

    // Rueckhol-Nachricht: wer so viele Tage nicht da war, bekommt eine
    // Wallet-Nachricht (RueckholService). Nullable -> Bestandslaeden = aus.
    @Column(name = "winback_enabled")
    private Boolean winbackEnabled;

    // Seit wann an. Nur Paesse, die danach ausgeliefert wurden, tragen das
    // Nachrichtenfeld - aeltere bekommen es erst still nachgereicht.
    @Column(name = "winback_enabled_at")
    private Instant winbackEnabledAt;

    @Column(name = "winback_days")
    private Integer winbackDays;

    // Eigener Text, Platzhalter wie beim Sperrbildschirm. Null = Standard.
    @Column(name = "winback_text", length = 160)
    private String winbackText;

    // Seit wann jeder neu gebaute Pass das Nachrichtenfeld traegt (Rueckhol
    // UND Kampagnen). Einmal gesetzt, bleibt es: schaltet der Laden Rueckhol
    // wieder aus, verlieren die Paesse das Feld nicht - sonst muesste die
    // naechste Kampagne alle iPhones erst wieder still auffrischen.
    @Column(name = "nachrichten_seit")
    private Instant nachrichtenSeit;

    // Sonntag aus der Statistik ausrechnen (Ø/Tag, staerkster/ruhigster Tag) -
    // viele Laeden haben sonntags zu, dann ist Sonntag trivial immer "ruhigster
    // Tag". Pro Laden vom Laden selbst umschaltbar; das Admin-Panel zeigt nur
    // den Wert, den der Laden gesetzt hat (kein eigener Schalter dort).
    @Column(name = "exclude_sunday_from_stats")
    private Boolean excludeSundayFromStats;

    // Eigene Farbe fuer den Ladennamen (#RRGGBB). Null = wie bisher: auf der
    // Kundenseite die Kontrastfarbe, im Apple-Pass die Textfarbe der Karte.
    @Column(name = "name_color", length = 7)
    private String nameColor;

    // Link zur Google-Bewertung ("Bewerte uns"). Steht auf der Anmeldeseite
    // und der Kartenseite des Kunden. Null = kein Link.
    @Column(name = "google_review_url", length = 500)
    private String googleReviewUrl;

    // Anmeldeformular: welche Zusatzfelder abgefragt werden. OFF / OPTIONAL /
    // REQUIRED, null = OFF. Name und E-Mail sind immer Pflicht.
    @Column(name = "signup_birthday", length = 10)
    private String signupBirthday;

    @Column(name = "signup_phone", length = 10)
    private String signupPhone;

    // Karte ohne Anmeldung: der Kunde tippt nichts, ein Tipp auf "Karte
    // holen" reicht. Null = aus (wie bisher mit Name und E-Mail).
    @Column(name = "signup_ohne_mail")
    private Boolean signupOhneMail;

    // Automatischer Geburtstagsgruss: am Geburtstag eine Kampagne an alle
    // Karten, die heute Geburtstag haben (GeburtstagsService). Null = aus.
    @Column(name = "birthday_greeting_enabled")
    private Boolean birthdayGreetingEnabled;

    @Column(name = "birthday_greeting_text", length = 160)
    private String birthdayGreetingText;

    // Bewertungs-Erinnerung: ab dem wievielten Besuch die Karte einmalig
    // "Magst du uns bei Google bewerten?" bekommt (BewertungsErinnerungService).
    // Null oder 0 = aus.
    @Column(name = "review_reminder_visits")
    private Integer reviewReminderVisits;

    // Wie viele weitere Orte (ShopOrt) der Laden anlegen darf - vom Admin je
    // nach Tarif gesetzt. Null = 0 = Funktion nicht freigeschaltet.
    @Column(name = "max_orte")
    private Integer maxOrte;

    // Vom Admin: fuer diesen Laden geht KEINE E-Mail raus - nicht an Kunden,
    // nicht an den Laden, kein Newsletter. Push auf die Wallet-Karte bleibt.
    // Karten gibt es dann nur ohne Anmeldung. Null = Mails an.
    @Column(name = "mails_aus")
    private Boolean mailsAus;

    // Nur Tarif Kette: wie viele Scanner-Geraete JE FILIALE erlaubt sind (vom
    // Admin). Null = Standard. Bei allen anderen Laeden zaehlt maxTokens.
    @Column(name = "max_tokens_je_filiale")
    private Integer maxTokensJeFiliale;

    // Nur Tarif Kette: zaehlt der Hauptstandort selbst als Filiale (mit
    // Kunden, Statistik, Login)? Null = ja, wie bei jedem anderen Laden.
    // Nein, wenn der Hauptstandort nur die Zentrale ist.
    @Column(name = "haupt_ist_filiale")
    private Boolean hauptIstFiliale;

    // Vom Admin befreit: kein Ladenort noetig, keine Geo-Pruefung beim Scan.
    // Null = nicht befreit, also Pflicht wie fuer alle.
    @Column(name = "geo_befreit")
    private Boolean geoBefreit;

    // Kundengruppen (service.Kundengruppe): ab wie vielen Besuchen jemand
    // Stammgast ist, nach wie vielen Tagen ohne Besuch er "wird ruhig" bzw.
    // "verloren" ist. Null = Standard (5 / 30 / 90).
    @Column(name = "gruppe_stamm_ab")
    private Integer gruppeStammAb;

    @Column(name = "gruppe_ruhig_tage")
    private Integer gruppeRuhigTage;

    @Column(name = "gruppe_verloren_tage")
    private Integer gruppeVerlorenTage;

    // Tagesangebot: ein Satz, der bis Tagesende auf der Karte steht
    // (Rueckseite bei Apple, Textbaustein bei Google) und beim Setzen als
    // Kampagne aufs Handy geht. tagesangebotAm != null = Laden hat die
    // Funktion je benutzt, dann traegt jeder Pass das Feld (auch leer).
    @Column(name = "tagesangebot_text", length = 80)
    private String tagesangebotText;

    @Column(name = "tagesangebot_am")
    private Instant tagesangebotAm;

    @Column(name = "tagesangebot_bis")
    private Instant tagesangebotBis;

    // Schnittstelle (API-Schluessel, Webhooks): vom Admin je Tarif
    // freigeschaltet. Null = aus. Webhook-URL und Geheimnis setzt der Laden.
    @Column(name = "api_freigeschaltet")
    private Boolean apiFreigeschaltet;

    // Tarif (model.Tarif): BASIC, PRO oder KETTE, vom Admin gesetzt.
    // Null = Tarif.STANDARD (Pro), damit Bestandslaeden nichts verlieren.
    @Column(name = "tarif", length = 10)
    private String tarif;

    // Gratis-Testphase: bis wann. Null = keine (bezahlt oder Bestandsladen).
    // Nach Ablauf sind Scanner und Nachrichten gesperrt (TarifPruefung).
    @Column(name = "test_bis")
    private Instant testBis;

    // Welche Erinnerungs-Mail zur Testphase zuletzt raus ist
    // (TestphaseErinnerungService): null = keine, 1 = eine Woche vorher,
    // 4 = einen Tag vorher, 2 = Test vorbei, 3 = gesperrt.
    @Column(name = "test_mail_stufe")
    private Integer testMailStufe;

    // Hatte der Laden einen Gratis-Zeitraum? true = Gratis-Monat bei der
    // Anlage oder Tage vom Admin, false = ohne angelegt (E-Mail hatte schon
    // einen, ShopService.anlegen). Null = vor diesem Feld angelegt, siehe
    // hatteGratisMonat(). Nur fuer Texte ("Dein Gratis-Monat ist vorbei").
    @Column(name = "gratis_monat")
    private Boolean gratisMonat;

    // Selbst-Stempeln am Tablet (Rolle KIOSK): so viele Stunden ist eine
    // Karte nach einem Stempel gesperrt. Null = KIOSK_SPERRE_STANDARD.
    @Column(name = "kiosk_sperre_stunden")
    private Integer kioskSperreStunden;

    // Demo-Laden fuer die Website: Besucher holen sich eine Karte und
    // stempeln sich selbst (DemoService). Vom Admin gesetzt. Null = nein.
    @Column(name = "demo")
    private Boolean demo;

    // Guthabenkarte fuer diesen Laden, vom Admin. Null = aus. Wirkt nur
    // zusammen mit GUTHABEN_AKTIV (GuthabenSchalter) und nur auf NEUES Geld:
    // abbuchen, Stand, Ruecknahme und Gutscheine einloesen gehen immer.
    @Column(name = "guthaben_aktiv")
    private Boolean guthabenAktiv;

    // Tagesgrenze fuer Guthaben (je Geraet, ganzer Laden, Tag der letzten
    // Mail). Seit 17.12.2026 nicht mehr genutzt: Guthaben entsteht nur im
    // Laden (GuthabenStandort). Die Spalten bleiben mit ihren alten Werten
    // stehen (ddl-auto update), gelesen und geschrieben wird hier nichts mehr.
    @SuppressWarnings("unused")
    @Column(name = "guthaben_tagesgrenze_cents", insertable = false, updatable = false)
    private Long guthabenTagesgrenzeCents;

    @SuppressWarnings("unused")
    @Column(name = "guthaben_ladengrenze_cents", insertable = false, updatable = false)
    private Long guthabenLadengrenzeCents;

    @SuppressWarnings("unused")
    @Column(name = "guthaben_grenz_mail_am", insertable = false, updatable = false)
    private java.time.LocalDate guthabenGrenzMailAm;

    // Tagesgrenze fuer neues Guthaben, die der Inhaber selbst festlegt
    // (GuthabenTagesgrenze, seit 18.12.2026). Null = keine Grenze, so stehen
    // alle Laeden bis zur ersten Einstellung. Eigene Spalte statt der alten
    // oben: dort stehen noch Werte von vor dem 17.12., die sonst ungefragt
    // wieder gaelten. Nur ueber ShopRepository.guthabenTagesgrenzeSetzen
    // schreibbar: viele Wege speichern einen frueher geladenen Laden und
    // schrieben sonst den alten Wert zurueck.
    @Column(name = "guthaben_tagesgrenze_laden_cents", insertable = false, updatable = false)
    private Long guthabenTagesgrenzeLadenCents;

    // Bis zu welchem Tag die Tagesmail zum Guthaben verschickt ist. Wie oben
    // nur gezielt geschrieben (ShopRepository.guthabenMailVormerken).
    @Column(name = "guthaben_mail_bis", insertable = false, updatable = false)
    private java.time.LocalDate guthabenMailBis;

    // Zaehlt mit jedem neuen Passwort hoch. Logins tragen die Nummer (Claim
    // "ver"), aeltere gelten danach nicht mehr (JwtAuthFilter). Null = 0, wie
    // ein Login von vor dieser Spalte: beim Einfuehren fliegt niemand raus.
    @Column(name = "token_version", updatable = false)
    private Integer tokenVersion;

    // Ordner im Admin-Panel (z. B. Kunde, Interessent, Intern). Nur fuer den
    // Betreiber zum Einordnen, wirkt sonst nirgends. Null = ohne Ordner.
    @Column(name = "admin_ordner", length = 40)
    private String adminOrdner;

    // Archiviert im Admin-Panel: der Laden verschwindet aus allen Listen und
    // Zahlen des Admin-Panels und steht nur noch unter "Archiviert". Wirkt
    // NUR dort - Login, Stempeln, Wallet, Zahlung und die Loeschung nach
    // Vertragsende (LadenLoeschService) laufen unveraendert. Eigenes Feld
    // statt Ordner, damit der Ordner beim Zurueckholen erhalten bleibt.
    // Null = nicht archiviert.
    @Column(name = "archiviert_am")
    private Instant archiviertAm;

    // Abo: bis einschliesslich welchem Tag bezahlt ist (AboService). Null =
    // kein Abo erfasst (Tester, Demo, kostenlose Laeden) - dann passiert
    // nichts. Nur eine Markierung fuer den Betreiber: ein ueberschrittenes
    // Datum sperrt NICHTS. Gesperrt wird weiter nur von Hand (active) oder
    // ueber die Testphase (testBis).
    @Column(name = "paid_until")
    private java.time.LocalDate paidUntil;

    // Ein Tarif (service.Preis): vom Admin fest eingetragener Monatspreis in
    // Cent, netto. Null = die Rechnung gilt. Fuer Bestandslaeden, deren
    // Preis bleibt.
    @Column(name = "fester_preis_cent")
    private Integer festerPreisCent;

    // Zahlung per SEPA-Lastschrift ueber Stripe (service.ZahlungService).
    // Alles null = der Laden hat keine Zahlung eingerichtet. Die IBAN liegt
    // nur bei Stripe, hier stehen nur die Kennungen.
    @Column(name = "stripe_customer_id", length = 64)
    private String stripeCustomerId;

    @Column(name = "stripe_subscription_id", length = 64)
    private String stripeSubscriptionId;

    // Status des Abos bei Stripe: trialing, active, past_due, unpaid, canceled ...
    @Column(name = "stripe_status", length = 30)
    private String stripeStatus;

    // service.Preis.Zahlweise: MONAT, JAHR oder ZWEI_JAHRE.
    @Column(name = "zahlweise", length = 12)
    private String zahlweise;

    // Ende des laufenden Zeitraums bei Stripe = naechste Abbuchung.
    @Column(name = "stripe_periode_bis")
    private Instant stripePeriodeBis;

    // Der Laden hat gekuendigt: das Abo endet mit dem laufenden Zeitraum.
    @Column(name = "stripe_kuendigung")
    private Boolean stripeKuendigung;

    // Rabatt auf dem Abo bei Stripe (Promo-Code, im Stripe-Dashboard angelegt,
    // vom Laden auf der Bezahlseite eingegeben). Kennung und Text, wie der
    // Laden ihn eingetippt hat. Null = kein Rabatt. Nur zur Anzeige im Admin.
    @Column(name = "stripe_promo_id", length = 64)
    private String stripePromoId;

    @Column(name = "stripe_promo_code", length = 100)
    private String stripePromoCode;

    // Ab hier sind Scanner und Nachrichten gesperrt, weil eine Abbuchung
    // fehlgeschlagen ist oder das Abo beendet wurde. Null = keine Frist.
    @Column(name = "zahlung_gesperrt_ab")
    private Instant zahlungGesperrtAb;

    // Warum zahlungGesperrtAb gesetzt ist: AUSFALL (Lastschrift geplatzt
    // oder zurueckgeholt) oder ENDE (Abo beendet). Eine Sperre wegen Ausfall
    // faellt erst mit einer bezahlten Rechnung, nicht schon mit einem neuen
    // Abo. PREIS: Frist nach Anheben des Preises von 0 Euro (sperrt wie ENDE,
    // ist aber keine Kuendigung, also kein Vertragsende). Null = Stand von vor
    // diesem Feld, verhaelt sich wie ENDE.
    @Column(name = "zahlung_sperr_grund", length = 12)
    private String zahlungSperrGrund;

    // Wann der Ausfall kam, der zahlungGesperrtAb den Grund AUSFALL gab. Faellt
    // eine Lastschrift erst nach der Kuendigung aus, bleibt das alte Datum der
    // Sperre stehen; die drei Monate bis zur Loeschung (NichtzahlerLoeschung)
    // zaehlen dann ab hier. Weitere Ausfaelle derselben Sperre aendern es
    // nicht. Gehoert zur Zahlungsfrist, auch waehrend einer Loeschsperre.
    // Null = kein Ausfall oder Stand von vor diesem Feld.
    @Column(name = "ausfall_seit")
    private Instant ausfallSeit;

    // Der Inhaber hat "Konto loeschen" bestaetigt. Ab da gesperrt (Grund
    // LOESCHUNG), nach LOESCH_FRIST_TAGE loescht LoeschAufraeumer den Laden.
    // Null = keine Loeschung beantragt.
    @Column(name = "loeschung_beantragt_am")
    private Instant loeschungBeantragtAm;

    // Sperre wegen Zahlung waehrend einer Loeschung (Frist und Grund, beides
    // null = keine). Der Antrag legt LOESCHUNG darueber; was danach Stripe,
    // eine Ueberweisung oder der Admin an der Zahlungsfrist aendern, landet
    // hier. Nimmt der Admin den Antrag zurueck, gilt genau dieser Stand.
    // Sonst waere eine geplatzte Lastschrift (AUSFALL) mit "Konto loeschen,
    // Support macht es rueckgaengig" erledigt.
    @Column(name = "vor_loeschung_gesperrt_ab")
    private Instant vorLoeschungGesperrtAb;

    @Column(name = "vor_loeschung_sperr_grund", length = 12)
    private String vorLoeschungSperrGrund;

    // Lief beim Antrag ein Stripe-Abo? Dann hat erst der Antrag es beendet,
    // und beim Zuruecknehmen gilt die Frist nach Abo-Ende. Null = nein.
    @Column(name = "vor_loeschung_abo_lief")
    private Boolean vorLoeschungAboLief;
    // Vertragsende (service.LadenLoeschService): ab hier laufen die Tage bis
    // zur Loeschung der Laden-Daten. Nie von Hand gesetzt, sondern aus dem
    // Stand abgeleitet (vertragEndeAbgleichen). Null = Vertrag laeuft oder
    // das Ende ist nicht eindeutig - dann wird nichts geloescht.
    @Column(name = "vertrag_ende_am")
    private Instant vertragEndeAm;

    // Wann die Mail "deine Daten werden geloescht" an den Laden ging. Null =
    // noch keine. Faellt weg, sobald sich das Vertragsende aendert.
    @Column(name = "loesch_mail_am")
    private Instant loeschMailAm;

    // Loeschung nach drei Monaten ohne Zahlung (service.NichtzahlerLoeschung):
    // wann die Mail davor rausging und zu welcher Sperre (Zeitpunkt, ab dem
    // gesperrt war). Zahlt der Laden, gibt es diese Sperre nicht mehr, und die
    // Mail zaehlt nicht. Beides null = keine Mail.
    @Column(name = "nichtzahler_mail_am")
    private Instant nichtzahlerMailAm;

    @Column(name = "nichtzahler_mail_sperre")
    private Instant nichtzahlerMailSperre;

    @Column(name = "webhook_url", length = 500)
    private String webhookUrl;

    @Column(name = "webhook_secret", length = 64)
    private String webhookSecret;

    // AGB-Zustimmung (service.AgbService): welche Fassung der Inhaber
    // akzeptiert hat, wann und mit welchem Login (E-Mail des Inhaber-Kontos
    // zum Zeitpunkt der Zustimmung). Alles null = noch nie zugestimmt.
    // Nur ein Nachweis: nichts im Backend sperrt, wenn das fehlt.
    @Column(name = "agb_version", length = 40)
    private String agbVersion;

    @Column(name = "agb_akzeptiert_am")
    private Instant agbAkzeptiertAm;

    @Column(name = "agb_akzeptiert_von", length = 255)
    private String agbAkzeptiertVon;

    // AVV-Zustimmung (Rechtspruefung Frage 3 und 4): Fassung und Zeitpunkt.
    // Kommt immer zusammen mit der AGB-Zustimmung (agbAkzeptiertVon gilt fuer
    // beide). Den genauen Haken-Text und die Sprache haelt ZustimmungNachweis.
    @Column(name = "avv_version", length = 40)
    private String avvVersion;

    @Column(name = "avv_akzeptiert_am")
    private Instant avvAkzeptiertAm;

    // Inhaber des Ladens (Vor- und Nachname). Mit Name und Adresse bestimmt
    // er den Verantwortlichen im AVV (Art. 28 DSGVO) und steht in Stampits
    // eigenem Verzeichnis (Art. 30 Abs. 2). Neue Laeden geben ihn im ersten
    // Schritt des Assistenten an, Bestandslaeden im AGB-Dialog oder im Profil.
    @Column(name = "inhaber", length = 100)
    private String inhaber;

    // Selbst-Anmeldung (service.SelbstAnmeldungService, Einrichtungs-
    // Assistent). Alles null bei Laeden, die der Admin angelegt hat - die
    // sehen weder Assistent noch Schild im Admin-Panel.
    @Column(name = "selbst_angemeldet_am")
    private Instant selbstAngemeldetAm;

    // "Strasse Nr, PLZ Ort" aus dem Assistenten. Die Koordinaten daraus
    // stehen in latitude/longitude (Standort-Pflicht beim Scannen).
    @Column(name = "adresse", length = 200)
    private String adresse;

    // Branche aus dem Assistenten (service.KartenVorlage), z.B. CAFE.
    @Column(name = "branche", length = 20)
    private String branche;

    // Assistent abgeschlossen oder uebersprungen. Danach nie wieder zeigen.
    @Column(name = "einrichtung_fertig_am")
    private Instant einrichtungFertigAm;

    // Letzte Hinweis-Mail "Du hast schon ein Konto" der Selbst-Anmeldung.
    // Hoechstens eine je Tag (SelbstAnmeldungService): sonst liesse sich die
    // Adresse eines Ladens ueber das offene Formular mit Mails zuschuetten.
    // In der Datenbank statt im Speicher, damit ein Neustart nicht zuruecksetzt.
    @Column(name = "anmelde_hinweis_am")
    private Instant anmeldeHinweisAm;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Shop() {}

    public static Shop create(String email, String passwordHash, String name, int maxTokens) {
        Shop s = new Shop();
        s.id = "SHOP-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        s.email = email;
        s.passwordHash = passwordHash;
        s.name = name;
        s.logoUrl = null;
        s.heroImageUrl = null;
        s.colorBackground = "#3C3489";
        s.colorForeground = "#FFFFFF";
        s.colorLabel = "#FAC875";
        s.walletStyle = "number";
        s.stampIconType = "preset";
        s.stampPreset = "coffee";
        s.stampIconUrl = null;
        s.stampColor = "#6F4E37";
        s.emptyStampStyle = "number";
        s.active = true;
        s.maxTokens = maxTokens;
        s.createdAt = Instant.now();
        s.updatedAt = s.createdAt;
        return s;
    }

    public void update(String name, String logoUrl, String colorBackground,
                       String colorForeground, String colorLabel) {
        if (name != null && !name.isBlank()) this.name = name;
        if (logoUrl != null) this.logoUrl = logoUrl;
        // Getrimmt und geprueft wie bei der Karte (Farbe#pruefe): neue Karten erben diese Farben.
        String bg = Farbe.pruefe(colorBackground);
        String fg = Farbe.pruefe(colorForeground);
        String label = Farbe.pruefe(colorLabel);
        if (bg != null) this.colorBackground = bg;
        if (fg != null) this.colorForeground = fg;
        if (label != null) this.colorLabel = label;
        this.updatedAt = Instant.now();
    }

    public void updateDesign(String walletStyle, String stampIconType, String stampPreset,
                             String stampColor, String emptyStampStyle) {
        if (walletStyle != null) this.walletStyle = walletStyle;
        if (stampIconType != null) this.stampIconType = stampIconType;
        if (stampPreset != null) this.stampPreset = stampPreset;
        if (stampColor != null) this.stampColor = stampColor;
        if (emptyStampStyle != null) this.emptyStampStyle = emptyStampStyle;
        this.updatedAt = Instant.now();
    }

    public void setActive(boolean active) {
        if (active != this.active) loeschWarnungVerfaellt();
        this.active = active;
        this.updatedAt = Instant.now();
    }


    /**
     * Login-Adresse des Ladens. Nur ueber AdminZugangService.emailAendern
     * aufrufen: dort wird sie klein geschrieben, geprueft und auf Dopplung
     * getestet. Der Login sucht nach der klein geschriebenen Adresse.
     */
    public void setEmail(String email) {
        this.email = email;
        this.updatedAt = Instant.now();
    }

    public void setMaxTokens(int maxTokens) {
        this.maxTokens = maxTokens;
        this.updatedAt = Instant.now();
    }

    public int getSortOrder() { return sortOrder; }

    /**
     * Setzt die Position im Admin-Panel. Ruehrt updatedAt bewusst NICHT an:
     * Umsortieren ist keine Aenderung am Laden selbst.
     */
    public void setSortOrder(int sortOrder) {
        this.sortOrder = sortOrder;
    }

    public void setHeroImageUrl(String heroImageUrl) {
        this.heroImageUrl = heroImageUrl;
        this.updatedAt = Instant.now();
    }

    public void setStampIconUrl(String stampIconUrl) {
        this.stampIconUrl = stampIconUrl;
        this.updatedAt = Instant.now();
    }

    public void setLogoOriginalUrl(String v) { this.logoOriginalUrl = v; this.updatedAt = Instant.now(); }
    public void setHeroOriginalUrl(String v) { this.heroOriginalUrl = v; this.updatedAt = Instant.now(); }
    public void setStampIconOriginalUrl(String v) { this.stampIconOriginalUrl = v; this.updatedAt = Instant.now(); }
    public String getLogoOriginalUrl() { return logoOriginalUrl; }
    public String getHeroOriginalUrl() { return heroOriginalUrl; }
    public String getStampIconOriginalUrl() { return stampIconOriginalUrl; }

    public String getId() { return id; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public String getName() { return name; }
    public String getLogoUrl() { return logoUrl; }
    public String getHeroImageUrl() { return heroImageUrl; }
    public String getColorBackground() { return colorBackground; }
    public String getColorForeground() { return colorForeground; }
    public String getColorLabel() { return colorLabel; }
    public String getWalletStyle() { return walletStyle; }
    public String getStampIconType() { return stampIconType; }
    public String getStampPreset() { return stampPreset; }
    public String getStampIconUrl() { return stampIconUrl; }
    public String getStampColor() { return stampColor; }
    public String getEmptyStampStyle() { return emptyStampStyle; }
    public boolean isActive() { return active; }
    public int getMaxTokens() { return maxTokens; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    public String getLanguage() { return language; }
    public void setLanguage(String language) { this.language = language; }
    /** null/leer (Bestandslaeden) gilt als Deutsch. */
    public String getLanguageOrDefault() {
        return (language == null || language.isBlank()) ? "de" : language;
    }

    // ── Sperrbildschirm-Erinnerung ────────────────────────────────────────

    public Boolean getLockScreenEnabled() { return lockScreenEnabled; }
    public Double getLatitude() { return latitude; }
    public Double getLongitude() { return longitude; }

    /**
     * An ist die Erinnerung nur, wenn der Laden sie eingeschaltet hat UND
     * Koordinaten hinterlegt sind. Ohne Koordinaten gibt es nichts, worauf
     * sich das Handy beziehen koennte - dann ist der Schalter wirkungslos.
     */
    public boolean isLockScreenActive() {
        return Boolean.TRUE.equals(lockScreenEnabled)
                && latitude != null && longitude != null;
    }

    /**
     * Koordinaten setzen und Schalter umlegen. Schaltet der Laden ab, bleiben
     * die Koordinaten stehen - beim Wiedereinschalten muss er sie nicht neu
     * erfassen.
     */
    public void updateLockScreen(Boolean enabled, Double latitude, Double longitude) {
        if (enabled != null) this.lockScreenEnabled = enabled;
        if (latitude != null) this.latitude = latitude;
        if (longitude != null) this.longitude = longitude;
        this.updatedAt = Instant.now();
    }

    public String getLockScreenTextFull() { return lockScreenTextFull; }
    public String getLockScreenTextProgress() { return lockScreenTextProgress; }

    public Integer getLockScreenRadiusMeter() { return lockScreenRadiusMeter; }

    public void updateLockScreenRadius(int meter) {
        this.lockScreenRadiusMeter = meter;
        this.updatedAt = Instant.now();
    }

    /** Leerer Text = zurueck auf den Standardtext. */
    public void updateLockScreenTexts(String full, String progress) {
        this.lockScreenTextFull = (full == null || full.isBlank()) ? null : full.trim();
        this.lockScreenTextProgress = (progress == null || progress.isBlank()) ? null : progress.trim();
        this.updatedAt = Instant.now();
    }

    // ── Rueckhol-Nachricht ────────────────────────────────────────────────

    public boolean isRueckholAktiv() { return Boolean.TRUE.equals(winbackEnabled); }
    public Instant getWinbackEnabledAt() { return winbackEnabledAt; }
    public Integer getWinbackDays() { return winbackDays; }
    public String getWinbackText() { return winbackText; }

    public void updateRueckhol(boolean enabled, int days, String text) {
        if (enabled && !isRueckholAktiv()) {
            this.winbackEnabledAt = Instant.now();
            nachrichtenEinschalten(this.winbackEnabledAt);
        }
        this.winbackEnabled = enabled;
        this.winbackDays = days;
        this.winbackText = (text == null || text.isBlank()) ? null : text.trim();
        this.updatedAt = Instant.now();
    }

    // ── Nachrichtenfeld (Rueckhol + Kampagnen) ──────────────────────────

    public Instant getNachrichtenSeit() { return nachrichtenSeit; }

    /** Nur das erste Mal zaehlt: davor gebaute Paesse haben das Feld nicht. */
    public void nachrichtenEinschalten(Instant jetzt) {
        if (this.nachrichtenSeit == null) this.nachrichtenSeit = jetzt;
    }

    /** Traegt ein jetzt gebauter Pass dieses Ladens das Feld "nachricht"? */
    public boolean hatNachrichtenFeld() {
        return isRueckholAktiv() || getNachrichtenSeit() != null;
    }

    /**
     * Seit wann Paesse das Feld tragen. Null = noch nie. Bestandslaeden mit
     * Rueckhol von vor der Spalte nachrichten_seit haben nur winbackEnabledAt -
     * das gilt dann, solange Rueckhol an ist.
     */
    public Instant nachrichtenFeldSeit() {
        Instant seit = getNachrichtenSeit();
        Instant rueckhol = isRueckholAktiv() ? getWinbackEnabledAt() : null;
        if (seit == null) return rueckhol;
        if (rueckhol == null) return seit;
        return rueckhol.isBefore(seit) ? rueckhol : seit;
    }

    // ── Standort-Pflicht ────────────────────────────────────────────────

    public boolean isGeoBefreit() { return Boolean.TRUE.equals(geoBefreit); }

    public void setGeoBefreit(boolean befreit) {
        this.geoBefreit = befreit;
        this.updatedAt = Instant.now();
    }

    // ── Farbe des Ladennamens ───────────────────────────────────────────

    public String getNameColor() { return nameColor; }

    /** Null oder leer = automatisch. Geprueft wird im ShopService. */
    public void updateNameColor(String color) {
        this.nameColor = (color == null || color.isBlank()) ? null : color.trim().toUpperCase();
        this.updatedAt = Instant.now();
    }

    // ── Google-Bewertung ────────────────────────────────────────────────

    public String getGoogleReviewUrl() { return googleReviewUrl; }

    /** Null oder leer = kein Link. Geprueft wird im ShopService. */
    public void updateGoogleReviewUrl(String url) {
        this.googleReviewUrl = (url == null || url.isBlank()) ? null : url.trim();
        this.updatedAt = Instant.now();
    }

    // ── Anmeldefelder ───────────────────────────────────────────────────

    public static final String FELD_AUS = "OFF";
    public static final String FELD_OPTIONAL = "OPTIONAL";
    public static final String FELD_PFLICHT = "REQUIRED";

    public String getSignupBirthday() { return signupBirthday != null ? signupBirthday : FELD_AUS; }
    public String getSignupPhone() { return signupPhone != null ? signupPhone : FELD_AUS; }

    /** Werte geprueft im ShopService. */
    public void updateAnmeldefelder(String birthday, String phone) {
        this.signupBirthday = birthday;
        this.signupPhone = phone;
        this.updatedAt = Instant.now();
    }

    public boolean isAnmeldungOhneMail() { return Boolean.TRUE.equals(signupOhneMail); }

    public boolean isMailsAus() { return Boolean.TRUE.equals(mailsAus); }

    /** Vom Admin. */
    public void setMailsAus(boolean aus) {
        this.mailsAus = aus;
        this.updatedAt = Instant.now();
    }


    public void updateAnmeldungOhneMail(boolean an) {
        this.signupOhneMail = an;
        this.updatedAt = Instant.now();
    }

    // ── Geburtstagsgruss ────────────────────────────────────────────────

    public static final String GEBURTSTAG_STANDARD =
            "Alles Gute zum Geburtstag! Schau heute bei uns vorbei, es wartet eine kleine Überraschung auf dich.";

    public boolean isGeburtstagsgrussAktiv() { return Boolean.TRUE.equals(birthdayGreetingEnabled); }
    public String getBirthdayGreetingText() { return birthdayGreetingText; }

    /** Text des Grusses, eigener oder Standard. */
    public String geburtstagsText() {
        return (birthdayGreetingText != null && !birthdayGreetingText.isBlank())
                ? birthdayGreetingText : GEBURTSTAG_STANDARD;
    }

    public void updateGeburtstagsgruss(boolean enabled, String text) {
        this.birthdayGreetingEnabled = enabled;
        this.birthdayGreetingText = (text == null || text.isBlank()) ? null : text.trim();
        this.updatedAt = Instant.now();
    }

    // ── Bewertungs-Erinnerung ───────────────────────────────────────────

    /** 0 = aus, sonst ab dem wievielten Besuch. */
    public int getBewertungErinnerungAb() {
        return reviewReminderVisits != null ? Math.max(0, reviewReminderVisits) : 0;
    }

    /** Bereich prueft der ShopService. */
    public void updateBewertungErinnerung(int ab) {
        this.reviewReminderVisits = ab;
        this.updatedAt = Instant.now();
    }

    public static final int KIOSK_SPERRE_STANDARD = 2;
    public static final int KIOSK_SPERRE_MAX = 24;
    /** 0 = keine Sperre. Am Scan-Display gilt dann nur: ein Code, ein Stempel (KioskService). */
    public static final int KIOSK_SPERRE_KEINE = 0;

    /** Wie lange eine Karte nach einem Stempel gesperrt ist; 0 Stunden = gar nicht. */
    public static Duration kioskSperreDauer(int stunden) {
        return stunden <= KIOSK_SPERRE_KEINE ? Duration.ZERO : Duration.ofHours(stunden);
    }

    /** Stunden Sperre nach einem Stempel am Tablet, 0 (keine) bis 24. */
    public int getKioskSperreStunden() {
        return kioskSperreStunden != null ? kioskSperreStunden : KIOSK_SPERRE_STANDARD;
    }

    public void updateKioskSperre(int stunden) {
        this.kioskSperreStunden = stunden;
        this.updatedAt = Instant.now();
    }

    // ── Weitere Orte (Tarif) ────────────────────────────────────────────

    public int getMaxOrte() { return maxOrte != null ? Math.max(0, maxOrte) : 0; }

    /** Vom Admin. Bereich prueft der Aufrufer. */
    public void setMaxOrte(int maxOrte) {
        this.maxOrte = maxOrte;
        this.updatedAt = Instant.now();
    }

    public static final int GERAETE_JE_FILIALE_STANDARD = 5;
    public static final int GERAETE_JE_FILIALE_MAX = 50;

    public int getMaxTokensJeFiliale() {
        if (maxTokensJeFiliale == null) return GERAETE_JE_FILIALE_STANDARD;
        return Math.max(1, Math.min(GERAETE_JE_FILIALE_MAX, maxTokensJeFiliale));
    }

    /** Vom Admin. Bereich prueft der Aufrufer. */
    public void setMaxTokensJeFiliale(int anzahl) {
        this.maxTokensJeFiliale = anzahl;
        this.updatedAt = Instant.now();
    }

    /** Nur im Tarif Kette von Belang; sonst immer ja. */
    public boolean isHauptIstFiliale() { return !Boolean.FALSE.equals(hauptIstFiliale); }

    public void setHauptIstFiliale(boolean ja) {
        this.hauptIstFiliale = ja;
        this.updatedAt = Instant.now();
    }

    // ── Tagesangebot ────────────────────────────────────────────────────

    public static final int TAGESANGEBOT_MAX = 80;

    /** Das Angebot, solange es gilt; sonst null. */
    public String tagesangebot(Instant jetzt) {
        if (tagesangebotText == null || tagesangebotBis == null) return null;
        return jetzt.isBefore(tagesangebotBis) ? tagesangebotText : null;
    }

    /** Je benutzt: dann steht das Feld dauerhaft im Pass (leer oder mit Angebot). */
    public boolean hatTagesangebotFeld() { return tagesangebotAm != null; }

    public String getTagesangebotText() { return tagesangebotText; }
    public Instant getTagesangebotAm() { return tagesangebotAm; }
    public Instant getTagesangebotBis() { return tagesangebotBis; }

    /** Laenge prueft der TagesangebotService. */
    public void setzeTagesangebot(String text, Instant jetzt, Instant bis) {
        this.tagesangebotText = text;
        this.tagesangebotAm = jetzt;
        this.tagesangebotBis = bis;
        this.updatedAt = jetzt;
    }

    /** Angebot weg, das Feld bleibt (tagesangebotAm steht). */
    public void loescheTagesangebot(Instant jetzt) {
        this.tagesangebotText = null;
        this.tagesangebotBis = null;
        this.updatedAt = jetzt;
    }

    // ── Schnittstelle ───────────────────────────────────────────────────

    public boolean isApiFreigeschaltet() { return Boolean.TRUE.equals(apiFreigeschaltet); }

    /** Vom Admin. */
    public void setApiFreigeschaltet(boolean frei) {
        this.apiFreigeschaltet = frei;
        this.updatedAt = Instant.now();
    }

    /** Schnittstelle nutzbar: vom Admin freigeschaltet UND im Tarif enthalten. */
    public boolean isApiAktiv() { return isApiFreigeschaltet() && getTarif().erlaubt(Tarif.Funktion.API); }

    // ── Testphase ───────────────────────────────────────────────────────

    public static final int TEST_TAGE = 30;

    /** So lange laeuft nach dem Testende noch alles, bevor gesperrt wird. */
    public static final int SCHONFRIST_TAGE = 7;

    public Instant getTestBis() { return testBis; }

    /** Null = Testphase vorbei und bezahlt (Admin). */
    public void setTestBis(Instant bis) {
        if (!java.util.Objects.equals(bis, testBis)) loeschWarnungVerfaellt();
        this.testBis = bis;
        // Neues Ende = neue Erinnerungen (z. B. nach einer Verlaengerung).
        this.testMailStufe = null;
        this.updatedAt = Instant.now();
        vertragEndeAbgleichen();
    }

    public int getTestMailStufe() { return testMailStufe == null ? 0 : testMailStufe; }

    public void setTestMailStufe(int stufe) { this.testMailStufe = stufe; }

    public void setGratisMonat(boolean gratis) { this.gratisMonat = gratis; }

    /**
     * Hatte der Laden einen Gratis-Zeitraum? Steuert nur Texte: ohne heisst
     * es nicht "Dein Gratis-Monat ist vorbei", sondern neutral "Richte die
     * Zahlung ein". Ohne Merker (Laeden von vor dem Feld): ohne Gratis-Monat
     * angelegt hiess Testende = Anlage (ShopService.anlegen); alles andere
     * hatte einen.
     */
    public boolean hatteGratisMonat() {
        if (gratisMonat != null) return gratisMonat;
        if (testBis == null || createdAt == null) return true;
        return java.time.Duration.between(createdAt, testBis).abs().compareTo(java.time.Duration.ofMinutes(5)) > 0;
    }

    /**
     * Angefangene Tage bis zum Ende: 1 = endet heute bzw. in weniger als
     * 24 Stunden, 0 = vorbei, null = keine Testphase.
     */
    public Integer testTageUebrig(Instant jetzt) {
        if (testBis == null) return null;
        long sek = java.time.Duration.between(jetzt, testBis).getSeconds();
        if (sek <= 0) return 0;
        return (int) Math.min(Integer.MAX_VALUE, (sek + 86_399) / 86_400);
    }

    /**
     * Ab hier sind Scanner und Nachrichten gesperrt: Ende der Testphase plus
     * Schonfrist oder die Frist nach einer fehlgeschlagenen Abbuchung, je
     * nachdem, was frueher kommt. Null = weder Testphase noch Zahlungsfrist.
     */
    public Instant schonfristBis() {
        // Konto loeschen beantragt: die Loeschsperre gilt immer, auch bei
        // Sonderpreis 0 Euro (sonst stempelte ein Gratis-Laden nach dem
        // Antrag noch 30 Tage weiter) und auch, wenn der Admin den Preis
        // waehrend der Loeschung auf 0 setzt.
        if (loeschungBeantragtAm != null) return zahlungGesperrtAb;
        // Sonderpreis 0 Euro: der Laden ist dauerhaft frei, weder Testphase
        // noch Zahlung sperren ihn (Inhaber 04.12.2026). Was Stripe danach
        // noch meldet (Abo beendet), aendert daran nichts.
        if (isKostenlos()) return null;
        // Wird schon abgebucht (Abo active), sperrt eine vom Admin gesetzte Testphase nichts mehr.
        Instant test = testBis == null || "active".equals(stripeStatus)
                ? null : testBis.plus(java.time.Duration.ofDays(SCHONFRIST_TAGE));
        if (test == null) return zahlungGesperrtAb;
        if (zahlungGesperrtAb == null) return test;
        return zahlungGesperrtAb.isBefore(test) ? zahlungGesperrtAb : test;
    }

    /** Angefangene Tage bis zur Sperre: 0 = gesperrt, null = keine Testphase. */
    public Integer schonfristTageUebrig(Instant jetzt) {
        Instant bis = schonfristBis();
        if (bis == null) return null;
        long sek = java.time.Duration.between(jetzt, bis).getSeconds();
        if (sek <= 0) return 0;
        return (int) Math.min(Integer.MAX_VALUE, (sek + 86_399) / 86_400);
    }

    // ── Abo ─────────────────────────────────────────────────────────────

    public java.time.LocalDate getPaidUntil() { return paidUntil; }

    /** Nur ueber AboService.verlaengern: dort wird gerechnet und die Zahlung gemerkt. */
    public void setPaidUntil(java.time.LocalDate bis) {
        if (!java.util.Objects.equals(bis, paidUntil)) loeschWarnungVerfaellt();
        this.paidUntil = bis;
        this.updatedAt = Instant.now();
    }

    // ── Zahlung ueber Stripe ────────────────────────────────────────────

    public static final String ZAHLUNG_OHNE = "OHNE";
    public static final String ZAHLUNG_EINGERICHTET = "EINGERICHTET";
    public static final String ZAHLUNG_FEHLGESCHLAGEN = "FEHLGESCHLAGEN";
    public static final String ZAHLUNG_BEENDET = "BEENDET";

    public String getStripeCustomerId() { return stripeCustomerId; }

    public void setStripeCustomerId(String id) {
        this.stripeCustomerId = id;
        this.updatedAt = Instant.now();
    }

    public String getStripeSubscriptionId() { return stripeSubscriptionId; }
    public String getStripeStatus() { return stripeStatus; }
    public String getZahlweise() { return zahlweise; }
    public Instant getStripePeriodeBis() { return stripePeriodeBis; }
    public boolean isStripeKuendigung() { return Boolean.TRUE.equals(stripeKuendigung); }

    /** Stand des Abos, wie Stripe ihn meldet (ZahlungBuchung). */
    public void setStripeAbo(String subscriptionId, String status, String zahlweise,
                             Instant periodeBis, boolean kuendigung) {
        boolean vorher = aboInOrdnung();
        this.stripeSubscriptionId = subscriptionId;
        this.stripeStatus = status;
        // Nur wenn der Schutz kommt oder geht: von unpaid auf canceled beendet
        // auch die Loeschung selbst das Abo, das ist kein Schutz.
        if (vorher != aboInOrdnung()) loeschWarnungVerfaellt();
        if (zahlweise != null) this.zahlweise = zahlweise;
        this.stripePeriodeBis = periodeBis;
        this.stripeKuendigung = kuendigung ? Boolean.TRUE : null;
        this.updatedAt = Instant.now();
        vertragEndeAbgleichen();
    }

    public String getStripePromoId() { return stripePromoId; }
    public String getStripePromoCode() { return stripePromoCode; }

    /** Rabatt auf dem Abo, wie Stripe ihn meldet (ZahlungBuchung). Null, null = keiner. */
    public void setStripePromo(String id, String code) {
        this.stripePromoId = id;
        this.stripePromoCode = code;
        this.updatedAt = Instant.now();
    }

    /** Das Abo laeuft bei Stripe (auch mit offener Abbuchung). */
    public boolean hatLaufendesAbo() {
        return stripeSubscriptionId != null && stripeStatus != null
                && java.util.Set.of("trialing", "active", "past_due", "unpaid", "incomplete").contains(stripeStatus);
    }

    /** Das Abo laeuft und es fehlt kein Geld. past_due und unpaid zaehlen nicht: genau die zahlen nicht. */
    public boolean aboInOrdnung() {
        return hatLaufendesAbo() && java.util.Set.of("trialing", "active", "incomplete").contains(stripeStatus);
    }

    public static final String SPERRE_AUSFALL = "AUSFALL";
    public static final String SPERRE_ENDE = "ENDE";
    public static final String SPERRE_LOESCHUNG = "LOESCHUNG";
    public static final int LOESCH_FRIST_TAGE = 30;
    /**
     * Frist, nachdem der Admin den Preis von 0 Euro wieder angehoben hat und
     * kein Abo laeuft (AdminController.nachNullEuro). Sperrt wie ENDE, ist
     * aber keine Kuendigung: ergibt kein Vertragsende.
     */
    public static final String SPERRE_PREIS = "PREIS";

    /** Was gerade sperrt, auch die Loeschsperre. Fuer Scanner, Anzeige, TarifPruefung. */
    public Instant getZahlungGesperrtAb() { return zahlungGesperrtAb; }
    public String getZahlungSperrGrund() { return zahlungSperrGrund; }

    /**
     * Frist wegen Zahlung (AUSFALL, ENDE) ohne die Loeschsperre: waehrend
     * einer Loeschung die darunter gemerkte. Danach entscheidet die
     * Zahlungslogik (ZahlungBuchung, AboService) - sonst hielte sie die
     * Loeschsperre fuer eine laufende Frist und setzte nichts.
     */
    public Instant getZahlungsFrist() {
        return loeschungBeantragtAm != null ? vorLoeschungGesperrtAb : zahlungGesperrtAb;
    }

    public String getZahlungsFristGrund() {
        return loeschungBeantragtAm != null ? vorLoeschungSperrGrund : zahlungSperrGrund;
    }

    /**
     * Frist setzen, den Grund laesst das stehen. Null loescht beides - so
     * hebt der Admin (Testphase, Verlaengerung) jede Sperre ganz auf.
     * Waehrend einer Loeschung bleibt die Loeschsperre stehen; die Aenderung
     * gilt der Zahlungsfrist darunter (getZahlungsFrist) und wirkt, sobald
     * der Admin den Antrag zuruecknimmt.
     */
    public void setZahlungGesperrtAb(Instant ab) {
        if (ab == null) this.ausfallSeit = null;
        if (loeschungBeantragtAm != null) {
            this.vorLoeschungGesperrtAb = ab;
            if (ab == null) zahlungspflichtWaehrendLoeschungErledigt();
            this.updatedAt = Instant.now();
            return;
        }
        this.zahlungGesperrtAb = ab;
        if (ab == null) this.zahlungSperrGrund = null;
        this.updatedAt = Instant.now();
        vertragEndeAbgleichen();
    }

    /** Frist mit Grund (SPERRE_AUSFALL, SPERRE_ENDE, SPERRE_PREIS). Waehrend einer Loeschung wie oben. */
    public void setZahlungGesperrtAb(Instant ab, String grund) {
        if (ab == null || !SPERRE_AUSFALL.equals(grund)) this.ausfallSeit = null;
        if (loeschungBeantragtAm != null) {
            this.vorLoeschungGesperrtAb = ab;
            this.vorLoeschungSperrGrund = ab == null ? null : grund;
            if (ab == null) zahlungspflichtWaehrendLoeschungErledigt();
            this.updatedAt = Instant.now();
            return;
        }
        this.zahlungGesperrtAb = ab;
        this.zahlungSperrGrund = ab == null ? null : grund;
        this.updatedAt = Instant.now();
        vertragEndeAbgleichen();
    }

    /**
     * Frist wegen Ausfall (Lastschrift geplatzt oder zurueckgeholt), gesperrt
     * ab ab. Merkt sich den Zeitpunkt nur beim ersten Ausfall dieser Sperre:
     * wer eine Lastschrift nach der anderen platzen laesst, schiebt die
     * Loeschung damit nicht hinaus.
     */
    public void ausfall(Instant ab, Instant jetzt) {
        Instant seit = sperreWegenAusfall() ? ausfallSeit : jetzt;
        setZahlungGesperrtAb(ab, SPERRE_AUSFALL);
        this.ausfallSeit = seit;
    }

    public Instant getAusfallSeit() { return ausfallSeit; }

    // Frist aufgehoben (Ueberweisung gebucht, Testphase gesetzt, Rechnung
    // bezahlt): dann zaehlt auch das beim Antrag beendete Abo nicht mehr,
    // sonst setzte das Zuruecknehmen gleich wieder eine Frist nach Abo-Ende.
    private void zahlungspflichtWaehrendLoeschungErledigt() {
        this.vorLoeschungSperrGrund = null;
        this.vorLoeschungAboLief = null;
    }

    public Instant getLoeschungBeantragtAm() { return loeschungBeantragtAm; }

    /** Lief beim Loeschantrag ein Stripe-Abo, und ist das seitdem nicht erledigt? */
    public boolean aboLiefBeimLoeschAntrag() { return Boolean.TRUE.equals(vorLoeschungAboLief); }

    /** Konto loeschen: sofort sperren. Nur ueber KontoLoeschung. */
    public void loeschungBeantragen(Instant jetzt) {
        // Ein zweiter Aufruf wuerde sonst LOESCHUNG als "alte Sperre" merken.
        if (loeschungBeantragtAm == null) {
            this.vorLoeschungGesperrtAb = zahlungGesperrtAb;
            this.vorLoeschungSperrGrund = zahlungSperrGrund;
            this.vorLoeschungAboLief = hatLaufendesAbo() ? Boolean.TRUE : null;
        }
        loeschWarnungVerfaellt();
        this.loeschungBeantragtAm = jetzt;
        this.zahlungGesperrtAb = jetzt;
        this.zahlungSperrGrund = SPERRE_LOESCHUNG;
        this.updatedAt = Instant.now();
        // Unter LOESCHUNG gibt es kein Vertragsende (Grund ist nicht ENDE):
        // die Loeschung nach Vertragsende (LadenLoeschService) wartet, es
        // loescht LoeschAufraeumer nach LOESCH_FRIST_TAGE.
        vertragEndeAbgleichen();
    }

    /**
     * Admin nimmt die Loeschung zurueck: Feld weg, es gilt wieder die
     * Zahlungsfrist darunter (von vor dem Antrag oder seitdem geaendert,
     * oder keine). Das Abo bleibt gekuendigt; die Frist dafuer setzt
     * KontoLoeschung.zuruecknehmen.
     */
    public void loeschungZuruecknehmen() {
        // Ohne beantragte Loeschung gehoert die Sperre zu einem anderen Grund
        // (AUSFALL, ENDE). Ein Klick auf den Admin-Knopf haette sie sonst
        // stillschweigend aufgehoben.
        if (loeschungBeantragtAm == null) return;
        loeschWarnungVerfaellt();
        this.loeschungBeantragtAm = null;
        this.zahlungGesperrtAb = vorLoeschungGesperrtAb;
        this.zahlungSperrGrund = vorLoeschungSperrGrund;
        this.vorLoeschungGesperrtAb = null;
        this.vorLoeschungSperrGrund = null;
        this.vorLoeschungAboLief = null;
        this.updatedAt = Instant.now();
        // Alte Frist mit Grund ENDE wieder da: Vertragsende gilt wieder.
        vertragEndeAbgleichen();
    }

    /** Tag der endgueltigen Loeschung, null = keine beantragt. */
    public Instant loeschungAm() {
        return loeschungBeantragtAm == null ? null
                : loeschungBeantragtAm.plus(java.time.Duration.ofDays(LOESCH_FRIST_TAGE));
    }

    // ── Vertragsende (Loeschung 30 Tage danach) ────────────────────────

    /** Status bei Stripe, mit dem das Abo vorbei ist. */
    public static final java.util.Set<String> ABO_ENDE = java.util.Set.of("canceled", "incomplete_expired");

    /**
     * Das Vertragsende, wie es aus dem Stand folgt. Nur EIN Fall zaehlt:
     * das Abo bei Stripe ist beendet (gekuendigt zum Periodenende) und die
     * Sperre steht mit Grund ENDE - dann ist ihr Datum der Tag nach dem
     * bezahlten Zeitraum, 0 Uhr Berlin (ZahlungBuchung.endeBezahlt, AGB
     * § 12 Abs. 4). Alles andere ist kein eindeutiges Vertragsende:
     * <ul>
     *   <li>Gratismonat laeuft oder ist ohne Zahlung abgelaufen (testBis
     *       gesetzt): AGB § 12 Abs. 7 "ab wann" ist offen.</li>
     *   <li>Sperre wegen Ausfall (Lastschrift geplatzt/zurueckgeholt): Geld
     *       fehlt, das ist eine Mahnsache, kein Vertragsende.</li>
     *   <li>Sperre ohne Grund (Stand von vor dem Feld): unklar.</li>
     *   <li>Admin-Sperre (active=false): zaehlt nicht, die ist umkehrbar.</li>
     *   <li>Sonderpreis 0 Euro (isKostenlos): der Laden zahlt nichts und
     *       bleibt, auch wenn bei Stripe ein altes Abo endet.</li>
     * </ul>
     * Zahlt der Laden wieder (neues Abo, Zahlung von Hand, Admin hebt die
     * Sperre auf), faellt das Vertragsende weg.
     */
    public Instant vertragEndeAusStand() {
        if (stripeStatus == null || !ABO_ENDE.contains(stripeStatus)) return null;
        // Sonderpreis 0 Euro: dauerhaft frei, ein beendetes Abo ist kein Vertragsende.
        if (isKostenlos()) return null;
        if (testBis != null) return null;
        if (zahlungGesperrtAb == null || !SPERRE_ENDE.equals(zahlungSperrGrund)) return null;
        return zahlungGesperrtAb;
    }

    /**
     * Schreibt vertragEndeAm nach dem Stand. Aendert sich das Datum, faellt
     * auch der Mail-Vermerk weg (neues Datum = neue Mail). true = geaendert.
     */
    public boolean vertragEndeAbgleichen() {
        Instant neu = vertragEndeAusStand();
        if (java.util.Objects.equals(neu, vertragEndeAm)) return false;
        this.vertragEndeAm = neu;
        this.loeschMailAm = null;
        return true;
    }

    public Instant getVertragEndeAm() { return vertragEndeAm; }
    public Instant getLoeschMailAm() { return loeschMailAm; }

    /** Die Mail vor der Loeschung ist raus (LadenLoeschService). */
    public void setLoeschMailAm(Instant am) { this.loeschMailAm = am; }

    public Instant getNichtzahlerMailAm() { return nichtzahlerMailAm; }
    public Instant getNichtzahlerMailSperre() { return nichtzahlerMailSperre; }

    /** Mail vor der Loeschung eines Nichtzahlers ist raus, oder null, null = gilt nicht mehr. */
    public void setNichtzahlerMail(Instant am, Instant sperre) {
        this.nichtzahlerMailAm = am;
        this.nichtzahlerMailSperre = sperre;
    }

    /**
     * Ein Schutz vor dem automatischen Loeschen kommt oder geht (pausiert,
     * Konto loeschen beantragt, bezahlt, Abo laeuft, Preis, Demo, Ordner):
     * beide Warn-Mails von vorher zaehlen nicht mehr. Hier am Laden und nicht
     * nur im taeglichen Lauf, denn der sieht nicht, was zwischen zwei Laeufen
     * kam und wieder ging. Danach gibt es erst eine neue Mail und sieben Tage.
     */
    private void loeschWarnungVerfaellt() {
        this.nichtzahlerMailAm = null;
        this.nichtzahlerMailSperre = null;
        this.loeschMailAm = null;
    }

    /**
     * Gesperrt, weil Geld fehlt: faellt erst mit einer bezahlten Rechnung ueber
     * 0 Euro. Zaehlt auch unter einer Loeschsperre (getZahlungsFrist).
     */
    public boolean sperreWegenAusfall() {
        return getZahlungsFrist() != null && SPERRE_AUSFALL.equals(getZahlungsFristGrund());
    }

    /** OHNE, EINGERICHTET, FEHLGESCHLAGEN oder BEENDET - fuer App und Admin. */
    public String zahlungStatus() {
        if (stripeSubscriptionId == null || stripeStatus == null) return ZAHLUNG_OHNE;
        if ("canceled".equals(stripeStatus) || "incomplete_expired".equals(stripeStatus)) return ZAHLUNG_BEENDET;
        if (zahlungGesperrtAb != null || "past_due".equals(stripeStatus) || "unpaid".equals(stripeStatus)) {
            return ZAHLUNG_FEHLGESCHLAGEN;
        }
        // incomplete: die Bezahlseite ist abgeschlossen, die erste Abbuchung steht aus.
        // Zaehlt wie eingerichtet, sonst boete die App "einrichten" an und checkout lehnte ab.
        if ("trialing".equals(stripeStatus) || "active".equals(stripeStatus) || "incomplete".equals(stripeStatus)) {
            return ZAHLUNG_EINGERICHTET;
        }
        return ZAHLUNG_OHNE;
    }

    // ── Preis ───────────────────────────────────────────────────────────

    public static final int FESTER_PREIS_MAX_CENT = 100_000;

    public Integer getFesterPreisCent() { return festerPreisCent; }

    /** Fester Preis 0 Euro: nichts zu zahlen, nie gesperrt (schonfristBis). */
    public boolean isKostenlos() {
        return festerPreisCent != null && festerPreisCent == 0;
    }

    /** Vom Admin. Null = Rechnung gilt wieder. */
    public void setFesterPreisCent(Integer cent) {
        if (cent != null && (cent < 0 || cent > FESTER_PREIS_MAX_CENT)) {
            throw new IllegalArgumentException("Erlaubt sind 0 bis 1000 Euro");
        }
        if (!java.util.Objects.equals(cent, festerPreisCent)) loeschWarnungVerfaellt();
        this.festerPreisCent = cent;
        this.updatedAt = Instant.now();
        vertragEndeAbgleichen();
    }

    // ── Tarif ───────────────────────────────────────────────────────────

    public Tarif getTarif() {
        if (tarif == null || tarif.isBlank()) return Tarif.STANDARD;
        try {
            return Tarif.valueOf(tarif);
        } catch (IllegalArgumentException e) {
            return Tarif.STANDARD;
        }
    }

    /** Vom Admin. */
    public void setTarif(Tarif t) {
        this.tarif = t.name();
        this.updatedAt = Instant.now();
    }


    public String getWebhookUrl() { return webhookUrl; }
    public String getWebhookSecret() { return webhookSecret; }

    // ── Guthabenkarte ───────────────────────────────────────────────────

    /** Nur der Schalter des Ladens. Ob es wirklich an ist, sagt GuthabenSchalter.aktiv. */
    public boolean isGuthabenAktiv() { return Boolean.TRUE.equals(guthabenAktiv); }

    /** Null = keine Tagesgrenze fuer neues Guthaben (GuthabenTagesgrenze). */
    public Long getGuthabenTagesgrenzeLadenCents() { return guthabenTagesgrenzeLadenCents; }

    /** Vom Admin. */
    public void setGuthabenAktiv(boolean an) {
        this.guthabenAktiv = an;
        this.updatedAt = Instant.now();
    }

    public int getTokenVersion() { return tokenVersion == null ? 0 : tokenVersion; }

    // ── Demo ────────────────────────────────────────────────────────────

    public boolean isDemo() { return Boolean.TRUE.equals(demo); }

    public String getAdminOrdner() { return adminOrdner; }

    /** Vom Admin. Leer = ohne Ordner, Leerzeichen am Rand weg, hoechstens 40 Zeichen. */
    public void setAdminOrdner(String ordner) {
        String o = ordner == null ? "" : ordner.strip().replaceAll("\\s+", " ");
        if (o.length() > 40) o = o.substring(0, 40).strip();
        String neu = o.isEmpty() ? null : o;
        // Der Ordner "Intern" schuetzt (LadenLoeschService.festerSchutz).
        if (!java.util.Objects.equals(neu, adminOrdner)) loeschWarnungVerfaellt();
        this.adminOrdner = neu;
    }

    public Instant getArchiviertAm() { return archiviertAm; }

    public boolean isArchiviert() { return archiviertAm != null; }

    /** Vom Admin. Null = zurueckgeholt. */
    public void setArchiviertAm(Instant am) { this.archiviertAm = am; }

    /** Vom Admin. */
    public void setDemo(boolean demo) {
        if (demo != isDemo()) loeschWarnungVerfaellt();
        this.demo = demo;
        this.updatedAt = Instant.now();
    }

    /** Geprueft vom WebhookService. */
    public void webhookSetzen(String url, String secret) {
        this.webhookUrl = url;
        this.webhookSecret = secret;
        this.updatedAt = Instant.now();
    }

    public void webhookEntfernen() {
        this.webhookUrl = null;
        this.webhookSecret = null;
        this.updatedAt = Instant.now();
    }

    // ── Kundengruppen ───────────────────────────────────────────────────

    public static final int GRUPPE_STAMM_AB_STANDARD = 5;
    public static final int GRUPPE_RUHIG_TAGE_STANDARD = 30;
    public static final int GRUPPE_VERLOREN_TAGE_STANDARD = 90;

    public int getGruppeStammAb() {
        return gruppeStammAb != null && gruppeStammAb > 0 ? gruppeStammAb : GRUPPE_STAMM_AB_STANDARD;
    }

    public int getGruppeRuhigTage() {
        return gruppeRuhigTage != null && gruppeRuhigTage > 0 ? gruppeRuhigTage : GRUPPE_RUHIG_TAGE_STANDARD;
    }

    public int getGruppeVerlorenTage() {
        return gruppeVerlorenTage != null && gruppeVerlorenTage > 0 ? gruppeVerlorenTage : GRUPPE_VERLOREN_TAGE_STANDARD;
    }

    /** Bereich und Reihenfolge prueft Kundengruppe.Regeln#pruefe. */
    public void updateKundengruppen(int stammAb, int ruhigTage, int verlorenTage) {
        this.gruppeStammAb = stammAb;
        this.gruppeRuhigTage = ruhigTage;
        this.gruppeVerlorenTage = verlorenTage;
        this.updatedAt = Instant.now();
    }

    // ── Statistik-Einstellungen ─────────────────────────────────────────

    public Boolean getExcludeSundayFromStats() { return excludeSundayFromStats; }

    public void setExcludeSundayFromStats(boolean enabled) {
        this.excludeSundayFromStats = enabled;
        this.updatedAt = Instant.now();
    }

    // ── AGB-Zustimmung ──────────────────────────────────────────────────

    public String getAgbVersion() { return agbVersion; }
    public Instant getAgbAkzeptiertAm() { return agbAkzeptiertAm; }
    public String getAgbAkzeptiertVon() { return agbAkzeptiertVon; }

    /** Hat der Laden genau diese Fassung akzeptiert? Leere Fassung = nein. */
    public boolean hatAgbAkzeptiert(String version) {
        return version != null && !version.isBlank() && version.equals(agbVersion);
    }

    /** Ueberschreibt eine aeltere Zustimmung: es zaehlt nur die letzte. */
    public void agbAkzeptieren(String version, String login, Instant wann) {
        this.agbVersion = version;
        this.agbAkzeptiertAm = wann;
        this.agbAkzeptiertVon = login;
        this.updatedAt = wann;
    }

    public String getAvvVersion() { return avvVersion; }
    public Instant getAvvAkzeptiertAm() { return avvAkzeptiertAm; }

    /** Hat der Laden genau diese AVV-Fassung akzeptiert? Leere Fassung = nein. */
    public boolean hatAvvAkzeptiert(String version) {
        return version != null && !version.isBlank() && version.equals(avvVersion);
    }

    /** AGB und AVV mit einem Haken: beide Fassungen, ein Zeitpunkt, ein Login. */
    public void vertragZustimmen(String agb, String avv, String login, Instant wann) {
        agbAkzeptieren(agb, login, wann);
        this.avvVersion = avv;
        this.avvAkzeptiertAm = wann;
    }

    // ── Angaben fuer den Vertrag (Inhaber, Anschrift) ────────────────────

    public String getInhaber() { return inhaber; }
    public void setInhaber(String inhaber) {
        this.inhaber = inhaber;
        this.updatedAt = Instant.now();
    }

    /** Fehlt Inhaber oder Anschrift? Dann ist der Laden im AVV nicht bestimmt. */
    public boolean vertragsAngabenFehlen() {
        return inhaber == null || inhaber.isBlank() || adresse == null || adresse.isBlank();
    }

    // ── Selbst-Anmeldung und Einrichtungs-Assistent ─────────────────────

    public Instant getSelbstAngemeldetAm() { return selbstAngemeldetAm; }
    public void setSelbstAngemeldetAm(Instant am) { this.selbstAngemeldetAm = am; }

    public String getAdresse() { return adresse; }
    public void setAdresse(String adresse) {
        this.adresse = adresse;
        this.updatedAt = Instant.now();
    }

    public String getBranche() { return branche; }
    public void setBranche(String branche) { this.branche = branche; }

    public Instant getEinrichtungFertigAm() { return einrichtungFertigAm; }
    public void setEinrichtungFertigAm(Instant am) { this.einrichtungFertigAm = am; }
    public Instant getAnmeldeHinweisAm() { return anmeldeHinweisAm; }

    /** Assistent zeigen: nur selbst angemeldet und noch nicht fertig. */
    public boolean isAssistentOffen() {
        return selbstAngemeldetAm != null && einrichtungFertigAm == null;
    }
}