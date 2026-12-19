package com.example.stemplekarte.model;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "customers")
public class Customer {

    @Id
    @Column(length = 64)
    private String id;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    // ── E-Mail-Bestätigung (Double-Opt-In) ──────────────────────────────
    // columnDefinition mit Default, damit ddl-auto=update bei bestehenden
    // Kunden-Zeilen in Postgres nicht fehlschlägt (NOT NULL ohne Default).
    @Column(name = "email_confirmed", nullable = false,
            columnDefinition = "boolean not null default false")
    private boolean emailConfirmed;

    // Einmal-Token für den Bestätigungs-Link (wird nach Bestätigung geleert)
    @Column(name = "confirm_token", length = 64)
    private String confirmToken;

    // Einmal-Token für die endgültige Löschung (Schritt 2 des Lösch-Flows)
    @Column(name = "delete_token", length = 64)
    private String deleteToken;

    // Wann der Loesch-Link angelegt wurde. Null bei Links von vor dem
    // 11.12.2026: die laufen nicht ab, gelten aber auch nur einmal.
    @Column(name = "delete_token_am")
    private Instant deleteTokenAm;

    // Laden, fuer den der Loesch-Link gilt: aus seiner Mail kam die Anfrage.
    // Einzeln loescht der Link nur dort, egal was in der Adresse steht.
    // Null = ohne Laden angefragt oder Link von vor diesem Feld: dann waehlt
    // der Kunde auf der Seite selbst.
    @Column(name = "delete_token_shop_id", length = 64)
    private String deleteTokenShopId;

    // Sprache der Kundenseiten und Mails (i18n.Texts): beim Anmelden vom
    // Laden uebernommen, danach stabil. Null (Altbestand) = Sprache des Ladens.
    @Column(name = "language", length = 5)
    private String language;

    // Geburtstag und Handynummer liegen bewusst NICHT hier, sondern an der
    // CustomerCard: der Kunde ist ladenuebergreifend (eine E-Mail, ein
    // Datensatz), die Angaben macht er aber gegenueber EINEM Laden.

    protected Customer() {}

    public static Customer create(String name, String email) {
        Customer c = new Customer();
        // Volle UUID statt nur 8 Hex-Zeichen: macht die Kunden-ID praktisch
        // unratbar (Enumeration-Schutz). Die ID wirkt damit als Capability-Token
        // in der Karten-URL. Bestehende Kunden behalten ihre alte kurze ID.
        c.id = "CUST-" + UUID.randomUUID().toString().toUpperCase();
        c.name = name;
        c.email = email.toLowerCase().trim();
        c.createdAt = Instant.now();
        c.confirmToken = newToken();
        return c;
    }

    /**
     * Endung der Platzhalter-Adresse eines Kunden ohne E-Mail. Die Spalte
     * email ist in der Datenbank Pflicht und eindeutig, deshalb bekommt so
     * ein Kunde eine erfundene, eindeutige Adresse. ".invalid" ist dafuer
     * reserviert und nie zustellbar - trotzdem darf an diese Adresse nie
     * eine Mail gehen (siehe isOhneMail, EmailService).
     */
    public static final String OHNE_MAIL_ENDUNG = "@ohne-mail.stampit.invalid";

    /**
     * Kunde ohne E-Mail: heute nur noch beim Gutschein-Verkauf an der Kasse.
     * Die fruehere "Karte ohne Anmeldung" (bis 2026-12-19) legte solche
     * Kunden auch an; ihre Karten gelten weiter (isOhneMail, EmailService).
     * Kein Name, keine Adresse. Der Name bleibt leer (User 2026-11-19: kein
     * erfundenes "Kunde 12345") - Karte, Wallet und Kundenseite lassen das
     * Namensfeld dann ganz weg.
     */
    public static Customer createOhneMail() {
        return createOhneMail(null);
    }

    /**
     * Wie createOhneMail(), aber mit dem Namen, den der Verkaeufer beim
     * Gutschein eingetragen hat (GutscheinService). Null = ohne Namen.
     */
    public static Customer createOhneMail(String name) {
        Customer c = new Customer();
        String uuid = UUID.randomUUID().toString();
        c.id = "CUST-" + uuid.toUpperCase();
        c.name = name == null ? "" : name;
        c.email = "k-" + UUID.randomUUID().toString().toLowerCase() + OHNE_MAIL_ENDUNG;
        c.createdAt = Instant.now();
        // Kein Bestaetigungs-Token: es gibt nichts zu bestaetigen.
        return c;
    }

    /**
     * Erfundener Kunde der Testkarte (CustomerCard#vorschau). Wird nie
     * gespeichert; die Adresse ist reserviert und nie zustellbar.
     */
    public static Customer vorschau(String name, String lang) {
        Customer c = new Customer();
        c.id = "VORSCHAU-KUNDE";
        c.name = name;
        c.email = "vorschau@stampit.invalid";
        c.language = lang;
        c.createdAt = Instant.now();
        return c;
    }

