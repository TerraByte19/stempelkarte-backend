package com.example.stemplekarte.controller;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.NfcTag;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.NfcTagRepository;
import com.example.stemplekarte.repository.ScanLogRepository;
import com.example.stemplekarte.repository.SentNewsletterRepository;
import com.example.stemplekarte.repository.ShopOrtRepository;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.EmailService;
import com.example.stemplekarte.service.GesperrteKartenAuffrischer;
import com.example.stemplekarte.service.NewsletterService;
import com.example.stemplekarte.service.RewardService;
import com.example.stemplekarte.service.ShopService;
import com.example.stemplekarte.service.StatsService;
import com.example.stemplekarte.wallet.CloudinaryService;
import com.example.stemplekarte.wallet.WalletNotifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Kette: den alten Einzel-Link einer Stempelkarte abschalten.
 *
 * Vorher stempelte {@code /t/<card.nfcToken>} bei Ketten einfach weiter und
 * zaehlte als Hauptstandort, war aber nirgends zu sehen und nicht
 * abzuschalten: das Frontend zeigt Ketten nur die NFC-Karten der Filialen,
 * kein Endpunkt setzte den Token auf null, und GET /nfc legte sogar still
 * einen neuen an. Festgenagelt wird:
 * <ul>
 *   <li>die Abfrage meldet nur, ob ein Einzel-Link existiert, und legt keinen an;</li>
 *   <li>nach dem Abschalten antwortet der alte Link wie ein unbekannter;</li>
 *   <li>die Links der Filial-NFC-Karten stempeln weiter;</li>
 *   <li>nur Tarif Kette und nur die eigene Karte;</li>
 *   <li>GET /nfc und POST /nfc/neu erzeugen bei Ketten keinen Einzel-Link mehr.</li>
 * </ul>
 */
class EinzelLinkAbschaltenTest {

    private static final String SECRET = "test-geheim-mindestens-32-zeichen-lang-ok";

    private CardService cardService;
    private NfcTagRepository tags;
    private NfcTagController tagController;
    private ShopController shopController;
    private Shop shop;
    private Authentication auth;

    @BeforeEach
    void aufbau() {
        cardService = mock(CardService.class);
        tags = mock(NfcTagRepository.class);
        AppProperties props = new AppProperties(
                10, "http://localhost:8080", null, null, null,
                new AppProperties.Nfc(true, SECRET, 120));
        tagController = new NfcTagController(cardService, tags, mock(ShopOrtRepository.class), props);
        shopController = new ShopController(mock(ShopService.class), cardService,
                mock(CustomerCardRepository.class), mock(CloudinaryService.class),
                mock(EmailService.class), mock(SentNewsletterRepository.class),
                mock(StatsService.class), mock(NewsletterService.class),
                mock(RewardService.class), mock(GesperrteKartenAuffrischer.class));
        ReflectionTestUtils.setField(shopController, "baseUrl", "http://localhost:8080");

        shop = mock(Shop.class);
        when(shop.getId()).thenReturn("SHOP-1");
        when(shop.getTarif()).thenReturn(Tarif.KETTE);
        auth = new UsernamePasswordAuthenticationToken(
                new JwtAuthFilter.ShopPrincipal(shop), null, List.of());
    }

    private Card karte(boolean mitEinzelLink) {
        Card card = Card.create(shop, "Kaffee", "x", 10, "Gratis Kaffee");
        if (mitEinzelLink) card.neuerNfcToken();
        when(cardService.getByIdAndShop(card.getId(), shop)).thenReturn(card);
        return card;
    }

    // ── Abfrage ───────────────────────────────────────────────────────────

    @Test
    void abfrage_meldetVorhandenenEinzelLink() {
        Card card = karte(true);
        assertThat(tagController.einzelLink(card.getId(), auth).vorhanden()).isTrue();
        verify(cardService, never()).save(any());
    }

    @Test
    void abfrage_legtKeinenEinzelLinkAn() {
        Card card = karte(false);
        assertThat(tagController.einzelLink(card.getId(), auth).vorhanden()).isFalse();
        assertThat(card.getNfcToken()).isNull();
        verify(cardService, never()).save(any());
    }

    // ── Abschalten ────────────────────────────────────────────────────────

    @Test
    void abschalten_setztDenTokenAufNull_undSpeichert() {
        Card card = karte(true);
        var antwort = tagController.einzelLinkAbschalten(card.getId(), auth);
        assertThat(antwort.vorhanden()).isFalse();
        assertThat(card.getNfcToken()).isNull();
        verify(cardService).save(card);
    }

    @Test
    void abschalten_ohneEinzelLink_istNichtsZuTun() {
        Card card = karte(false);
        assertThat(tagController.einzelLinkAbschalten(card.getId(), auth).vorhanden()).isFalse();
        verify(cardService, never()).save(any());
    }

    @Test
    void abschalten_laesstDieFilialKartenInRuhe() {
        Card card = karte(true);
        tagController.einzelLinkAbschalten(card.getId(), auth);
        verifyNoInteractions(tags);
    }

