package com.example.stemplekarte.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Geloeschte Kundenkarte, deren Objekt bei Google noch geleert werden muss
 * (wallet.GoogleLoeschungen). Nur die zufaellige Kartennummer, sonst nichts.
 * Verschwindet, sobald bei Google nichts mehr vom Kunden steht.
 */
@Entity
@Table(name = "google_loeschungen")
public class GoogleLoeschung {

    @Id
    @Column(name = "customer_card_id", length = 64)
    private String customerCardId;

    @Column(name = "vorgemerkt_am", nullable = false)
    private Instant vorgemerktAm;

    protected GoogleLoeschung() {}

    public static GoogleLoeschung von(String customerCardId, Instant jetzt) {
        GoogleLoeschung g = new GoogleLoeschung();
        g.customerCardId = customerCardId;
        g.vorgemerktAm = jetzt;
        return g;
    }

    public String getCustomerCardId() { return customerCardId; }
    public Instant getVorgemerktAm() { return vorgemerktAm; }
}
