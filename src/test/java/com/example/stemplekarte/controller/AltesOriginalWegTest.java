package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.EinrichtungService;
import com.example.stemplekarte.service.LadenLoeschung;
import com.example.stemplekarte.wallet.CloudinaryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Ein ersetztes Originalbild verschwindet auch bei Cloudinary - aber nur, wenn
 * es weder der Laden noch eine seiner Karten noch braucht. Echte Datenbank,
 * Cloudinary nachgestellt (Adressen wie in echt, Version zaehlt hoch).
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:altesoriginal;DB_CLOSE_DELAY=-1")
class AltesOriginalWegTest {

    private static final String BILD = "QUJD";
    private static final String ORIGINAL = "T1JJRw";

    @Autowired private LogoController logo;
    @Autowired private HeroController hero;
    @Autowired private StampDesignController design;
    @Autowired private EinrichtungService einrichtung;
    @Autowired private LadenLoeschung loeschung;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository karten;
    @MockitoBean private CloudinaryService cloudinary;

    private Shop shop;
    private Card karte;
    private int version;

    @BeforeEach
    void aufbau() {
        Shop neu = Shop.create("orig-" + UUID.randomUUID() + "@test.invalid", "hash", "Laden", 3);
        neu.setSelbstAngemeldetAm(Instant.now());
        shop = shops.save(neu);
        karte = karten.save(Card.create(shop, "Karte", "x", 10, "Kaffee"));
        when(cloudinary.upload(anyString(), anyString(), any())).thenAnswer(i -> {
            String ordner = i.getArgument(2) == CloudinaryService.ImageType.ORIGINAL ? "originals" : "bilder";
            return "https://res.cloudinary.com/d/image/upload/v" + (++version) + "/stampit/" + ordner
                    + "/" + i.getArgument(1) + ".png";
        });
    }

    private Authentication auth() {
        Authentication a = mock(Authentication.class);
        when(a.getPrincipal()).thenReturn(new JwtAuthFilter.ShopPrincipal(shops.findById(shop.getId()).orElseThrow()));
        return a;
    }

    private StampDesignController.ImageUploadRequest bild(String original) {
        return new StampDesignController.ImageUploadRequest(BILD, "png", original, null);
    }

    private Card karte() { return karten.findById(karte.getId()).orElseThrow(); }
    private Shop laden() { return shops.findById(shop.getId()).orElseThrow(); }

    @Test
    void alleWege_uploadOhneOriginal_loeschtDieAlteDatei() {
        String id = karte.getId();
        design.uploadCardLogo(id, bild(ORIGINAL), auth());
        design.uploadCardHero(id, bild(ORIGINAL), auth());
        design.uploadCardStrip(id, bild(ORIGINAL), auth());
        design.uploadCardStampIcon(id, bild(ORIGINAL), auth());
        design.uploadShopStampIcon(bild(ORIGINAL), auth());
        logo.uploadLogo(new LogoController.LogoUploadRequest(BILD, "png", ORIGINAL, null), auth());
        hero.uploadHero(new HeroController.HeroUploadRequest(BILD, "png", ORIGINAL, null), auth());
        Card c = karte();
        Shop s = laden();
        List<String> alte = List.of(c.getLogoOriginalUrl(), c.getHeroOriginalUrl(), c.getStripOriginalUrl(),
                c.getStampIconOriginalUrl(), s.getStampIconOriginalUrl(), s.getLogoOriginalUrl(), s.getHeroOriginalUrl());
        verify(cloudinary, never()).loesche(any());

        design.uploadCardLogo(id, bild(null), auth());
        design.uploadCardHero(id, bild(null), auth());
        design.uploadCardStrip(id, bild(null), auth());
        design.uploadCardStampIcon(id, bild(null), auth());
        design.uploadShopStampIcon(bild(null), auth());
        logo.uploadLogo(new LogoController.LogoUploadRequest(BILD, "png", null, null), auth());
        hero.uploadHero(new HeroController.HeroUploadRequest(BILD, "png", null, null), auth());

        for (String alt : alte) verify(cloudinary).loesche(alt);
    }

    @Test
    void neuesOriginalUnterDemselbenNamen_wirdNichtGeloescht() {
        design.uploadCardLogo(karte.getId(), bild(ORIGINAL), auth());
        String alt = karte().getLogoOriginalUrl();
        design.uploadCardLogo(karte.getId(), bild(ORIGINAL), auth());
        // Andere Adresse (Version), aber dieselbe Datei.
        assertThat(karte().getLogoOriginalUrl()).isNotEqualTo(alt);
        verify(cloudinary, never()).loesche(any());
    }

