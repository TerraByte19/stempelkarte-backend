package com.example.stemplekarte.model;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

/**
 * Eine Bewegung auf einer Guthabenkarte. Wird nie geaendert, ausser
 * storniertAm und beim Anonymisieren (Kunde loescht seine Daten).
 *
 * Wie PointsBooking nur IDs statt Beziehungen: das Loeschen einer Karte
 * scheitert nicht an Buchungen. Und wie dort staffLabel statt Staff-Token:
 * dessen Wert ist zugleich die Zugangsberechtigung.
 *
 * idempotenzKey: vom Scanner je Vorgang einmal erzeugt. Eindeutig je Laden,
 * damit eine nach einem Netzfehler wiederholte Anfrage nie zweimal bucht.
 * Beim Einloesen eines Gutscheins steht dort "gutschein:&lt;id&gt;" - so
 * laesst selbst ein Programmierfehler keine zweite Gutschrift zu.
 */
@Entity
@Table(name = "guthaben_buchungen",
        uniqueConstraints = @UniqueConstraint(name = "uk_guthaben_buchung_key",
                columnNames = {"shop_id", "idempotenz_key"}),
        indexes = {
                @Index(name = "idx_guthaben_buchung_karte", columnList = "customer_card_id, created_at"),
                @Index(name = "idx_guthaben_buchung_shop", columnList = "shop_id, created_at")
        })
public class GuthabenBuchung {

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "customer_card_id", nullable = false, length = 64)
    private String customerCardId;

    @Column(name = "card_id", nullable = false, length = 64)
    private String cardId;

    @Column(name = "shop_id", nullable = false, length = 64)
    private String shopId;

    @Column(name = "customer_id", length = 64)
    private String customerId;

    // Nicht @Enumerated: siehe GutscheinStatusSpalte.
    @Convert(converter = GuthabenArtSpalte.class)
    @Column(name = "art", nullable = false, length = 16)
    private GuthabenArt art;

    /** Mit Vorzeichen. */
    @Column(name = "delta_cents", nullable = false)
    private long deltaCents;

    @Column(name = "stand_danach_cents", nullable = false)
    private long standDanachCents;

    /** "Kasse 1", nie das Token. */
    @Column(name = "staff_label")
    private String staffLabel;

    /** Geraet fuer die Tagesgrenze (StaffToken.getZaehlNummer), nicht umkehrbar. Null = nicht von einem Geraet. */
    @Column(name = "geraet", length = 16)
    private String geraet;

    /** Filiale (ShopOrt.id), null = Hauptstandort. */
    @Column(name = "ort_id", length = 64)
    private String ortId;

    @Column(name = "gutschein_id", length = 64)
    private String gutscheinId;

    @Column(name = "storno_von_id", length = 64)
    private String stornoVonId;

    @Column(name = "storniert_am")
    private Instant storniertAm;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "idempotenz_key", nullable = false, length = 80)
    private String idempotenzKey;

    protected GuthabenBuchung() {}

    public static GuthabenBuchung neu(CustomerCard cc, String shopId, GuthabenArt art, long deltaCents,
                                      long standDanachCents, String staffLabel, String ortId,
                                      String idempotenzKey, Instant am) {
        GuthabenBuchung b = new GuthabenBuchung();
        b.id = "GB-" + UUID.randomUUID();
        b.customerCardId = cc.getId();
        b.cardId = cc.getCard().getId();
        b.shopId = shopId;
        b.customerId = cc.getCustomer().getId();
        b.art = art;
        b.deltaCents = deltaCents;
        b.standDanachCents = standDanachCents;
        b.staffLabel = staffLabel;
        b.ortId = ortId;
        b.idempotenzKey = idempotenzKey;
        b.createdAt = am;
        return b;
    }

    public GuthabenBuchung zuGutschein(String gutscheinId) {
        this.gutscheinId = gutscheinId;
        return this;
    }

    public GuthabenBuchung vonGeraet(String geraet) {
        this.geraet = geraet;
        return this;
    }

    public GuthabenBuchung stornoVon(String buchungId) {
        this.stornoVonId = buchungId;
        return this;
    }

    public void storniert(Instant am) { this.storniertAm = am; }

    public boolean istStorniert() { return storniertAm != null; }

    public String getId() { return id; }
    public String getCustomerCardId() { return customerCardId; }
    public String getCardId() { return cardId; }
    public String getShopId() { return shopId; }
    public String getCustomerId() { return customerId; }
    public GuthabenArt getArt() { return art; }
    public long getDeltaCents() { return deltaCents; }
    public long getStandDanachCents() { return standDanachCents; }
    public String getStaffLabel() { return staffLabel; }
    public String getGeraet() { return geraet; }
    public String getOrtId() { return ortId; }
    public String getGutscheinId() { return gutscheinId; }
    public String getStornoVonId() { return stornoVonId; }
    public Instant getStorniertAm() { return storniertAm; }
    public Instant getCreatedAt() { return createdAt; }
    public String getIdempotenzKey() { return idempotenzKey; }
}
