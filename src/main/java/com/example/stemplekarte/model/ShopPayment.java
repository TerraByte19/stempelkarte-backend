package com.example.stemplekarte.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Eine gebuchte Zahlung, die das Abo eines Ladens verlaengert hat (AboService).
 *
 * <p>Die Referenz ist eindeutig: dieselbe Zahlung verlaengert nie zweimal.
 * Bewusst ohne Fremdschluessel auf den Laden - der Eintrag bleibt als Beleg
 * stehen, auch wenn der Laden spaeter geloescht wird. Eintraege werden nie
 * geaendert oder geloescht.
 */
@Entity
@Table(name = "shop_payments")
public class ShopPayment {

    public static final int REFERENZ_MAX = 100;

    /** Wer gebucht hat: Knopf im Admin-Panel oder die Automatik mit API-Schluessel. */
    public static final String QUELLE_ADMIN = "ADMIN";
    public static final String QUELLE_AUTOMATIK = "AUTOMATIK";
    /** Bezahlte Rechnung von Stripe (SEPA-Lastschrift), gebucht von ZahlungBuchung. */
    public static final String QUELLE_STRIPE = "STRIPE";

    @Id
    @Column(length = 40)
    private String id;

    @Column(name = "shop_id", length = 64, nullable = false)
    private String shopId;

    @Column(name = "reference", length = REFERENZ_MAX, nullable = false, unique = true)
    private String reference;

    /** Gezahlter Betrag in Euro. Null = nicht angegeben (Knopf im Admin-Panel). */
    @Column(name = "amount", precision = 10, scale = 2)
    private BigDecimal amount;

    @Column(name = "months", nullable = false)
    private int months;

    /** Stand vor dieser Zahlung. Null = der Laden hatte noch kein Datum. */
    @Column(name = "paid_until_vorher")
    private LocalDate paidUntilVorher;

    @Column(name = "paid_until_nachher", nullable = false)
    private LocalDate paidUntilNachher;

    @Column(name = "quelle", length = 20)
    private String quelle;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ShopPayment() {}

    public static ShopPayment create(String shopId, String reference, BigDecimal amount, int months,
                                     LocalDate vorher, LocalDate nachher, String quelle) {
        ShopPayment p = new ShopPayment();
        p.id = "PAY-" + UUID.randomUUID();
        p.shopId = shopId;
        p.reference = reference;
        p.amount = amount;
        p.months = months;
        p.paidUntilVorher = vorher;
        p.paidUntilNachher = nachher;
        p.quelle = quelle;
        p.createdAt = Instant.now();
        return p;
    }

    public String getId() { return id; }
    public String getShopId() { return shopId; }
    public String getReference() { return reference; }
    public BigDecimal getAmount() { return amount; }
    public int getMonths() { return months; }
    public LocalDate getPaidUntilVorher() { return paidUntilVorher; }
    public LocalDate getPaidUntilNachher() { return paidUntilNachher; }
    public String getQuelle() { return quelle; }
    public Instant getCreatedAt() { return createdAt; }
}