    @Test
    void originalDesLadensAufDerKarte_bleibtBisEsKeinerMehrBraucht() {
        logo.uploadLogo(new LogoController.LogoUploadRequest(BILD, "png", ORIGINAL, null), auth());
        String ladenOriginal = laden().getLogoOriginalUrl();
        einrichtung.karte(shop.getId(), logoUebernehmen());
        assertThat(karte().getLogoOriginalUrl()).isEqualTo(ladenOriginal);

        // Laden verwirft sein Original: die Karte braucht die Datei noch.
        logo.uploadLogo(new LogoController.LogoUploadRequest(BILD, "png", null, null), auth());
        assertThat(laden().getLogoOriginalUrl()).isNull();
        verify(cloudinary, never()).loesche(any());

        // Jetzt auch die Karte.
        design.uploadCardLogo(karte.getId(), bild(null), auth());
        verify(cloudinary).loesche(ladenOriginal);
    }

    @Test
    void karteVerwirft_dateiDesLadensBleibt_auchMitNeuererVersion() {
        logo.uploadLogo(new LogoController.LogoUploadRequest(BILD, "png", ORIGINAL, null), auth());
        einrichtung.karte(shop.getId(), logoUebernehmen());
        // Neues Original am Laden, gleicher Dateiname: an der Karte steht noch die alte Version.
        logo.uploadLogo(new LogoController.LogoUploadRequest(BILD, "png", ORIGINAL, null), auth());
        assertThat(karte().getLogoOriginalUrl()).isNotEqualTo(laden().getLogoOriginalUrl());

        design.uploadCardLogo(karte.getId(), bild(null), auth());
        verify(cloudinary, never()).loesche(any());
    }

    @Test
    void einrichtung_ersetztDasEigeneOriginalDerKarte() {
        design.uploadCardLogo(karte.getId(), bild(ORIGINAL), auth());
        String eigenes = karte().getLogoOriginalUrl();
        logo.uploadLogo(new LogoController.LogoUploadRequest(BILD, "png", ORIGINAL, null), auth());

        einrichtung.karte(shop.getId(), logoUebernehmen());

        verify(cloudinary).loesche(eigenes);
        verify(cloudinary, never()).loesche(laden().getLogoOriginalUrl());
    }

    @Test
    void erstesStempelBildEntfernt_originalWeg() {
        design.uploadCardStampIcon(karte.getId(), bild(ORIGINAL), auth());
        String alt = karte().getStampIconOriginalUrl();
        design.setCardStampIcons(karte.getId(), new StampDesignController.StampIconsRequest(List.of()), auth());
        assertThat(karte().getStampIconOriginalUrl()).isNull();
        verify(cloudinary).loesche(alt);
    }

    @Test
    void cloudinaryFehler_gespeichertWirdTrotzdem() {
        design.uploadCardLogo(karte.getId(), bild(ORIGINAL), auth());
        when(cloudinary.loesche(any())).thenThrow(new RuntimeException("Netz weg"));
        var antwort = design.uploadCardLogo(karte.getId(), bild(null), auth());
        assertThat(antwort).containsEntry("logoOriginalUrl", "");
        assertThat(karte().getLogoUrl()).isEqualTo(antwort.get("logoUrl"));
        assertThat(karte().getLogoOriginalUrl()).isNull();
    }

    @Test
    void ladenLoeschen_nimmtVergesseneOriginaleMit() {
        // Adresse vergessen, Datei liegt noch (Cloudinary war nicht erreichbar).
        logo.uploadLogo(new LogoController.LogoUploadRequest(BILD, "png", ORIGINAL, null), auth());
        String bekannt = laden().getLogoOriginalUrl();

        LadenLoeschung.Ergebnis e = loeschung.loesche(shop.getId());
        when(cloudinary.loesche(any())).thenReturn(true);
        int geloescht = loeschung.bilderLoeschen(e);

        // Die Zahl im Bericht an den Betreiber zaehlt nur gespeicherte Bilder.
        assertThat(geloescht).isEqualTo(e.bilder().size());
        assertThat(e.bilder()).contains(bekannt);
        verify(cloudinary).loescheDatei("stampit/originals/logo-orig-" + karte.getId());
        verify(cloudinary).loescheDatei("stampit/originals/strip-orig-" + karte.getId());
        verify(cloudinary).loescheDatei("stampit/originals/hero-orig-" + shop.getId());
        verify(cloudinary, never()).loescheDatei("stampit/originals/logo-orig-" + shop.getId());
    }

    private static EinrichtungService.KartenWunsch logoUebernehmen() {
        return new EinrichtungService.KartenWunsch(null, null, null, null, null, null, true);
    }
}
