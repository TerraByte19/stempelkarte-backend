package com.example.stemplekarte.model;

import jakarta.persistence.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Ein an der Kasse verkaufter Gutschein, solange er noch keine Karte ist.
 * Erst das Einloesen legt Kunde, Kundenkarte, Konto und Buchung an.
 *
 * Drei Schluessel, von jedem steht nur der SHA-256 in der Datenbank:
 * - kassenHash: der QR-Code auf dem Scanner, 24 Stunden gueltig.
 * - geschenkHash: der Link fuer den Beschenkten.
 * - verwaltungsHash: die Seite des Kaeufers (teilen, sperren, neuer Link).
 * Wer die Datenbank liest, kann damit nichts einloesen. Dafuer laesst sich
 * ein verlorener Link nicht wieder anzeigen, nur durch einen neuen ersetzen.
 *
 * Nach dem Verbrauch bleiben die Hashes stehen: nur so kann die Seite "schon
 * verwendet" sagen statt "gibt es nicht". Ein neuer Code oder Link
 * ueberschreibt den alten Hash, der alte ist damit sofort tot.
 *
 * Dazu wiederholHash: ging die Antwort auf "Fuer mich", "Verschenken" oder
 * "Einloesen" verloren, weist sich derselbe Browser damit aus und bekommt das
 * Ergebnis noch einmal. Gilt immer nur fuer den letzten Wechsel - jeder
 * weitere setzt oder leert ihn.
 *
 * Die Wechsel selbst macht GutscheinService, unter Zeilensperre. Hier steht
 * nur, was sich bei einem Wechsel zusammen aendern muss.
 */
@Entity
@Table(name = "gutscheine",
        uniqueConstraints = @UniqueConstraint(name = "uk_gutschein_key", columnNames = {"shop_id", "idempotenz_key"}),
        indexes = @Index(name = "idx_gutschein_shop", columnList = "shop_id, created_at"))
