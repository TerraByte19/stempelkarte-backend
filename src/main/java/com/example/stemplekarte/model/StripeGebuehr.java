package com.example.stemplekarte.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Eine an den Laden weitergegebene Stripe-Gebuehr (service.RuecklastschriftGebuehr):
 * geplatzte Lastschrift oder Rueckholung. Die Kennung ist der Anlass
 * (FEHL-<Abbuchung> bzw. RUECK-<Rueckholung>), damit jeder Anlass hoechstens
 * eine Gebuehr erzeugt - auch wenn Stripe dieselbe Meldung mehrfach schickt.
 */
@Entity
@Table(name = "stripe_gebuehren")
public class StripeGebuehr {

    public static final String ART_FEHLSCHLAG = "FEHLSCHLAG";
    public static final String ART_RUECKHOLUNG = "RUECKHOLUNG";

    @Id
    @Column(length = 100)
    private String id;

    @Column(name = "shop_id", length = 40, nullable = false)
    private String shopId;

    @Column(name = "art", length = 20, nullable = false)
    private String art;

    @Column(name = "cent", nullable = false)
    private int cent;

    // Rechnungsposten bei Stripe (ii_...), haengt bis zur naechsten Rechnung am Kunden.
    @Column(name = "stripe_posten", length = 64)
    private String stripePosten;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected StripeGebuehr() {}

    public static StripeGebuehr create(String id, String shopId, String art, int cent, String stripePosten) {
        StripeGebuehr g = new StripeGebuehr();
        g.id = id;
        g.shopId = shopId;
        g.art = art;
        g.cent = cent;
        g.stripePosten = stripePosten;
        g.createdAt = Instant.now();
        return g;
    }

    public String getId() { return id; }
    public String getShopId() { return shopId; }
    public String getArt() { return art; }
    public int getCent() { return cent; }
    public String getStripePosten() { return stripePosten; }
    public Instant getCreatedAt() { return createdAt; }
}
