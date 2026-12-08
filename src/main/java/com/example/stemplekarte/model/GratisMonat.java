package com.example.stemplekarte.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Merker: an diese E-Mail ging schon einmal ein Gratis-Monat (ShopService).
 * Bleibt stehen, auch wenn der Laden geloescht wird - genau dann soll ein
 * neu angelegter Laden mit derselben Adresse keinen zweiten bekommen.
 *
 * <p>Geloescht wird er nach 2 Jahren ohne neues Ereignis (GratisMonatAufraeumen).
 *
 * <p>Gespeichert wird nur der SHA-256 der normierten Adresse, nicht die
 * Adresse selbst: nach dem Loeschen des Ladens soll hier keine lesbare
 * E-Mail zurueckbleiben. Zum Wiedererkennen reicht der Hash.
 */
@Entity
@Table(name = "gratis_monate")
public class GratisMonat {

    @Id
    @Column(length = 64)
    private String id;

    // Der Laden, der den Gratis-Monat bekam (nur zur Nachverfolgung im Log/DB).
    @Column(name = "shop_id", length = 40)
    private String shopId;

    // Letztes Ereignis zu dieser E-Mail (Anlage, erneuter Anlageversuch,
    // Loeschen). Nach stempelkarte.gratis-monat-aufbewahrung-tage (Standard
    // 730) ab hier loescht GratisMonatAufraeumen den Merker.
    @Column(name = "angelegt_am", nullable = false)
    private Instant angelegtAm;

    protected GratisMonat() {}

    public static GratisMonat create(String hash, String shopId) {
        GratisMonat g = new GratisMonat();
        g.id = hash;
        g.shopId = shopId;
        g.angelegtAm = Instant.now();
        return g;
    }

    /** Merker erneut geschrieben: die Aufbewahrungsfrist laeuft ab jetzt neu. */
    public void erneuern() {
        this.angelegtAm = Instant.now();
    }

    public String getId() { return id; }
    public String getShopId() { return shopId; }
    public Instant getAngelegtAm() { return angelegtAm; }
}