    /** Kunde ohne echte E-Mail-Adresse - nie anschreiben. */
    public boolean isOhneMail() {
        return email != null && email.endsWith(OHNE_MAIL_ENDUNG);
    }

    /** Adresse fuer Anzeige und Schnittstellen: null statt der Platzhalter-Adresse. */
    public String getEmailAnzeige() {
        return isOhneMail() ? null : email;
    }

    private static String newToken() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public String getLanguage() { return language; }

    /** Nur beim ersten Anmelden gesetzt (leer bleibt leer, wenn lang null ist). */
    public void setLanguage(String lang) { this.language = lang; }

    /** Für Bestandskunden, die noch keinen Token haben (alte Datensätze). */
    public void ensureConfirmToken() {
        if (this.confirmToken == null) this.confirmToken = newToken();
    }

    /**
     * Erzwingt eine neue Mail-Bestätigung: setzt emailConfirmed zurück und
     * vergibt einen frischen Token. Wird bei JEDER neuen Kartenanmeldung
     * aufgerufen, damit der Kunde die Karte erst nach Klick auf den
     * Mail-Link erhält — unabhängig davon, ob er früher schon mal bestätigt
     * hatte.
     */
    public void requireNewConfirmation() {
        this.emailConfirmed = false;
        this.confirmToken = newToken();
    }

    /** Klick auf den Bestätigungs-Link in der Mail. */
    public void confirmEmail() {
        this.emailConfirmed = true;
        this.confirmToken = null;
    }

    /** Link ohne Laden: der Kunde waehlt auf der Seite selbst. */
    public String startDeletion() {
        return startDeletion(null);
    }

    /**
     * Schritt 1 des Lösch-Flows: erzeugt den Token für die zweite Sicherheits-Mail.
     * shopId = der eine Laden, bei dem der Link einzeln loeschen darf, oder null.
     */
    public String startDeletion(String shopId) {
        this.deleteTokenShopId = shopId;
        this.deleteToken = newToken();
        this.deleteTokenAm = Instant.now();
        return this.deleteToken;
    }

    public static final int LOESCH_LINK_TAGE = 7;

    /** Loesch-Link aelter als LOESCH_LINK_TAGE? Ohne Zeitpunkt (alter Link) nie. */
    public boolean loeschLinkAbgelaufen(Instant jetzt) {
        return deleteTokenAm != null && jetzt.isAfter(deleteTokenAm.plus(java.time.Duration.ofDays(LOESCH_LINK_TAGE)));
    }

    /**
     * Der Link hat etwas geloescht und gilt nicht mehr. Sonst koennte, wer die
     * alte Mail spaeter in die Hand bekommt, auch Karten loeschen, die erst
     * danach dazukamen.
     */
    public void loeschLinkVerbraucht() {
        this.deleteToken = null;
        this.deleteTokenAm = null;
        this.deleteTokenShopId = null;
    }


    public String getId() { return id; }
    /**
     * Leer bei Kunden ohne Anmeldung - auch bei den ersten, die noch als
     * "Kunde 12345" gespeichert wurden. Den Namen vom Gutschein-Verkauf hat
     * auch ein Kunde ohne Anmeldung.
     */
    public String getName() { return anzeigeName(name, email); }

    /** Der alte Platzhalter-Name ohne Anmeldung, vor dem 18.11.2026 (immer fuenf Ziffern). */
    private static final java.util.regex.Pattern ALTER_PLATZHALTER = java.util.regex.Pattern.compile("Kunde \\d{5}");

    /**
     * Name zum Anzeigen und fuer Exporte, aus den rohen Spalten. Ohne
     * Anmeldung gibt es nur einen, wenn ihn der Verkaeufer beim Gutschein
     * eingetragen hat; der alte Platzhalter "Kunde 12345" ist keiner.
     */
    public static String anzeigeName(String name, String email) {
        boolean ohneMail = email != null && email.endsWith(OHNE_MAIL_ENDUNG);
        if (!ohneMail) return name;
        return name == null || ALTER_PLATZHALTER.matcher(name).matches() ? "" : name;
    }

    /** Hat der Kunde einen Namen, den man anzeigen kann? */
    public boolean hatName() {
        String n = getName();
        return n != null && !n.isBlank();
    }
    public String getEmail() { return email; }
    public Instant getCreatedAt() { return createdAt; }
    public boolean isEmailConfirmed() { return emailConfirmed; }
    public String getConfirmToken() { return confirmToken; }
    public String getDeleteToken() { return deleteToken; }
    public String getDeleteTokenShopId() { return deleteTokenShopId; }
}