public class Gutschein {

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "shop_id", nullable = false, length = 64)
    private String shopId;

    @Column(name = "card_id", nullable = false, length = 64)
    private String cardId;

    @Column(name = "betrag_cents", nullable = false)
    private long betragCents;

    // Nicht @Enumerated: siehe GutscheinStatusSpalte.
    @Convert(converter = GutscheinStatusSpalte.class)
    @Column(name = "status", nullable = false, length = 16)
    private GutscheinStatus status;

    @Column(name = "kassen_hash", length = 64, unique = true)
    private String kassenHash;

    @Column(name = "geschenk_hash", length = 64, unique = true)
    private String geschenkHash;

    @Column(name = "verwaltungs_hash", length = 64, unique = true)
    private String verwaltungsHash;

    @Column(name = "kassen_code_bis")
    private Instant kassenCodeBis;

    @Column(name = "von_name", length = GuthabenKonto.VON_MAX)
    private String vonName;

    @Column(name = "nachricht", length = GuthabenKonto.NACHRICHT_MAX)
    private String nachricht;

    /** Anlass zum Geschenk (feste Liste), null = Automatisch. Geht wie Name und Nachricht nur ans Geschenk. */
    @Convert(converter = GeschenkAnlassSpalte.class)
    @Column(name = "anlass", length = 16)
    private GeschenkAnlass anlass;

    /** Hoechstens so lang ist der Name, den der Verkaeufer eintraegt. */
    public static final int KUNDEN_NAME_MAX = 40;

    /**
     * Name, den der Kunde an der Kasse nennt (beim Geschenk der des
     * Beschenkten). Wird beim Einloesen der Name des neuen Kunden und steht
     * auf der Karte. Null bei Gutscheinen von vor diesem Feld und nach dem
     * Einloesen oder Stornieren: dann steht er hier nicht mehr.
     */
    @Column(name = "kunden_name", length = KUNDEN_NAME_MAX)
    private String kundenName;

    /** 31.12. des dritten Jahres nach dem VERKAUF, auch wenn er spaeter abgeholt wird. */
    @Column(name = "gueltig_bis", nullable = false)
    private LocalDate gueltigBis;

    @Column(name = "staff_label")
    private String staffLabel;

    /** Geraet fuer die Tagesgrenze, wie GuthabenBuchung.geraet. */
    @Column(name = "geraet", length = 16)
    private String geraet;

    @Column(name = "ort_id", length = 64)
    private String ortId;

    /** Die Karte, die beim Einloesen entstand. */
    @Column(name = "customer_card_id", length = 64)
    private String customerCardId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "verschenkt_am")
    private Instant verschenktAm;

    @Column(name = "eingeloest_am")
    private Instant eingeloestAm;

    @Column(name = "gesperrt_am")
    private Instant gesperrtAm;

    @Column(name = "storniert_am")
    private Instant storniertAm;

    /** Geraet ("Kasse 1") oder "Dashboard", nie das Token. */
    @Column(name = "storniert_von")
    private String storniertVon;

    @Column(name = "idempotenz_key", nullable = false, length = 80)
    private String idempotenzKey;

    /** Hash aus Vorgang und Wiederhol-Schluessel des Browsers (GutscheinToken.wiederholHash). */
    @Column(name = "wiederhol_hash", length = 64)
    private String wiederholHash;

    /** Der wievielte Versuch die Links zuletzt ausgestellt hat, nur beim Verschenken. */
    @Column(name = "wiederhol_versuch")
    private Integer wiederholVersuch;

    @Version
    private Long version;

    protected Gutschein() {}

    public static Gutschein ausstellen(Card card, long betragCents, String kundenName, LocalDate gueltigBis,
                                       String staffLabel, String geraet, String ortId, String idempotenzKey,
                                       Instant am) {
        Gutschein g = new Gutschein();
        g.kundenName = kundenName;
        g.id = "GS-" + UUID.randomUUID();
        g.shopId = card.getShop().getId();
        g.cardId = card.getId();
        g.betragCents = betragCents;
        g.status = GutscheinStatus.OFFEN;
        g.gueltigBis = gueltigBis;
        g.staffLabel = staffLabel;
        g.geraet = geraet;
        g.ortId = ortId;
        g.idempotenzKey = idempotenzKey;
        g.createdAt = am;
        return g;
    }

    /**
     * Neuer Kassen-Code. Macht den Gutschein wieder zu einem offenen: alle
     * alten Links sind danach tot, auch Nachricht und Name sind weg - der
     * naechste Kaeufer am Tresen darf sie nicht zu sehen bekommen.
     *
     * verschenktAm und gesperrtAm bleiben: sonst saehe der Inhaber nicht, dass
     * der Gutschein schon einem Kunden gehoerte. Was gerade gilt, sagt der Status.
     * Der Name aus dem Verkauf bleibt auch: er gehoert zum bezahlten Gutschein,
     * und keine Kundenseite zeigt ihn.
     */
    public void neuerKassenCode(String hash, Instant bis) {
        this.kassenHash = hash;
        this.kassenCodeBis = bis;
        this.status = GutscheinStatus.OFFEN;
        this.geschenkHash = null;
        this.verwaltungsHash = null;
        this.vonName = null;
        this.nachricht = null;
        this.anlass = null;
        wiederholung(null, null);
    }

    private void wiederholung(String hash, Integer versuch) {
        this.wiederholHash = hash;
        this.wiederholVersuch = versuch;
    }

    public void verschenken(String geschenkHash, String verwaltungsHash, String vonName, String nachricht,
                            GeschenkAnlass anlass, Instant am, String wiederholHash, int versuch) {
        this.status = GutscheinStatus.VERSCHENKT;
        this.geschenkHash = geschenkHash;
        this.verwaltungsHash = verwaltungsHash;
        this.vonName = vonName;
        this.nachricht = nachricht;
        this.anlass = anlass;
        this.verschenktAm = am;
        wiederholung(wiederholHash, versuch);
    }

    /**
     * Antwort auf "Verschenken" ging verloren: neue Links, die alten sind tot.
     * Name, Nachricht, Anlass und Zeitpunkt bleiben die des ersten Mals.
     */
    public void linksErneut(String geschenkHash, String verwaltungsHash, int versuch) {
        this.geschenkHash = geschenkHash;
        this.verwaltungsHash = verwaltungsHash;
        this.wiederholVersuch = versuch;
    }

    /** Nur der Link ist tot, das Geld bleibt. */
    public void sperren(Instant am) {
        this.status = GutscheinStatus.GESPERRT;
        this.gesperrtAm = am;
        wiederholung(null, null);
    }

    public void neuerGeschenkLink(String hash) {
        this.status = GutscheinStatus.VERSCHENKT;
        this.geschenkHash = hash;
        wiederholung(null, null);
    }

    /** Namen und Nachricht sind ins Konto und zum Kunden gewandert und stehen hier nicht mehr. */
    public void eingeloest(String customerCardId, Instant am, String wiederholHash) {
        this.status = GutscheinStatus.EINGELOEST;
        this.customerCardId = customerCardId;
        this.eingeloestAm = am;
        this.vonName = null;
        this.nachricht = null;
        this.anlass = null;
        this.kundenName = null;
        wiederholung(wiederholHash, null);
    }

    /**
     * Verkauf war ein Versehen. Die Hashes gehen mit: der Code ist danach ein
     * unbekannter Link, die Kundenseiten brauchen dafuer keinen eigenen Zustand.
     */
    public void stornieren(String von, Instant am) {
        this.status = GutscheinStatus.STORNIERT;
        this.storniertVon = von;
        this.storniertAm = am;
        this.kundenName = null;
        this.kassenHash = null;
        this.kassenCodeBis = null;
        this.geschenkHash = null;
        this.verwaltungsHash = null;
        wiederholung(null, null);
    }

    public boolean abgelaufen(LocalDate heute) { return heute.isAfter(gueltigBis); }

    public String getId() { return id; }
    public String getShopId() { return shopId; }
    public String getCardId() { return cardId; }
    public long getBetragCents() { return betragCents; }
    public GutscheinStatus getStatus() { return status; }
    public String getKassenHash() { return kassenHash; }
    public String getGeschenkHash() { return geschenkHash; }
    public String getVerwaltungsHash() { return verwaltungsHash; }
    public Instant getKassenCodeBis() { return kassenCodeBis; }
    public String getVonName() { return vonName; }
    public String getNachricht() { return nachricht; }
    public GeschenkAnlass getAnlass() { return anlass; }
    public String getKundenName() { return kundenName; }
    public LocalDate getGueltigBis() { return gueltigBis; }
    public String getStaffLabel() { return staffLabel; }
    public String getGeraet() { return geraet; }
    public String getOrtId() { return ortId; }
    public String getCustomerCardId() { return customerCardId; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getVerschenktAm() { return verschenktAm; }
    public Instant getEingeloestAm() { return eingeloestAm; }
    public Instant getGesperrtAm() { return gesperrtAm; }
    public Instant getStorniertAm() { return storniertAm; }
    public String getStorniertVon() { return storniertVon; }
    public String getIdempotenzKey() { return idempotenzKey; }
    public String getWiederholHash() { return wiederholHash; }
    public int getWiederholVersuch() { return wiederholVersuch == null ? 0 : wiederholVersuch; }
}
