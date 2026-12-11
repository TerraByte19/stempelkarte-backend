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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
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

    // ── Schritt 0: Seite mit Knopf ───────────────────────────────────────

    /** Mail-Programme oeffnen Links vorab (GET, HEAD): keine Mail, und der Link davor gilt weiter. */
    @Test
    void oeffnen_zeigtNurEinenKnopf_keineMail_vorherigerLinkGiltWeiter() throws Exception {
        hat(cafeStempel);
        String token = token();
        String seite = html(get("/mail/delete-request").param("c", kunde.getId()).param("s", cafe.getId()));
        html(head("/mail/delete-request").param("c", kunde.getId()).param("s", cafe.getId()));

        assertThat(seite).contains("<form method=\"post\" action=\"/mail/delete-request\"")
                .contains("name=\"c\" value=\"" + kunde.getId() + "\"")
                .contains("name=\"s\" value=\"" + cafe.getId() + "\"")
                .contains("E-Mail anfordern").contains("Vorher wird nichts gelöscht.");
        verifyNoInteractions(mail);
        assertThat(customers.findById(kunde.getId()).orElseThrow().getDeleteToken()).isEqualTo(token);
    }

    @Test
    void oeffnen_verraetNichtObEsDasKontoGibt_undBautKeinHtmlAusDerAdresse() throws Exception {
        String echt = html(get("/mail/delete-request").param("c", kunde.getId()));
        String unbekannt = html(get("/mail/delete-request").param("c", "CUST-GIBTSNICHT"));
        assertThat(echt.replace(kunde.getId(), "X")).isEqualTo(unbekannt.replace("CUST-GIBTSNICHT", "X"));
        assertThat(html(get("/mail/delete-request").param("c", "\"><script>").param("s", "\"><script>")))
                .doesNotContain("<script>");
    }

    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "ar", "tr"})
    void oeffnen_inDerSpracheDesKunden(String sprache) throws Exception {
        kunde.setLanguage(sprache);
        customers.save(kunde);
        assertThat(html(get("/mail/delete-request").param("c", kunde.getId())))
                .contains("lang=\"" + sprache + "\"")
                .contains(com.example.stemplekarte.i18n.Texts.t(sprache, "page.delete_request_title"))
                .contains(com.example.stemplekarte.i18n.Texts.t(sprache, "page.delete_request_text"))
                .contains(com.example.stemplekarte.i18n.Texts.t(sprache, "page.delete_request_button"))
                .doesNotContain("page.delete").doesNotContain("—");
    }

    // ── Schritt 1: Sicherheits-Mail ──────────────────────────────────────

    @Test
    void anfrageMitLaden_mailKenntDenLaden_nichtsGeloescht() throws Exception {
        hat(cafeStempel);
        html(post("/mail/delete-request").param("c", kunde.getId()).param("s", cafe.getId()));
        verify(mail).sendDeletionMail(any(), eq(cafe.getId()));
        assertThat(customers.findById(kunde.getId()).orElseThrow().getDeleteTokenShopId()).isEqualTo(cafe.getId());
    }

    @Test
    void alterLinkOhneLaden_undFremderLaden_mailOhneLaden() throws Exception {
        hat(cafeStempel);
        String ohne = html(post("/mail/delete-request").param("c", kunde.getId()));
        verify(mail).sendDeletionMail(any(), isNull());
        String fremd = html(post("/mail/delete-request").param("c", kunde.getId()).param("s", friseur.getId()));
        verify(mail, org.mockito.Mockito.times(2)).sendDeletionMail(any(), isNull());
        assertThat(customers.findById(kunde.getId()).orElseThrow().getDeleteTokenShopId()).isNull();
        // Verraet weder, ob es das Konto gibt, noch bei welchen Laeden.
        String unbekannt = html(post("/mail/delete-request").param("c", "CUST-GIBTSNICHT"));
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
        assertThat(html(get("/mail/delete-confirm").param("token", token))).contains("Link nicht mehr gültig");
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
        assertThat(html(knopf("falsch", "alle", null))).contains("Link nicht mehr gültig");
    }

    // ── Link gilt einzeln nur fuer seinen Laden ──────────────────────────

    private String tokenFuer(Shop laden) {
        kunde.startDeletion(laden.getId());
        kunde = customers.save(kunde);
        return kunde.getDeleteToken();
    }

    /** Link aus der Mail des Cafes, im Formular oder in der Adresse steht der Friseur: dort wird nichts geloescht. */
    @Test
    void linkFuerEinenLaden_loeschtNichtBeimAnderen() throws Exception {
        hat(cafeStempel);
        hat(friseurKarte);
        String token = tokenFuer(cafe);

        assertThat(html(knopf(token, "laden", friseur.getId())))
                .contains("Was sollen wir löschen?")
                .contains("Bei <bdi>Café &lt;Nord&gt;</bdi> löschen")
                .doesNotContain("Bei <bdi>Friseur Süd</bdi> löschen");
        assertThat(dienst.loeschLinkEinloesen(token, friseur.getId()))
                .contains(CustomerService.LadenLoeschErgebnis.NICHTS);
        assertThat(html(get("/mail/delete-confirm").param("token", token).param("s", friseur.getId())))
                .contains("Bei <bdi>Café &lt;Nord&gt;</bdi> löschen")
                .doesNotContain("Bei <bdi>Friseur Süd</bdi> löschen");
        assertThat(customerCards.findByCustomer(kunde)).hasSize(2);

        // Der Link selbst gilt weiter, fuer seinen Laden.
        assertThat(html(knopf(token, "laden", cafe.getId()))).contains("sind gelöscht.");
        assertThat(customerCards.findByCustomer(kunde)).extracting(k -> k.getCard().getId())
                .containsExactly(friseurKarte.getId());
    }

    @Test
    void linkFuerEinenLaden_alleGehtWeiter() throws Exception {
        hat(cafeStempel);
        hat(friseurKarte);
        html(knopf(tokenFuer(cafe), "alle", null));
        assertThat(customers.existsById(kunde.getId())).isFalse();
    }

    /** Die Karte beim Laden des Links ist inzwischen weg: die anderen Laeden gibt es nicht einzeln, nur "alle". */
    @Test
    void linkFuerEinenLaden_dortKeineKarteMehr_nurAlle() throws Exception {
        hat(friseurKarte);
        String token = tokenFuer(cafe);
        String seite = html(get("/mail/delete-confirm").param("token", token));
        assertThat(seite).contains("Bei allen Läden löschen").doesNotContain("Bei <bdi>Friseur Süd</bdi> löschen");
        assertThat(seite.split("<form ")).hasSize(2);
        html(knopf(token, "laden", friseur.getId()));
        assertThat(customerCards.findByCustomer(kunde)).hasSize(1);
    }

    // ── Link gilt einmal und 7 Tage ──────────────────────────────────────

    private void angelegtAm(java.time.Instant am) {
        kunde = customers.findById(kunde.getId()).orElseThrow();
        org.springframework.test.util.ReflectionTestUtils.setField(kunde, "deleteTokenAm", am);
        kunde = customers.save(kunde);
    }

    private static java.time.Instant vor(long tage, long minuten) {
        return java.time.Instant.now().minus(java.time.Duration.ofDays(tage)).minus(java.time.Duration.ofMinutes(minuten));
    }

    /** Doppeltipp, Neuladen oder die alte Mail Wochen spaeter: nichts Zweites wird geloescht. */
    @Test
    void zweimalBenutzt_zweitesMalLoeschtNichts_auchNichtNeueKarten() throws Exception {
        hat(cafeStempel);
        hat(friseurKarte);
        String token = token();
        html(knopf(token, "laden", cafe.getId()));
        Customer danach = customers.findById(kunde.getId()).orElseThrow();
        assertThat(danach.getDeleteToken()).isNull();

        hat(cafeStempel);   // kommt erst danach wieder dazu
        for (var anfrage : new MockHttpServletRequestBuilder[]{
                knopf(token, "laden", cafe.getId()), knopf(token, "laden", friseur.getId()), knopf(token, "alle", null),
                get("/mail/delete-confirm").param("token", token)}) {
            assertThat(html(anfrage)).contains("Link nicht mehr gültig")
                    .contains("Hast du gerade auf Löschen gedrückt, ist das erledigt.")
                    .contains("„Ich möchte meine Karte und meine Daten löschen“")
                    .doesNotContain("<form");
        }
        assertThat(customerCards.findByCustomer(kunde)).hasSize(2);
    }

    @Test
    void gleichzeitigerDoppeltipp_nurEinerLoescht_keinFehler() throws Exception {
        hat(cafeStempel);
        hat(friseurKarte);
        String token = token();
        var start = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<String> tipp = () -> {
                start.await();
                return html(knopf(token, "laden", cafe.getId()));
            };
            var a = pool.submit(tipp);
            var b = pool.submit(tipp);
            start.countDown();
            assertThat(java.util.List.of(a.get(), b.get()))
                    .filteredOn(s -> s.contains("sind gelöscht.")).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(customerCards.findByCustomer(kunde)).hasSize(1);
    }

    @Test
    void abgelaufen_zeigtUndLoeschtNichts_kurzVorherGiltErNoch() throws Exception {
        hat(cafeStempel);
        String token = token();
        angelegtAm(vor(7, 1));
        for (var anfrage : new MockHttpServletRequestBuilder[]{
                get("/mail/delete-confirm").param("token", token), knopf(token, "alle", null),
                knopf(token, "laden", cafe.getId())}) {
            assertThat(html(anfrage)).contains("Link abgelaufen").contains("Es wurde nichts gelöscht.")
                    .contains("Einen neuen Link bekommst du jederzeit").doesNotContain("<form");
        }
        assertThat(dienst.loeschLinkEinloesen(token, null)).isEmpty();
        assertThat(customerCards.findByCustomer(kunde)).hasSize(1);

        angelegtAm(vor(6, 23 * 60));
        html(knopf(token, "alle", null));
        assertThat(customers.existsById(kunde.getId())).isFalse();
    }

    /** Schon verschickte Links haben keinen Zeitpunkt: gueltig, bis sie einmal benutzt sind. */
    @Test
    void alterLinkOhneZeitpunkt_giltEinmal() throws Exception {
        hat(cafeStempel);
        hat(friseurKarte);
        String token = token();
        angelegtAm(null);
        assertThat(html(get("/mail/delete-confirm").param("token", token))).contains("Was sollen wir löschen?");
        assertThat(html(knopf(token, "laden", cafe.getId()))).contains("sind gelöscht.");
        assertThat(html(knopf(token, "alle", null))).contains("Link nicht mehr gültig");
        assertThat(customers.existsById(kunde.getId())).isTrue();
    }

    @Test
    void nichtsGeloescht_linkBleibtGueltig() throws Exception {
        hat(cafeStempel);
        String token = token();
        assertThat(dienst.loeschLinkEinloesen(token, friseur.getId()))
                .contains(CustomerService.LadenLoeschErgebnis.NICHTS);
        html(knopf(token, "laden", friseur.getId()));
        html(get("/mail/delete-confirm").param("token", token));
        assertThat(html(knopf(token, "laden", cafe.getId()))).contains("wurden gelöscht");
    }

    /** Nach dem Loeschen ist der Kunde nicht mehr zu finden, seine Sprache steht im Link und im Knopf. */
    @ParameterizedTest
    @ValueSource(strings = {"de", "en", "ar", "tr"})
    void benutzterLink_inDerSpracheDesKunden(String sprache) throws Exception {
        kunde.setLanguage(sprache);
        hat(cafeStempel);
        String token = token();
        assertThat(html(get("/mail/delete-confirm").param("token", token)))
                .contains("name=\"l\" value=\"" + sprache + "\"");
        html(knopf(token, "alle", null));
        assertThat(html(knopf(token, "alle", null).param("l", sprache)))
                .contains("lang=\"" + sprache + "\"")
                .contains(com.example.stemplekarte.i18n.Texts.t(sprache, "page.delete_invalid_text"))
                .contains(com.example.stemplekarte.i18n.Texts.t(sprache, "mail.footer_delete"))
                .doesNotContain("{0}");
        assertThat(html(get("/mail/delete-confirm").param("token", "x").param("l", "<script>"))).contains("lang=\"de\"");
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
