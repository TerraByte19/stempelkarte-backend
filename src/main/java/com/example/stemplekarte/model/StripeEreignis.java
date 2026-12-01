package com.example.stemplekarte.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Ein verarbeitetes Ereignis von Stripe. Stripe liefert Ereignisse manchmal
 * doppelt; die Kennung ist der Schluessel, damit jedes nur einmal wirkt.
 */
@Entity
@Table(name = "stripe_events")
public class StripeEreignis {

    @Id
    @Column(length = 80)
    private String id;

    @Column(name = "typ", length = 80, nullable = false)
    private String typ;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected StripeEreignis() {}

    public static StripeEreignis create(String id, String typ) {
        StripeEreignis e = new StripeEreignis();
        e.id = id;
        e.typ = typ;
        e.createdAt = Instant.now();
        return e;
    }

    public String getId() { return id; }
    public String getTyp() { return typ; }
    public Instant getCreatedAt() { return createdAt; }
}
