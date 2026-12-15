package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ZustimmungNachweis;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.ZustimmungNachweisRepository;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AGB-Zustimmung: Schalter aus = nichts passiert. Schalter an = Dialog, bis
 * die aktuelle Fassung akzeptiert ist. Neue Fassung = erneut zustimmen.
 *
 * <p>Seit dem AVV-Haken (Rechtspruefung Frage 4): Pflicht und "in Kraft" erst
 * mit BEIDEN Fassungen (AGB_VERSION und AVV_VERSION). Vorher haette ein Laden
 * einem Entwurf zugestimmt. Der neue Dialog speichert beide Fassungen, den
 * Haken-Text in der Sprache der Oberflaeche und fragt fehlende Angaben
 * (Inhaber, Anschrift) mit ab. Eine aeltere App schickt nur die AGB-Fassung:
 * dann zaehlt nur die AGB, der AVV bleibt offen.
 */
class AgbServiceTest {

    private static final Instant JETZT = Instant.parse("2027-01-20T10:15:00Z");

    private ShopRepository repo;
    private ZustimmungNachweisRepository nachweise;
    private Shop shop;

    @BeforeEach
    void aufbau() {
        repo = mock(ShopRepository.class);
        nachweise = mock(ZustimmungNachweisRepository.class);
        when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
        shop = Shop.create("inhaber@laden.de", "HASH", "Laden", 3);
        when(repo.findById(shop.getId())).thenReturn(Optional.of(shop));
    }

    private AgbService dienst(boolean pflicht, String version) {
        return dienst(pflicht, version, "2027-01-avv");
    }

    private AgbService dienst(boolean pflicht, String version, String avv) {
        return new AgbService(pflicht, version, avv, repo, nachweise, Clock.fixed(JETZT, ZoneOffset.UTC));
    }

    private static AgbService.Zustimmung neu(String agb, String avv, String inhaber,
                                             String strasse, String plz, String ort, String sprache) {
        return new AgbService.Zustimmung(agb, avv, inhaber, strasse, plz, ort, sprache, true);
    }

