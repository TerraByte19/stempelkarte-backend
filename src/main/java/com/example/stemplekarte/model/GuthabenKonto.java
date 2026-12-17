package com.example.stemplekarte.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;

import java.time.LocalDate;

/**
 * Stand einer Guthabenkarte in Cent, eine Zeile je Kundenkarte.
 *
 * Bewusst NICHT auf CustomerCard: die hat weder @Version noch
 * @DynamicUpdate. Jeder Nachtjob (Rueckhol, Automationen, Kampagnen), der
 * eine frueher geladene Karte speichert, schriebe den alten Stand zurueck -
 * bei Stempeln aergerlich, bei Geld ein Schaden.
 *
 * Nur GuthabenService schreibt hier, immer unter Zeilensperre und immer
 * zusammen mit einer GuthabenBuchung. Es gilt jederzeit: standCents = Summe
 * der deltaCents aller Buchungen der Karte, nie negativ (die Datenbank
 * prueft das mit).
 *
 * Zwei geheime Codes, voneinander unabhaengig:
 * - zahlCode: Inhalt des QR-Codes ("SG:..."). Wer ihn zeigt, bezahlt. Neu
 *   16 Byte Zufall als Base32 (26 Zeichen), alt 32 Byte base64url (43), siehe
 *   service.ZahlCode.
 * - seitenCode: 32 Byte Zufall, base64url. Adresse der Kartenseite (/g/karte/...). Von dort kommt man an
 *   den Wallet-Pass und damit an den Zahlcode.
 * Anders als beim Gutschein stehen sie im Klartext da und nicht als Hash: der
 * Wallet-Pass wird nach jeder Buchung neu gebaut und braucht beide, und das
 * Personal kann einem Kunden seine Kartenseite wieder zeigen. Verlassen duerfen
 * sie den Server nur dort (GuthabenService.Codes).
 */
@Entity
@Table(name = "guthaben_konten", indexes = @Index(name = "idx_guthaben_konto_shop", columnList = "shop_id"))
public class GuthabenKonto {

    public static final int NACHRICHT_MAX = 300;
    public static final int VON_MAX = 40;

    /** Dieselbe ID wie die Kundenkarte (CustomerCard.id). */
    @Id
    @Column(name = "customer_card_id", length = 64)
    private String customerCardId;

    @Column(name = "shop_id", nullable = false, length = 64)
    private String shopId;

    @Column(name = "stand_cents", nullable = false)
    @org.hibernate.annotations.Check(constraints = "stand_cents >= 0")
    private long standCents;

    /** Letzter Tag, an dem noch abgebucht werden kann (Europe/Berlin). */
    @Column(name = "gueltig_bis", nullable = false)
    private LocalDate gueltigBis;

    /** Nachricht zum Geschenk. Privat: nur fuer den Karteninhaber, nie fuer den Laden. */
    @Column(name = "nachricht", length = NACHRICHT_MAX)
    private String nachricht;

    @Column(name = "nachricht_von", length = VON_MAX)
    private String nachrichtVon;

    @Column(name = "zahl_code", nullable = false, length = 43, unique = true)
    private String zahlCode;

    @Column(name = "seiten_code", nullable = false, length = 43, unique = true)
    private String seitenCode;

    @Version
    private Long version;

    protected GuthabenKonto() {}

    public static GuthabenKonto eroeffnen(String customerCardId, String shopId, LocalDate gueltigBis,
                                          String nachricht, String nachrichtVon, String zahlCode, String seitenCode) {
        GuthabenKonto k = new GuthabenKonto();
        k.customerCardId = customerCardId;
        k.shopId = shopId;
        k.gueltigBis = gueltigBis;
        k.nachricht = nachricht;
        k.nachrichtVon = nachrichtVon;
        k.zahlCode = zahlCode;
        k.seitenCode = seitenCode;
        return k;
    }

    /**
     * Stand aendern, mit Vorzeichen. Der Aufrufer hat die Grenzen schon
     * geprueft; unter null darf es trotzdem unter keinen Umstaenden gehen.
     */
    public void buche(long deltaCents) {
        long neu = Math.addExact(standCents, deltaCents);
        if (neu < 0) throw new IllegalArgumentException("Nicht genug Guthaben");
        this.standCents = neu;
    }

    /** Nach einer Aufladung. Verkuerzt nie. */
    public void verlaengern(LocalDate bis) {
        if (bis.isAfter(gueltigBis)) this.gueltigBis = bis;
    }

    public boolean abgelaufen(LocalDate heute) { return heute.isAfter(gueltigBis); }

    public String getCustomerCardId() { return customerCardId; }
    public String getShopId() { return shopId; }
    public long getStandCents() { return standCents; }
    public LocalDate getGueltigBis() { return gueltigBis; }
    public String getNachricht() { return nachricht; }
    public String getNachrichtVon() { return nachrichtVon; }
    @JsonIgnore
    public String getZahlCode() { return zahlCode; }
    @JsonIgnore
    public String getSeitenCode() { return seitenCode; }
}
