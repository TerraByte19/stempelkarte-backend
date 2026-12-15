package com.example.stemplekarte.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Hinweis an den Betreiber zu einem Zahlungs-Ereignis (Abbuchung
 * fehlgeschlagen, Lastschrift zurueckgeholt, Abo beendet). Steht im
 * Admin-Panel, die Mail an BETREIBER_MAIL ist nur noch Zugabe.
 *
 * <p>Bewusst ohne Fremdschluessel auf den Laden: der Hinweis bleibt stehen,
 * auch wenn der Laden spaeter geloescht wird. Nach zwoelf Monaten loescht ihn
 * HinweisLoeschService.
 */
@Entity
@Table(name = "betreiber_hinweis")
public class BetreiberHinweis {

    @Id
    @Column(length = 40)
    private String id;

    @Column(name = "erstellt_am", nullable = false)
    private Instant erstelltAm;

    /** ZahlungBuchung.Art als Text: FEHLGESCHLAGEN, ZURUECKGEHOLT, BEENDET. Dazu LOESCHUNG und LOGIN. */
    @Column(length = 30, nullable = false)
    private String art;

    @Column(name = "shop_id", length = 64)
    private String shopId;

    @Column(name = "shop_name", length = 255)
    private String shopName;

    @Column(length = 255, nullable = false)
    private String betreff;

    @Column(length = 2000, nullable = false)
    private String text;

    @Column(nullable = false)
    private boolean gelesen;

    protected BetreiberHinweis() {}

    public static BetreiberHinweis create(String art, String shopId, String shopName, String betreff, String text) {
        BetreiberHinweis h = new BetreiberHinweis();
        h.id = "BH-" + UUID.randomUUID();
        h.erstelltAm = Instant.now();
        h.art = kuerze(art == null ? "" : art, 30);
        h.shopId = shopId == null ? null : kuerze(shopId, 64);
        h.shopName = shopName == null ? null : kuerze(shopName, 255);
        h.betreff = kuerze(betreff == null ? "" : betreff, 255);
        h.text = kuerze(text == null ? "" : text, 2000);
        h.gelesen = false;
        return h;
    }

    private static String kuerze(String s, int max) {
        if (s.length() <= max) return s;
        // Kein halbes Surrogate-Paar (z. B. Emoji) stehen lassen.
        if (Character.isHighSurrogate(s.charAt(max - 1))) max--;
        return s.substring(0, max);
    }

    public void setGelesen(boolean gelesen) { this.gelesen = gelesen; }

    public String getId() { return id; }
    public Instant getErstelltAm() { return erstelltAm; }
    public String getArt() { return art; }
    public String getShopId() { return shopId; }
    public String getShopName() { return shopName; }
    public String getBetreff() { return betreff; }
    public String getText() { return text; }
    public boolean isGelesen() { return gelesen; }
}
