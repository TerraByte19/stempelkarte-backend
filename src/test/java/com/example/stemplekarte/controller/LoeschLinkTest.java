package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.*;
import com.example.stemplekarte.repository.*;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.EmailService;
import com.example.stemplekarte.wallet.GoogleWalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.NoSuchElementException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Loesch-Link in Kunden-Mails (Inhaber 10.12.2026): gilt nur fuer den Laden,
 * aus dessen Mail er kommt. Alles bei allen Laeden nur ueber den zweiten
 * Knopf. Vorher loeschte schon das Oeffnen des Links das ganze Konto.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:loeschlinktest;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class LoeschLinkTest {

    @Autowired private MockMvc mvc;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;
    @Autowired private CustomerCardRepository customerCards;
    @Autowired private ScanLogRepository scans;
    @Autowired private CustomerService dienst;
    @MockitoBean private EmailService mail;
    @MockitoBean private GoogleWalletService google;

    private Shop cafe, friseur;
    private Card cafeStempel, cafeZweite, friseurKarte;
    private Customer kunde;

    @BeforeEach
    void anlegen() {
        cafe = laden("Café <Nord>");
        friseur = laden("Friseur Süd");
        cafeStempel = karte(cafe);
        cafeZweite = karte(cafe);
        friseurKarte = karte(friseur);
        kunde = customers.save(Customer.create("Ana", UUID.randomUUID() + "@test.invalid"));
    }

    private Shop laden(String name) {
        return shops.save(Shop.create(UUID.randomUUID() + "@test.invalid", "hash", name, 3));
    }

    private Card karte(Shop shop) {
        return cards.save(Card.create(shop, "Karte", "x", 10, "Kaffee"));
    }

    private String hat(Card card) {
        return customerCards.save(CustomerCard.create(kunde, card)).getId();
    }

    private String token() {
        kunde.startDeletion();
        kunde = customers.save(kunde);
        return kunde.getDeleteToken();
    }

    private String html(MockHttpServletRequestBuilder anfrage) throws Exception {
        var antwort = mvc.perform(anfrage).andReturn().getResponse();
        assertThat(antwort.getStatus()).isEqualTo(200);
        return antwort.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static MockHttpServletRequestBuilder knopf(String token, String umfang, String shopId) {
        var p = post("/mail/delete-confirm").param("token", token);
        if (umfang != null) p.param("umfang", umfang);
        if (shopId != null) p.param("s", shopId);
        return p;
    }

    // ── Schritt 1: Sicherheits-Mail ──────────────────────────────────────

    @Test
    void anfrageMitLaden_mailKenntDenLaden_nichtsGeloescht() throws Exception {
        hat(cafeStempel);
        html(get("/mail/delete-request").param("c", kunde.getId()).param("s", cafe.getId()));
        verify(mail).sendDeletionMail(any(), eq(cafe.getId()));
        assertThat(customers.existsById(kunde.getId())).isTrue();
    }

    @Test
    void alterLinkOhneLaden_undFremderLaden_mailOhneLaden() throws Exception {
        hat(cafeStempel);
        String ohne = html(get("/mail/delete-request").param("c", kunde.getId()));
        verify(mail).sendDeletionMail(any(), isNull());
        String fremd = html(get("/mail/delete-request").param("c", kunde.getId()).param("s", friseur.getId()));
        verify(mail, org.mockito.Mockito.times(2)).sendDeletionMail(any(), isNull());
        // Verraet weder, ob es das Konto gibt, noch bei welchen Laeden.
        String unbekannt = html(get("/mail/delete-request").param("c", "CUST-GIBTSNICHT"));
        assertThat(ohne).isEqualTo(fremd).isEqualTo(unbekannt);
    }

    // ── Schritt 2: Auswahl ───────────────────────────────────────────────

    @Test
    void oeffnenLoeschtNichts_zweiKnoepfe_genauBeschriftet() throws Exception {
        hat(cafeStempel);
        hat(friseurKarte);
        String seite = html(get("/mail/delete-confirm").param("token", token()).param("s", cafe.getId()));
        assertThat(seite)
                .contains("Bei <bdi>Café &lt;Nord&gt;</bdi> löschen")
                .contains("Deine Karten bei anderen Läden bleiben.")
                .contains("Bei allen Läden löschen")
                .contains("(<bdi>Café &lt;Nord&gt;</bdi>, <bdi>Friseur Süd</bdi>)")
                .doesNotContain("Bei <bdi>Friseur Süd</bdi> löschen")
                .doesNotContain("Filialen");
        assertThat(customerCards.findByCustomer(kunde)).hasSize(2);
    }

    @Test
    void alterLink_zeigtJedenLadenEinzeln_loeschtNichts() throws Exception {
        hat(cafeStempel);
        hat(cafeZweite);
        hat(friseurKarte);
        String seite = html(get("/mail/delete-confirm").param("token", token()));
        assertThat(seite)
                .containsOnlyOnce("Bei <bdi>Café &lt;Nord&gt;</bdi> löschen")
                .containsOnlyOnce("Bei <bdi>Friseur Süd</bdi> löschen")
                .containsOnlyOnce("Bei allen Läden löschen");
        assertThat(customerCards.findByCustomer(kunde)).hasSize(3);
    }

    @Test
    void nurEinLaden_sagtDassAuchDiePersonGeloeschtWird() throws Exception {
        hat(cafeStempel);
        assertThat(html(get("/mail/delete-confirm").param("token", token()).param("s", cafe.getId())))
                .contains("Du hast sonst keine Karten.")
                .doesNotContain("Bei allen Läden löschen");
    }

    @Test
    void kette_nenntAlleFilialen() throws Exception {
        cafe.setTarif(Tarif.KETTE);
        shops.save(cafe);
        hat(cafeStempel);
        assertThat(html(get("/mail/delete-confirm").param("token", token()).param("s", cafe.getId())))
                .contains("Das gilt für alle Filialen.");
    }

    @Test
    void kundeOhneKarte_kannSeineDatenLoeschen() throws Exception {
        String token = token();
        assertThat(html(get("/mail/delete-confirm").param("token", token))).contains("Meine Daten löschen");
        html(knopf(token, "alle", null));
        assertThat(customers.existsById(kunde.getId())).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "ar", "tr"})
    void inAllenSprachen_mitBeidenKnoepfen(String sprache) throws Exception {
        kunde.setLanguage(sprache);
        hat(cafeStempel);
        hat(friseurKarte);
        String token = token();
        String seite = html(get("/mail/delete-confirm").param("token", token).param("s", cafe.getId()));
        assertThat(seite.split("<form ")).hasSize(3);
        assertThat(seite).doesNotContain("{0}").doesNotContain("page.");
        assertThat(html(knopf(token, "laden", cafe.getId()))).contains("Café").doesNotContain("{0}");
    }

    // ── Schritt 3: loeschen ──────────────────────────────────────────────

    @Test
    void laden_loeschtAlleKartenDort_andereBleiben() throws Exception {
        hat(cafeStempel);
        // Auch eine abgeschaltete Karte gehoert dazu.
        cafeZweite.setActive(false);
        cards.save(cafeZweite);
        hat(cafeZweite);
        String bleibt = hat(friseurKarte);

        String seite = html(knopf(token(), "laden", cafe.getId()));

        assertThat(seite).contains("Deine Karten bei <bdi>Café &lt;Nord&gt;</bdi> sind gelöscht.")
                .contains("bei anderen Läden sind noch da");
        assertThat(customerCards.findByCustomer(kunde)).extracting(CustomerCard::getId).containsExactly(bleibt);
        assertThat(customers.existsById(kunde.getId())).isTrue();
    }

    @Test
    void laden_besucheFuehrenNichtMehrZurPerson_nurBeiDiesemLaden() throws Exception {
        hat(cafeStempel);
        hat(friseurKarte);
        String imCafe = scans.save(ScanLog.create(cafe.getId(), cafeStempel.getId(), kunde.getId(), 1, 0)).getId();
        String beimFriseur = scans.save(ScanLog.create(friseur.getId(), friseurKarte.getId(), kunde.getId(), 1, 0)).getId();

        html(knopf(token(), "laden", cafe.getId()));

        assertThat(scans.findById(imCafe).orElseThrow().getCustomerId()).startsWith("GELOESCHT-");
        assertThat(scans.findById(beimFriseur).orElseThrow().getCustomerId()).isEqualTo(kunde.getId());
    }

    @Test
    void letzterLaden_loeschtAuchDiePerson() throws Exception {
        hat(cafeStempel);
        hat(cafeZweite);
        assertThat(html(knopf(token(), "laden", cafe.getId()))).contains("dein Name und deine E-Mail-Adresse wurden gelöscht");
        assertThat(customers.existsById(kunde.getId())).isFalse();
    }

    @Test
    void alle_loeschtAlles_linkDanachUngueltig() throws Exception {
        hat(cafeStempel);
        hat(friseurKarte);
        String token = token();
        html(knopf(token, "alle", null));
        assertThat(customers.existsById(kunde.getId())).isFalse();
        assertThat(customerCards.findByCustomer_Id(kunde.getId())).isEmpty();
        assertThat(html(get("/mail/delete-confirm").param("token", token))).contains("Link ungültig");
    }

    /** Unklare oder fremde Angaben loeschen nichts, sie zeigen wieder die Auswahl. */
    @Test
    void unklareAuswahl_loeschtNichts() throws Exception {
        hat(cafeStempel);
        String token = token();
        for (var anfrage : new MockHttpServletRequestBuilder[]{
                knopf(token, null, null), knopf(token, "laden", null), knopf(token, "laden", friseur.getId()),
                knopf(token, "quatsch", cafe.getId())}) {
            assertThat(html(anfrage)).contains("Was sollen wir löschen?");
        }
        assertThat(customerCards.findByCustomer(kunde)).hasSize(1);
        assertThat(html(knopf("falsch", "alle", null))).contains("Link ungültig");
    }

    // ── Geloeschte Karte kommt nicht von selbst wieder ───────────────────

    @Test
    void alterKartenlink_legtGeloeschteKarteNichtNeuAn_anmeldenSchon() throws Exception {
        hat(cafeStempel);
        hat(friseurKarte);
        html(knopf(token(), "laden", cafe.getId()));

        assertThatThrownBy(() -> dienst.getOrCreateCustomerCard(kunde.getId(), cafeStempel.getId()))
                .isInstanceOf(NoSuchElementException.class);
        mvc.perform(get("/karte/" + kunde.getId() + "/" + cafeStempel.getId()));
        mvc.perform(get("/api/customer/" + kunde.getId() + "/card/" + cafeStempel.getId()));
        assertThat(customerCards.findByCustomer(kunde)).hasSize(1);

        dienst.registerForCard("Ana", kunde.getEmail(), cafeStempel.getId(), false);
        assertThat(customerCards.findByCustomer(kunde)).hasSize(2);
    }

    /** Zweite Karte im selben Laden und der allererste Aufruf gehen wie bisher. */
    @Test
    void fehlendeKarteBeimSelbenLaden_wirdWeiterAngelegt() {
        dienst.getOrCreateCustomerCard(kunde.getId(), cafeStempel.getId());
        dienst.getOrCreateCustomerCard(kunde.getId(), cafeZweite.getId());
        assertThat(customerCards.findByCustomer(kunde)).hasSize(2);
    }

    /**
     * Abmelden im selben Controller: lief bisher ohne Laden-Daten in einen
     * Serverfehler, weil die Karten des Kunden ohne ihren Laden geladen wurden.
     */
    @Test
    void newsletterAbmelden_giltFuerAlleKartenDiesesLadens() throws Exception {
        for (Card card : new Card[]{cafeStempel, cafeZweite, friseurKarte}) {
            CustomerCard cc = CustomerCard.create(kunde, card);
            cc.giveMarketingConsent();
            customerCards.save(cc);
        }
        CustomerCard eine = customerCards.findByCustomer_Id(kunde.getId()).stream()
                .filter(k -> k.getCard().getId().equals(cafeStempel.getId())).findFirst().orElseThrow();
        assertThat(html(get("/mail/unsubscribe").param("cc", eine.getId()).param("t", eine.getAuthToken())))
                .contains("keine Angebote mehr");
        assertThat(customerCards.findByCustomer_Id(kunde.getId()))
                .filteredOn(CustomerCard::isMarketingConsent)
                .extracting(k -> k.getCard().getId()).containsExactly(friseurKarte.getId());
    }
}