    /**
     * Dialog nach dem Login: eigener Haken "als Unternehmer" (Frage 27). Fehlt
     * er oder ist er nicht gesetzt, 400 und nichts gespeichert.
     */
    @Test
    void neuerDialog_ohneUnternehmerHaken_400() {
        shop.setInhaber("Erika Muster");
        shop.setAdresse("Ringstraße 5, 70173 Stuttgart");
        AgbService agb = dienst(true, "2027-01");
        for (Boolean u : new Boolean[] {null, false}) {
            assertThatThrownBy(() -> agb.akzeptieren(shop.getId(), new AgbService.Zustimmung("2027-01", "2027-01-avv",
                    null, null, null, null, "de", u), "inhaber@laden.de"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Unternehmer");
        }
        assertThat(shop.getAgbVersion()).isNull();
        assertThat(shop.getAvvVersion()).isNull();
        verify(nachweise, never()).save(any());
    }

    @Test
    void schalterAus_keinDialog_undZustimmenGehtNicht() {
        AgbService agb = dienst(false, "2027-01");
        var stand = agb.stand(shop);
        assertThat(stand.pflicht()).isFalse();
        assertThat(stand.zustimmungNoetig()).isFalse();
        assertThatThrownBy(() -> agb.akzeptieren(shop.getId(), "2027-01", "inhaber@laden.de"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        verify(repo, never()).save(any());
        assertThat(shop.getAgbVersion()).isNull();
    }

    @Test
    void schalterAn_ohneVersion_bleibtAus() {
        AgbService agb = dienst(true, "  ");
        assertThat(agb.pflicht()).isFalse();
        assertThat(agb.stand(shop).zustimmungNoetig()).isFalse();
    }

    @Test
    void zuLangeVersion_bleibtAus() {
        AgbService agb = dienst(true, "x".repeat(41));
        assertThat(agb.pflicht()).isFalse();
        assertThat(agb.version()).isEmpty();
        assertThat(dienst(true, "x".repeat(40)).pflicht()).isTrue();
    }

    @Test
    void schalterAn_nochNieZugestimmt_dialog() {
        var stand = dienst(true, "2027-01").stand(shop);
        assertThat(stand.pflicht()).isTrue();
        assertThat(stand.version()).isEqualTo("2027-01");
        assertThat(stand.akzeptiert()).isFalse();
        assertThat(stand.zustimmungNoetig()).isTrue();
    }

    @Test
    void zustimmen_speichertVersionZeitUndLogin() {
        AgbService agb = dienst(true, "2027-01");
        var stand = agb.akzeptieren(shop.getId(), "2027-01", "inhaber@laden.de");

        assertThat(shop.getAgbVersion()).isEqualTo("2027-01");
        assertThat(shop.getAgbAkzeptiertAm()).isEqualTo(JETZT);
        assertThat(shop.getAgbAkzeptiertVon()).isEqualTo("inhaber@laden.de");
        verify(repo).save(shop);
        assertThat(stand.akzeptiert()).isTrue();
        // Nur die AGB (alter Aufruf ohne AVV): der Dialog fragt weiter, siehe alterDialog_nurAgb.
        assertThat(stand.akzeptiertAm()).isEqualTo(JETZT.toString());
    }

    @Test
    void zweitesZustimmen_aendertDenNachweisNicht() {
        shop.agbAkzeptieren("2027-01", "inhaber@laden.de", Instant.parse("2027-01-02T08:00:00Z"));
        dienst(true, "2027-01").akzeptieren(shop.getId(), "2027-01", "andere@laden.de");
        assertThat(shop.getAgbAkzeptiertAm()).isEqualTo(Instant.parse("2027-01-02T08:00:00Z"));
        assertThat(shop.getAgbAkzeptiertVon()).isEqualTo("inhaber@laden.de");
        verify(repo, never()).save(any());
    }

    @Test
    void neueFassung_mussErneutZugestimmtWerden() {
        shop.agbAkzeptieren("2027-01", "inhaber@laden.de", Instant.parse("2027-01-02T08:00:00Z"));
        var stand = dienst(true, "2027-07").stand(shop);
        assertThat(stand.akzeptiert()).isFalse();
        assertThat(stand.akzeptierteVersion()).isEqualTo("2027-01");
        assertThat(stand.zustimmungNoetig()).isTrue();
    }

    @Test
    void veralteteFassungImDialog_409() {
        AgbService agb = dienst(true, "2027-07");
        assertThatThrownBy(() -> agb.akzeptieren(shop.getId(), "2027-01", "inhaber@laden.de"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> agb.akzeptieren(shop.getId(), (String) null, "inhaber@laden.de"))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(shop.getAgbVersion()).isNull();
    }

    /**
     * In Kraft = beide Fassungen gesetzt, auch ohne AGB_PFLICHT: neue Laeden
     * stimmen dann bei der Selbst-Anmeldung zu, /agb darf nicht "Entwurf" sagen.
     * Fehlt eine Fassung, ist es ein Entwurf - und keine Kennung wird verraten.
     */
    @Test
    void oeffentlich_inKraftErstMitBeidenFassungen() {
        assertThat(dienst(false, "2027-01", "").oeffentlich().inKraft()).isFalse();
        assertThat(dienst(false, "2027-01", "").oeffentlich().version()).isNull();
        assertThat(dienst(true, "", "2027-01-avv").oeffentlich().inKraft()).isFalse();
        var an = dienst(false, "2027-01", "2027-01-avv").oeffentlich();
        assertThat(an.inKraft()).isTrue();
        assertThat(an.version()).isEqualTo("2027-01");
        assertThat(an.avvVersion()).isEqualTo("2027-01-avv");
    }

    @Test
    void schalterAn_ohneAvvFassung_bleibtAus() {
        AgbService agb = dienst(true, "2027-01", " ");
        assertThat(agb.pflicht()).isFalse();
        assertThat(agb.fassungenGesetzt()).isFalse();
        assertThat(agb.stand(shop).zustimmungNoetig()).isFalse();
        assertThat(dienst(true, "2027-01", "x".repeat(41)).fassungenGesetzt()).isFalse();
    }

    @Test
    void neuerDialog_speichertBeideFassungen_angaben_undDenNachweis() {
        AgbService agb = dienst(true, "2027-01");
        var stand = agb.akzeptieren(shop.getId(),
                neu("2027-01", "2027-01-avv", "  Ali   Yilmaz ", "Hauptstraße 1", "10115", "Berlin", "tr"),
                "inhaber@laden.de");

        assertThat(shop.hatAgbAkzeptiert("2027-01")).isTrue();
        assertThat(shop.hatAvvAkzeptiert("2027-01-avv")).isTrue();
        assertThat(shop.getAvvAkzeptiertAm()).isEqualTo(JETZT);
        assertThat(shop.getInhaber()).isEqualTo("Ali Yilmaz");
        assertThat(shop.getAdresse()).isEqualTo("Hauptstraße 1, 10115 Berlin");
        assertThat(stand.zustimmungNoetig()).isFalse();
        assertThat(stand.angabenFehlen()).isFalse();

        ArgumentCaptor<ZustimmungNachweis> n = ArgumentCaptor.forClass(ZustimmungNachweis.class);
        verify(nachweise).save(n.capture());
        ZustimmungNachweis z = n.getValue();
        assertThat(z.getShopId()).isEqualTo(shop.getId());
        assertThat(z.getArt()).isEqualTo("LOGIN_DIALOG");
        assertThat(z.getAgbVersion()).isEqualTo("2027-01");
        assertThat(z.getAvvVersion()).isEqualTo("2027-01-avv");
        assertThat(z.getEmail()).isEqualTo("inhaber@laden.de");
        assertThat(z.getSprache()).isEqualTo("tr");
        assertThat(z.getHakenText()).isEqualTo(ZustimmungTexte.LOGIN_DIALOG.get("tr") + "\n"
                + ZustimmungTexte.UNTERNEHMER_DIALOG.get("tr"));
        assertThat(z.getUnternehmer()).isTrue();
        assertThat(z.getInhaber()).isEqualTo("Ali Yilmaz");
        assertThat(z.getZeitpunkt()).isEqualTo(JETZT);
    }

    /** Ein AVV ohne bestimmten Verantwortlichen taugt nichts: ohne Angaben 400, nichts gespeichert. */
    @Test
    void neuerDialog_ohneInhaberUndAnschrift_400() {
        AgbService agb = dienst(true, "2027-01");
        assertThatThrownBy(() -> agb.akzeptieren(shop.getId(),
                neu("2027-01", "2027-01-avv", null, null, null, null, "de"), "inhaber@laden.de"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> agb.akzeptieren(shop.getId(),
                neu("2027-01", "2027-01-avv", "12", "Hauptstraße 1", "10115", "Berlin", "de"), "inhaber@laden.de"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(shop.getAgbVersion()).isNull();
        assertThat(shop.getAvvVersion()).isNull();
        verify(nachweise, never()).save(any());
    }

    /** Angaben schon da (Profil, Assistent): der Dialog muss sie nicht noch einmal schicken. */
    @Test
    void neuerDialog_vorhandeneAngabenBleiben() {
        shop.setInhaber("Erika Muster");
        shop.setAdresse("Ringstraße 5, 70173 Stuttgart");
        dienst(true, "2027-01").akzeptieren(shop.getId(),
                neu("2027-01", "2027-01-avv", null, "", null, null, "de"), "inhaber@laden.de");
        assertThat(shop.getInhaber()).isEqualTo("Erika Muster");
        assertThat(shop.getAdresse()).isEqualTo("Ringstraße 5, 70173 Stuttgart");
        assertThat(shop.hatAvvAkzeptiert("2027-01-avv")).isTrue();
    }

    @Test
    void neuerDialog_veralteteAvvFassung_409() {
        shop.setInhaber("Erika Muster");
        shop.setAdresse("Ringstraße 5, 70173 Stuttgart");
        assertThatThrownBy(() -> dienst(true, "2027-01").akzeptieren(shop.getId(),
                neu("2027-01", "2026-12-avv", null, null, null, null, "de"), "inhaber@laden.de"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(shop.getAgbVersion()).isNull();
    }

    /**
     * Aeltere App (Dialog "Ich habe die AGB gelesen", ohne AVV): die AGB
     * zaehlt, der AVV bleibt offen, also fragt der Dialog weiter. Nachweis
     * mit dem alten Satz.
     */
    @Test
    void alterDialog_nurAgb_avvBleibtOffen() {
        AgbService agb = dienst(true, "2027-01");
        var stand = agb.akzeptieren(shop.getId(), "2027-01", "inhaber@laden.de");
        assertThat(shop.hatAgbAkzeptiert("2027-01")).isTrue();
        assertThat(shop.getAvvVersion()).isNull();
        assertThat(stand.akzeptiert()).isTrue();
        assertThat(stand.avvAkzeptiert()).isFalse();
        assertThat(stand.zustimmungNoetig()).isTrue();
        ArgumentCaptor<ZustimmungNachweis> n = ArgumentCaptor.forClass(ZustimmungNachweis.class);
        verify(nachweise).save(n.capture());
        assertThat(n.getValue().getArt()).isEqualTo("LOGIN_DIALOG_NUR_AGB");
        assertThat(n.getValue().getAvvVersion()).isNull();
        assertThat(n.getValue().getHakenText()).isEqualTo("Ich habe die AGB gelesen und stimme zu");
        // Die alte App schickt keine Sprache: nicht raten.
        assertThat(n.getValue().getSprache()).isNull();
    }

    /** Alles zugestimmt, aber Inhaber fehlt: der Dialog kommt (nur mit Schalter an). */
    @Test
    void fehlendeAngaben_zeigenDenDialogNurMitSchalter() {
        shop.vertragZustimmen("2027-01", "2027-01-avv", "inhaber@laden.de", JETZT);
        assertThat(dienst(true, "2027-01").stand(shop).zustimmungNoetig()).isTrue();
        assertThat(dienst(true, "2027-01").stand(shop).angabenFehlen()).isTrue();
        assertThat(dienst(false, "2027-01").stand(shop).zustimmungNoetig()).isFalse();
    }

    @Test
    void anmeldung_speichertBeideHakenAlsNachweis() {
        AgbService agb = dienst(false, "2027-01");
        agb.anmeldungZustimmen(shop, "neu@laden.de", "en", JETZT);
        assertThat(shop.hatAgbAkzeptiert("2027-01")).isTrue();
        assertThat(shop.hatAvvAkzeptiert("2027-01-avv")).isTrue();
        assertThat(shop.getAgbAkzeptiertVon()).isEqualTo("neu@laden.de");
        ArgumentCaptor<ZustimmungNachweis> n = ArgumentCaptor.forClass(ZustimmungNachweis.class);
        verify(nachweise).save(n.capture());
        assertThat(n.getValue().getArt()).isEqualTo("ANMELDUNG");
        assertThat(n.getValue().getUnternehmer()).isTrue();
        assertThat(n.getValue().getSprache()).isEqualTo("en");
        assertThat(n.getValue().getHakenText())
                .isEqualTo(ZustimmungTexte.AGB_AVV.get("en") + "\n" + ZustimmungTexte.UNTERNEHMER.get("en"));
    }

    /** Ohne gueltige Fassungen nie eine Zustimmung, auch nicht aus Versehen. */
    @Test
    void anmeldung_ohneFassung_wirdNichtsGespeichert() {
        assertThatThrownBy(() -> dienst(false, "2027-01", "").anmeldungZustimmen(shop, "neu@laden.de", "de", JETZT))
                .isInstanceOf(IllegalStateException.class);
        assertThat(shop.getAgbVersion()).isNull();
        verify(nachweise, never()).save(any());
    }

    @Test
    void profil_angabenWerdenGeprueftUndGespeichert() {
        AgbService agb = dienst(false, "");
        agb.angabenSpeichern(shop.getId(), "Erika Muster", "Ringstraße 5", "70173", "Stuttgart");
        assertThat(shop.getInhaber()).isEqualTo("Erika Muster");
        assertThat(shop.getAdresse()).isEqualTo("Ringstraße 5, 70173 Stuttgart");
        assertThatThrownBy(() -> agb.angabenSpeichern(shop.getId(), "", "Ringstraße 5", "70173", "Stuttgart"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> agb.angabenSpeichern(shop.getId(), "Erika", "Ringstraße 5", "7", "Stuttgart"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
