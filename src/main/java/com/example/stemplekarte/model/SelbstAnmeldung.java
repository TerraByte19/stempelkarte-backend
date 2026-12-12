package com.example.stemplekarte.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Offene Selbst-Anmeldung eines Ladens (service.SelbstAnmeldungService).
 *
 * <p>Der Laden selbst entsteht erst mit dem Klick auf den Link in der
 * Bestaetigungs-Mail. Vorher liegt hier nur, was dafuer noetig ist. So
 * belegt eine Anmeldung, die nie bestaetigt wird, weder die E-Mail im
 * Laden-Bestand noch den Gratis-Monat, und sie steht nicht in der
 * Admin-Liste.
 *
 * <p>Kein Passwort hier: das legt erst fest, wer den Link aus dem Postfach
 * oeffnet. Sonst koennte ein Fremder die Anmeldung eines anderen mit
 * eigenem Passwort ueberschreiben, und der echte Inhaber schaltet mit dem
 * Klick auf den neuesten Link ein Konto frei, das der Fremde kennt.
 *
 * <p>Vom Link steht nur der SHA-256 hier: wer die Datenbank liest, kann
 * damit keinen Laden bestaetigen. 5 Tage nach Ablauf des Links wird die
 * Zeile geloescht, bestaetigt oder nicht (SelbstAnmeldungService.aufraeumen).
 */
@Entity
@Table(name = "selbst_anmeldung")
public class SelbstAnmeldung {

    /** So lange gilt ein Link. Mit jeder neuen Mail beginnt die Frist neu. */
    public static final Duration GUELTIG = Duration.ofHours(48);

    @Id
    @Column(length = 40)
    private String id;

    // Klein geschrieben und getrimmt, genau wie Shop.email.
    @Column(nullable = false, unique = true)
    private String email;

    @Column(nullable = false, length = 80)
    private String name;

    @Column(length = 5)
    private String language;

    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    private String tokenHash;

    @Column(name = "gueltig_bis", nullable = false)
    private Instant gueltigBis;

    // Wie viele Bestaetigungs-Mails rausgingen (Deckel gegen Mail-Bomben).
    @Column(name = "mails", nullable = false, columnDefinition = "integer default 0")
    private int mails;

    @Column(name = "erstellt_am", nullable = false)
    private Instant erstelltAm;

    @Column(name = "letzte_mail_am")
    private Instant letzteMailAm;

    // Gesetzt nach dem Klick. Die Zeile bleibt bis zum Aufraeumen, damit ein
    // zweiter Klick "schon bestaetigt" sagen kann statt "ungueltig".
    @Column(name = "bestaetigt_am")
    private Instant bestaetigtAm;

    @Column(name = "shop_id", length = 64)
    private String shopId;

    // Zustimmung im Formular (Haken: AGB und AVV, Datenschutz gelesen). Die
    // Fassung ist AGB_VERSION zum Zeitpunkt des Hakens, leer = keine gesetzt.
    // Beim Bestaetigen wandert sie an den Laden (Shop.agbAkzeptieren), wie
    // eine Zustimmung im AGB-Dialog.
    @Column(name = "agb_version", length = 40)
    private String agbVersion;

    @Column(name = "zugestimmt_am")
    private Instant zugestimmtAm;

    protected SelbstAnmeldung() {}

    public static SelbstAnmeldung neu(String email, String name, String language,
                                      String tokenHash, Instant jetzt) {
        SelbstAnmeldung a = new SelbstAnmeldung();
        a.id = UUID.randomUUID().toString();
        a.email = email;
        a.erstelltAm = jetzt;
        a.daten(name, language);
        a.neuerLink(tokenHash, jetzt);
        return a;
    }

    /** Erneute Anmeldung mit derselben E-Mail: es gilt die letzte Eingabe. */
    public void daten(String name, String language) {
        this.name = name;
        this.language = language;
    }

    /** Neuer Link: der alte gilt ab jetzt nicht mehr, die Frist beginnt neu. */
    public void neuerLink(String tokenHash, Instant jetzt) {
        this.tokenHash = tokenHash;
        this.gueltigBis = jetzt.plus(GUELTIG);
    }

    /**
     * Deckel neu, sobald der letzte Link abgelaufen ist. Sonst sperrte ein
     * Fremder mit fuenf Anmeldungen die Adresse, bis aufraeumen() die Zeile
     * nach Tagen loescht - und der echte Inhaber kaeme so lange nicht hinein.
     */
    public void mailsZuruecksetzen() {
        this.mails = 0;
    }

    public void mailGesendet(Instant jetzt) {
        this.mails++;
        this.letzteMailAm = jetzt;
    }

    /** Haken im Formular. Erneute Anmeldung: es zaehlt der letzte. */
    public void zugestimmt(String agbVersion, Instant jetzt) {
        this.agbVersion = agbVersion == null || agbVersion.isBlank() ? null : agbVersion;
        this.zugestimmtAm = jetzt;
    }

    public void bestaetigt(String shopId, Instant jetzt) {
        this.shopId = shopId;
        this.bestaetigtAm = jetzt;
    }

    public boolean istAbgelaufen(Instant jetzt) {
        return !jetzt.isBefore(gueltigBis);
    }

    public boolean istBestaetigt() { return bestaetigtAm != null; }

    public String getId() { return id; }
    public String getEmail() { return email; }
    public String getName() { return name; }
    public String getLanguage() { return language; }
    public String getTokenHash() { return tokenHash; }
    public Instant getGueltigBis() { return gueltigBis; }
    public int getMails() { return mails; }
    public Instant getErstelltAm() { return erstelltAm; }
    public Instant getLetzteMailAm() { return letzteMailAm; }
    public Instant getBestaetigtAm() { return bestaetigtAm; }
    public String getShopId() { return shopId; }
    public String getAgbVersion() { return agbVersion; }
    public Instant getZugestimmtAm() { return zugestimmtAm; }
}