    @Test
    void nachDemAbschalten_antwortetDerAlteLinkWieEinUnbekannter_derFilialLinkNicht() {
        Card card = karte(true);
        String alterToken = card.getNfcToken();
        NfcTag filialKarte = NfcTag.create("SHOP-1", card.getId(), null, "Theke 1");

        CardRepository cardRepo = mock(CardRepository.class);
        // Wie die Datenbank: gesucht wird immer gegen den aktuellen Stand der Karte.
        when(cardRepo.findByNfcToken(anyString())).thenAnswer(a ->
                a.getArgument(0).equals(card.getNfcToken()) ? Optional.of(card) : Optional.empty());
        when(cardRepo.findById(card.getId())).thenReturn(Optional.of(card));
        when(tags.findByToken(anyString())).thenAnswer(a ->
                a.getArgument(0).equals(filialKarte.getToken()) ? Optional.of(filialKarte) : Optional.empty());
        NfcController nfc = new NfcController(cardRepo, mock(CustomerService.class),
                mock(WalletNotifier.class), mock(ScanLogRepository.class),
                new AppProperties(10, "http://localhost:8080", null, null, null,
                        new AppProperties.Nfc(true, SECRET, 120)), mock(WalletKnopf.class));
        ReflectionTestUtils.setField(nfc, "nfcTags", tags);
        ReflectionTestUtils.setField(nfc, "orte", mock(ShopOrtRepository.class));

        // Vorher: der alte Link findet die Karte (antwortet anders als ein unbekannter).
        assertThat(tippen(nfc, alterToken)).isNotEqualTo(tippen(nfc, "gibt-es-nicht"));

        tagController.einzelLinkAbschalten(card.getId(), auth);

        ResponseEntity<String> unbekannt = tippen(nfc, "gibt-es-nicht");
        ResponseEntity<String> alt = tippen(nfc, alterToken);
        assertThat(alt.getStatusCode()).isEqualTo(unbekannt.getStatusCode());
        assertThat(alt.getBody()).isEqualTo(unbekannt.getBody());
        // Der Link der Filial-NFC-Karte findet die Karte weiterhin.
        assertThat(tippen(nfc, filialKarte.getToken())).isNotEqualTo(unbekannt);
    }

    private static ResponseEntity<String> tippen(NfcController nfc, String token) {
        return nfc.tippen(token, new MockHttpServletRequest(), new MockHttpServletResponse());
    }

    // ── Zugang ────────────────────────────────────────────────────────────

    @Test
    void ohneTarifKette_gibtEsWederAbfrageNochAbschalten() {
        when(shop.getTarif()).thenReturn(Tarif.STANDARD);
        Card card = karte(true);
        String token = card.getNfcToken();

        assertThatThrownBy(() -> tagController.einzelLink(card.getId(), auth))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Tarif Kette");
        assertThatThrownBy(() -> tagController.einzelLinkAbschalten(card.getId(), auth))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Tarif Kette");
        assertThat(card.getNfcToken()).isEqualTo(token);
        verify(cardService, never()).save(any());
    }

    @Test
    void fremdeKarte_wirdNichtAngefasst() {
        when(cardService.getByIdAndShop("FREMD", shop))
                .thenThrow(new IllegalArgumentException("Karte gehoert nicht zu diesem Shop"));
        assertThatThrownBy(() -> tagController.einzelLinkAbschalten("FREMD", auth))
                .isInstanceOf(IllegalArgumentException.class);
        verify(cardService, never()).save(any());
    }

    // ── Kein stiller neuer Einzel-Link bei Ketten ─────────────────────────

    @Test
    void getNfc_legtBeiKettenKeinenEinzelLinkAn() {
        Card card = karte(false);
        assertThatThrownBy(() -> shopController.nfcUrl(card.getId(), auth))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ShopController.NFC_KETTE);
        assertThat(card.getNfcToken()).isNull();
        verify(cardService, never()).save(any());
    }

    @Test
    void getNfc_zeigtBeiKettenEinenVorhandenenEinzelLink_ohneIhnZuTauschen() {
        Card card = karte(true);
        String token = card.getNfcToken();
        assertThat(shopController.nfcUrl(card.getId(), auth).token()).isEqualTo(token);
        verify(cardService, never()).save(any());
    }

    @Test
    void nfcNeu_gibtEsBeiKettenNicht() {
        Card card = karte(false);
        assertThatThrownBy(() -> shopController.nfcNeu(card.getId(), auth))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ShopController.NFC_KETTE);
        assertThat(card.getNfcToken()).isNull();
        verify(cardService, never()).save(any());
    }

    @Test
    void ohneKette_legtGetNfcWieBisherAn() {
        when(shop.getTarif()).thenReturn(Tarif.STANDARD);
        Card card = karte(false);
        var antwort = shopController.nfcUrl(card.getId(), auth);
        assertThat(antwort.token()).isNotNull().isEqualTo(card.getNfcToken());
        verify(cardService).save(card);
    }
}
