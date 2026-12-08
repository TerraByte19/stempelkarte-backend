package com.example.stemplekarte.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Mitteilung des Betreibers an die Laeden, als Balken oben im Dashboard.
 * Zuerst fuer geplante Wartung: die AGB versprechen, dass Stampit sie
 * vorher per Mitteilung im Konto ankuendigt.
 *
 * <p>Gegenrichtung zu BetreiberHinweis (der geht vom System an den
 * Betreiber) - deshalb eine eigene Tabelle statt einer Art mehr dort.
 *
 * <p>shopId null = an alle Laeden. Wie bei BetreiberHinweis ohne
 * Fremdschluessel: geloeschte Laeden reissen keine Mitteilung mit, und der
 * Name steht als Schnappschuss fuer die Admin-Liste daneben.
 *
 * <p>Der Text ist einsprachig, so wie der Admin ihn schreibt, und wird im
 * Frontend nur als Text gesetzt, nie als HTML.
 */
@Entity
@Table(name = "laden_mitteilung", indexes = @Index(name = "idx_laden_mitteilung_bis", columnList = "sichtbar_bis"))
public class LadenMitteilung {

    public static final int TEXT_MAX = 1000;

    public enum Art { WARTUNG, INFO }

    @Id
    @Column(length = 40)
    private String id;

    @Column(name = "erstellt_am", nullable = false)
    private Instant erstelltAm;

    @Column(length = 16, nullable = false)
    private String art;

    @Column(length = TEXT_MAX, nullable = false)
    private String text;

    @Column(name = "sichtbar_von", nullable = false)
    private Instant sichtbarVon;

    @Column(name = "sichtbar_bis", nullable = false)
    private Instant sichtbarBis;

    @Column(name = "shop_id", length = 64)
    private String shopId;

    @Column(name = "shop_name", length = 255)
    private String shopName;

    protected LadenMitteilung() {}

    /** Prueft nichts - das macht LadenMitteilungService, bevor er anlegt. */
    public static LadenMitteilung create(Art art, String text, Instant von, Instant bis, String shopId, String shopName) {
        LadenMitteilung m = new LadenMitteilung();
        m.id = "LM-" + UUID.randomUUID();
        m.erstelltAm = Instant.now();
        m.art = art.name();
        m.text = text;
        m.sichtbarVon = von;
        m.sichtbarBis = bis;
        m.shopId = shopId;
        m.shopName = shopName;
        return m;
    }

    /** Zwischen von (einschliesslich) und bis (ausschliesslich). */
    public boolean sichtbar(Instant jetzt) {
        return !jetzt.isBefore(sichtbarVon) && jetzt.isBefore(sichtbarBis);
    }

    public String getId() { return id; }
    public Instant getErstelltAm() { return erstelltAm; }
    public String getArt() { return art; }
    public String getText() { return text; }
    public Instant getSichtbarVon() { return sichtbarVon; }
    public Instant getSichtbarBis() { return sichtbarBis; }
    public String getShopId() { return shopId; }
    public String getShopName() { return shopName; }
}
