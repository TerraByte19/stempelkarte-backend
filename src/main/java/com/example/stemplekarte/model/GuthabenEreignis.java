package com.example.stemplekarte.model;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

/**
 * Verlauf fuer den Inhaber: Vorgaenge, die keine Buchung sind, mit denen aber
 * jemand an fremdes Geld kaeme (neuer Code, Kartenlink, Karte ersetzt), und
 * geaenderte Tagesgrenzen (bis 17.12.2026 je Geraet und Laden, seit 18.12.
 * die des Ladens, vom Laden selbst). Wird nur angehaengt, nie geaendert.
 *
 * Nur Kennungen und Zeitpunkte: kein Code, kein Link, kein Name und keine
 * Nachricht des Kunden.
 */
@Entity
@Table(name = "guthaben_ereignisse", indexes = {
        @Index(name = "idx_guthaben_ereignis_shop", columnList = "shop_id, created_at"),
        @Index(name = "idx_guthaben_ereignis_gutschein", columnList = "gutschein_id")})
public class GuthabenEreignis {

    /** Als Text ohne CHECK-Regel: siehe GutscheinStatusSpalte. */
    @Converter
    public static class ArtSpalte implements AttributeConverter<GuthabenEreignisArt, String> {
        @Override
        public String convertToDatabaseColumn(GuthabenEreignisArt a) { return a == null ? null : a.name(); }

        @Override
        public GuthabenEreignisArt convertToEntityAttribute(String s) { return s == null ? null : GuthabenEreignisArt.valueOf(s); }
    }

    @Id
    @Column(length = 64)
    private String id;

    @Column(name = "shop_id", nullable = false, length = 64)
    private String shopId;

    @Convert(converter = ArtSpalte.class)
    @Column(name = "art", nullable = false, length = 24)
    private GuthabenEreignisArt art;

    /** Geraet ("Kasse 1") oder "Dashboard", nie das Token. */
    @Column(name = "staff_label")
    private String staffLabel;

    @Column(name = "ort_id", length = 64)
    private String ortId;

    @Column(name = "gutschein_id", length = 64)
    private String gutscheinId;

    @Column(name = "customer_card_id", length = 64)
    private String customerCardId;

    @Column(name = "betrag_cents")
    private Long betragCents;

    /** Zustand des Gutscheins vor dem neuen Code. */
    @Column(name = "status_vorher", length = 16)
    private String statusVorher;

    @Column(name = "verschenkt_am")
    private Instant verschenktAm;

    @Column(name = "gesperrt_am")
    private Instant gesperrtAm;

    @Column(name = "vorher_cents")
    private Long vorherCents;

    @Column(name = "nachher_cents")
    private Long nachherCents;

    /** Wie viele Geraete abgemeldet wurden. */
    @Column(name = "anzahl")
    private Integer anzahl;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected GuthabenEreignis() {}

    private static GuthabenEreignis neu(String shopId, GuthabenEreignisArt art, String wer, Instant am) {
        GuthabenEreignis e = new GuthabenEreignis();
        e.id = "GV-" + UUID.randomUUID();
        e.shopId = shopId;
        e.art = art;
        e.staffLabel = wer;
        e.createdAt = am;
        return e;
    }

    /** VOR dem neuen Code aufrufen: haelt fest, was der Gutschein bis dahin war. */
    public static GuthabenEreignis neuerCode(Gutschein g, String wer, String ortId, Instant am) {
        GuthabenEreignis e = neu(g.getShopId(), GuthabenEreignisArt.NEUER_CODE, wer, am);
        e.ortId = ortId;
        e.gutscheinId = g.getId();
        e.betragCents = g.getBetragCents();
        e.statusVorher = g.getStatus().name();
        e.verschenktAm = g.getVerschenktAm();
        e.gesperrtAm = g.getGesperrtAm();
        return e;
    }

    public static GuthabenEreignis kartenlink(String shopId, String customerCardId, long standCents, String wer,
                                              String ortId, Instant am) {
        GuthabenEreignis e = neu(shopId, GuthabenEreignisArt.KARTENLINK, wer, am);
        e.ortId = ortId;
        e.customerCardId = customerCardId;
        e.betragCents = standCents;
        return e;
    }

    /** customerCardId = die neue Karte: die alte gibt es danach nicht mehr. */
    public static GuthabenEreignis ersetzt(String shopId, String neueKarte, long standCents, String wer, Instant am) {
        GuthabenEreignis e = neu(shopId, GuthabenEreignisArt.KARTE_ERSETZT, wer, am);
        e.customerCardId = neueKarte;
        e.betragCents = standCents;
        return e;
    }

    /**
     * Tagesgrenze des Ladens geaendert (seit 18.12.2026 vom Laden selbst
     * festgelegt). vorher, nachher: null = keine Grenze.
     */
    public static GuthabenEreignis grenze(String shopId, Long vorher, Long nachher, String wer, Instant am) {
        GuthabenEreignis e = neu(shopId, GuthabenEreignisArt.GRENZE_LADEN, wer, am);
        e.vorherCents = vorher;
        e.nachherCents = nachher;
        return e;
    }

    public static GuthabenEreignis abgemeldet(String shopId, int anzahl, String wer, Instant am) {
        GuthabenEreignis e = neu(shopId, GuthabenEreignisArt.GERAETE_ABGEMELDET, wer, am);
        e.anzahl = anzahl;
        return e;
    }

    public String getId() { return id; }
    public String getShopId() { return shopId; }
    public GuthabenEreignisArt getArt() { return art; }
    public String getStaffLabel() { return staffLabel; }
    public String getOrtId() { return ortId; }
    public String getGutscheinId() { return gutscheinId; }
    public String getCustomerCardId() { return customerCardId; }
    public Long getBetragCents() { return betragCents; }
    public String getStatusVorher() { return statusVorher; }
    public Instant getVerschenktAm() { return verschenktAm; }
    public Instant getGesperrtAm() { return gesperrtAm; }
    public Long getVorherCents() { return vorherCents; }
    public Long getNachherCents() { return nachherCents; }
    public Integer getAnzahl() { return anzahl; }
    public Instant getCreatedAt() { return createdAt; }
}
