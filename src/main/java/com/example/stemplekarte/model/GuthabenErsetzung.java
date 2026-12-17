package com.example.stemplekarte.model;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

/**
 * Protokoll: eine Guthabenkarte wurde durch eine neue ersetzt (verloren,
 * gestohlen, Screenshot im Umlauf). Nur Kennungen, nie ein Code.
 *
 * Zugleich das Gedaechtnis gegen doppeltes Ausfuehren: derselbe
 * Vorgangs-Schluessel liefert die Karte von damals noch einmal, und eine alte
 * Karte laesst sich genau einmal ersetzen.
 */
@Entity
@Table(name = "guthaben_ersetzungen", uniqueConstraints = {
        @UniqueConstraint(name = "uk_guthaben_ersetzung_key", columnNames = {"shop_id", "idempotenz_key"}),
        @UniqueConstraint(name = "uk_guthaben_ersetzung_alt", columnNames = "alte_karte")})
public class GuthabenErsetzung {

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "shop_id", nullable = false, length = 64)
    private String shopId;

    /** Kundenkarten-ID vorher. Es gibt sie danach nicht mehr. */
    @Column(name = "alte_karte", nullable = false, length = 64)
    private String alteKarte;

    @Column(name = "neue_karte", nullable = false, length = 64)
    private String neueKarte;

    @Column(name = "idempotenz_key", nullable = false, length = 80)
    private String idempotenzKey;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected GuthabenErsetzung() {}

    public static GuthabenErsetzung neu(String shopId, String alteKarte, String neueKarte, String key, Instant am) {
        GuthabenErsetzung e = new GuthabenErsetzung();
        e.id = "GE-" + UUID.randomUUID();
        e.shopId = shopId;
        e.alteKarte = alteKarte;
        e.neueKarte = neueKarte;
        e.idempotenzKey = key;
        e.createdAt = am;
        return e;
    }

    public String getId() { return id; }
    public String getShopId() { return shopId; }
    public String getAlteKarte() { return alteKarte; }
    public String getNeueKarte() { return neueKarte; }
    public Instant getCreatedAt() { return createdAt; }
}
