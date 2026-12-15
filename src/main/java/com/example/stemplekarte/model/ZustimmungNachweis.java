package com.example.stemplekarte.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Nachweis einer Zustimmung zu AGB und AVV (Rechtspruefung Frage 3 und 4):
 * welche Fassungen, wann, welcher Laden, welche E-Mail, in welcher Sprache
 * und mit genau welchem Haken-Text. Eine Zeile je Zustimmung, nie geaendert.
 *
 * <p>Der Laden selbst haelt nur den letzten Stand (Shop.agbVersion,
 * avvVersion). Hier bleibt auch die Geschichte stehen, wenn eine neue Fassung
 * die alte ersetzt - sonst liesse sich spaeter nicht mehr zeigen, welchem
 * Text der Laden damals zugestimmt hat.
 *
 * <p>shopId bewusst ohne Fremdschluessel: der Nachweis soll das Loeschen des
 * Ladens nicht blockieren und es auch nicht automatisch mitmachen. Beim
 * Loeschen des Ladens (LadenLoeschung) bekommt die Zeile laden_geloescht_am;
 * mit Ablauf des dritten Kalenderjahres danach loescht ZustimmungNachweisLoeschService
 * sie (regelmaessige Verjaehrung, §§ 195, 199 BGB: so lange kann der Vertragsschluss
 * noch streitig werden).
 */
@Entity
@Table(name = "zustimmung_nachweis", indexes = @Index(name = "idx_zustimmung_shop", columnList = "shop_id"))
public class ZustimmungNachweis {

    /** Wo zugestimmt wurde. */
    public enum Art {
        /** Selbst-Anmeldung, Schritt "Passwort festlegen". */
        ANMELDUNG,
        /** Dialog nach dem Login (Bestandslaeden, AGB_PFLICHT). */
        LOGIN_DIALOG,
        /** Alter Dialog (App vor dem AVV-Haken): nur AGB, kein AVV. */
        LOGIN_DIALOG_NUR_AGB
    }

    /** Laenge der Spalte haken_text. Die Saetze sind kurz, das reicht weit. */
    public static final int TEXT_MAX = 2000;

    @Id
    @Column(length = 40)
    private String id;

    @Column(name = "shop_id", nullable = false, length = 64)
    private String shopId;

    @Column(name = "art", nullable = false, length = 30)
    private String art;

    @Column(name = "agb_version", length = 40)
    private String agbVersion;

    @Column(name = "avv_version", length = 40)
    private String avvVersion;

    // Nur bei der Selbst-Anmeldung abgefragt, sonst null.
    @Column(name = "unternehmer")
    private Boolean unternehmer;

    @Column(name = "email", length = 255)
    private String email;

    @Column(name = "sprache", length = 5)
    private String sprache;

    // Alle Haken-Saetze, je Zeile einer, genau wie angezeigt (ohne Links).
    @Column(name = "haken_text", length = TEXT_MAX)
    private String hakenText;

    // Angaben des Ladens zum Zeitpunkt der Zustimmung (koennen spaeter fehlen,
    // z. B. bei der Selbst-Anmeldung: Inhaber und Anschrift kommen danach).
    @Column(name = "inhaber", length = 100)
    private String inhaber;

    @Column(name = "adresse", length = 200)
    private String adresse;

    @Column(name = "zeitpunkt", nullable = false)
    private Instant zeitpunkt;

    // Wann der Laden geloescht wurde (oder der Loeschlauf die Zeile ohne Laden
    // fand). Null = Laden besteht noch. Ab hier laeuft die Frist.
    @Column(name = "laden_geloescht_am")
    private Instant ladenGeloeschtAm;

    protected ZustimmungNachweis() {}

    public static ZustimmungNachweis neu(Shop shop, Art art, String agbVersion, String avvVersion,
                                         Boolean unternehmer, String email, String sprache,
                                         String hakenText, Instant zeitpunkt) {
        ZustimmungNachweis n = new ZustimmungNachweis();
        n.id = UUID.randomUUID().toString();
        n.shopId = shop.getId();
        n.art = art.name();
        n.agbVersion = agbVersion;
        n.avvVersion = avvVersion;
        n.unternehmer = unternehmer;
        n.email = email;
        n.sprache = sprache;
        n.hakenText = hakenText != null && hakenText.length() > TEXT_MAX ? hakenText.substring(0, TEXT_MAX) : hakenText;
        n.inhaber = shop.getInhaber();
        n.adresse = shop.getAdresse();
        n.zeitpunkt = zeitpunkt;
        return n;
    }

    public String getId() { return id; }
    public String getShopId() { return shopId; }
    public String getArt() { return art; }
    public String getAgbVersion() { return agbVersion; }
    public String getAvvVersion() { return avvVersion; }
    public Boolean getUnternehmer() { return unternehmer; }
    public String getEmail() { return email; }
    public String getSprache() { return sprache; }
    public String getHakenText() { return hakenText; }
    public String getInhaber() { return inhaber; }
    public String getAdresse() { return adresse; }
    public Instant getZeitpunkt() { return zeitpunkt; }
    public Instant getLadenGeloeschtAm() { return ladenGeloeschtAm; }
}
