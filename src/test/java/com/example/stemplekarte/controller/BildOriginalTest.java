package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.wallet.CloudinaryService;
import com.example.stemplekarte.wallet.GoogleWalletService;
import com.example.stemplekarte.wallet.KartenPaesseAuffrischer;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.security.core.Authentication;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Nach jedem Upload gehoert das gespeicherte Original zum neuen Bild oder es
 * gibt keines. Sonst oeffnet "Ausschnitt bearbeiten" das alte Bild. Gilt fuer
 * Logo, Banner, Streifen und Stempel-Bild, an der Karte und am Laden.
 */
class BildOriginalTest {

    private static final String ALT = "https://bild/v1/original-alt.png";
    private static final String NEU = "https://bild/v2/original-neu.png";
    private static final String FERTIG = "https://bild/v2/ausschnitt.png";

    private static final CloudinaryService cloudinary = mock(CloudinaryService.class);
    private static final CardService cardService = mock(CardService.class);
    private static final StampDesignController design = new StampDesignController(
            mock(ShopRepository.class), cardService, cloudinary, mock(GoogleWalletService.class),
            mock(KartenPaesseAuffrischer.class));
    private static final LogoController logo = new LogoController(mock(ShopRepository.class), cloudinary);
    private static final HeroController hero = new HeroController(mock(ShopRepository.class), cloudinary);
    // Wie Spring Boot: unbekannte Felder werden ignoriert.
    private static final ObjectMapper json = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private Shop shop;
    private Card card;

    /** Alle Upload-Wege, die ein Original kennen. */
    enum Weg {
        KARTE_LOGO, KARTE_BANNER, KARTE_STREIFEN, KARTE_STEMPEL, LADEN_LOGO, LADEN_BANNER, LADEN_STEMPEL;

        Map<String, String> hochladen(String body, Authentication auth) throws Exception {
            var bild = json.readValue(body, StampDesignController.ImageUploadRequest.class);
            return switch (this) {
                case KARTE_LOGO -> design.uploadCardLogo("C", bild, auth);
                case KARTE_BANNER -> design.uploadCardHero("C", bild, auth);
                case KARTE_STREIFEN -> design.uploadCardStrip("C", bild, auth);
                case KARTE_STEMPEL -> design.uploadCardStampIcon("C", bild, auth);
                case LADEN_STEMPEL -> design.uploadShopStampIcon(bild, auth);
                case LADEN_LOGO -> logo.uploadLogo(
                        json.readValue(body, LogoController.LogoUploadRequest.class), auth);
                case LADEN_BANNER -> hero.uploadHero(
                        json.readValue(body, HeroController.HeroUploadRequest.class), auth);
            };
        }

        String feld() {
            return switch (this) {
                case KARTE_LOGO, LADEN_LOGO -> "logoOriginalUrl";
                case KARTE_BANNER, LADEN_BANNER -> "heroOriginalUrl";
                case KARTE_STREIFEN -> "stripOriginalUrl";
                case KARTE_STEMPEL, LADEN_STEMPEL -> "stampIconOriginalUrl";
            };
        }

        String gespeichert(Shop s, Card c) {
            return switch (this) {
                case KARTE_LOGO -> c.getLogoOriginalUrl();
                case KARTE_BANNER -> c.getHeroOriginalUrl();
                case KARTE_STREIFEN -> c.getStripOriginalUrl();
                case KARTE_STEMPEL -> c.getStampIconOriginalUrl();
                case LADEN_LOGO -> s.getLogoOriginalUrl();
                case LADEN_BANNER -> s.getHeroOriginalUrl();
                case LADEN_STEMPEL -> s.getStampIconOriginalUrl();
            };
        }
    }

    @BeforeEach
    void altesBildMitOriginal() {
        org.mockito.Mockito.reset(cloudinary);
        shop = Shop.create("original@test.invalid", "hash", "Testladen", 3);
        shop.setLogoOriginalUrl(ALT);
        shop.setHeroOriginalUrl(ALT);
        shop.setStampIconOriginalUrl(ALT);
        card = Card.create(shop, "Karte", "Beschreibung", 10, "Gratis");
        card.setLogoOriginalUrl(ALT);
        card.setHeroOriginalUrl(ALT);
        card.setStripOriginalUrl(ALT);
        card.setStampIconOriginalUrl(ALT);
        when(cardService.getByIdAndShop(anyString(), any())).thenReturn(card);
        when(cloudinary.upload(eq("QUJD"), anyString(), any())).thenReturn(FERTIG);
        when(cloudinary.upload(eq("T1JJRw"), anyString(), eq(CloudinaryService.ImageType.ORIGINAL))).thenReturn(NEU);
        when(cloudinary.upload(eq("UklFU0U"), anyString(), eq(CloudinaryService.ImageType.ORIGINAL)))
                .thenThrow(new IllegalArgumentException("Bild zu groß (max. 5 MB)"));
    }

    private Authentication auth() {
        Authentication auth = mock(Authentication.class);
        when(auth.getPrincipal()).thenReturn(new JwtAuthFilter.ShopPrincipal(shop));
        return auth;
    }

    private void erwarte(Weg weg, Map<String, String> antwort, String original) {
        assertThat(antwort).containsValue(FERTIG);
        // "" statt fehlendem Feld: so blendet auch ein aelteres Frontend den
        // Knopf "Bearbeiten" aus, statt das alte Bild weiter anzubieten.
        assertThat(antwort).containsEntry(weg.feld(), original != null ? original : "");
        assertThat(weg.gespeichert(shop, card)).isEqualTo(original);
    }

    @ParameterizedTest
    @EnumSource(Weg.class)
    void mitOriginalWirdDasNeueGespeichert(Weg weg) throws Exception {
        erwarte(weg, weg.hochladen("{\"base64\":\"QUJD\",\"extension\":\"png\",\"originalBase64\":\"T1JJRw\"}", auth()), NEU);
    }

    @ParameterizedTest
    @EnumSource(Weg.class)
    void ohneOriginalFaelltDasAlteWeg(Weg weg) throws Exception {
        erwarte(weg, weg.hochladen("{\"base64\":\"QUJD\",\"extension\":\"png\"}", auth()), null);
        verify(cloudinary, never()).upload(any(), anyString(), eq(CloudinaryService.ImageType.ORIGINAL));
    }

    @ParameterizedTest
    @EnumSource(Weg.class)
    void zuGrossesOriginalKipptDenUploadNicht(Weg weg) throws Exception {
        erwarte(weg, weg.hochladen("{\"base64\":\"QUJD\",\"extension\":\"png\",\"originalBase64\":\"UklFU0U\"}", auth()), null);
    }

    @ParameterizedTest
    @EnumSource(Weg.class)
    void neuerAusschnittAusDemGespeichertenBehaeltDasOriginal(Weg weg) throws Exception {
        erwarte(weg, weg.hochladen("{\"base64\":\"QUJD\",\"extension\":\"png\",\"originalUrl\":\"" + ALT + "\"}", auth()), ALT);
    }

    @ParameterizedTest
    @EnumSource(Weg.class)
    void fremdeAdresseWirdNieUebernommen(Weg weg) throws Exception {
        erwarte(weg, weg.hochladen("{\"base64\":\"QUJD\",\"extension\":\"png\",\"originalUrl\":\"https://boese.example/x.png\"}", auth()), null);
    }
}
