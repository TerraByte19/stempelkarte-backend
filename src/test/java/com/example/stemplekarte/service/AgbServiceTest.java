package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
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
 */
class AgbServiceTest {

    private static final Instant JETZT = Instant.parse("2027-01-20T10:15:00Z");

    private ShopRepository repo;
    private Shop shop;

    @BeforeEach
    void aufbau() {
        repo = mock(ShopRepository.class);
        shop = Shop.create("inhaber@laden.de", "HASH", "Laden", 3);
        when(repo.findById(shop.getId())).thenReturn(Optional.of(shop));
    }

    private AgbService dienst(boolean pflicht, String version) {
        return new AgbService(pflicht, version, repo, Clock.fixed(JETZT, ZoneOffset.UTC));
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
        assertThat(stand.zustimmungNoetig()).isFalse();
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
        assertThatThrownBy(() -> agb.akzeptieren(shop.getId(), null, "inhaber@laden.de"))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(shop.getAgbVersion()).isNull();
    }

    @Test
    void oeffentlich_verraetDieFassungErstWennInKraft() {
        assertThat(dienst(false, "2027-01").oeffentlich().inKraft()).isFalse();
        assertThat(dienst(false, "2027-01").oeffentlich().version()).isNull();
        assertThat(dienst(true, "2027-01").oeffentlich().inKraft()).isTrue();
        assertThat(dienst(true, "2027-01").oeffentlich().version()).isEqualTo("2027-01");
    }
}
