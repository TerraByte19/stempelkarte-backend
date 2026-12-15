package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopPayment;
import com.example.stemplekarte.repository.ShopPaymentRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Zahlung per SEPA-Lastschrift: Bezahlseite, Meldungen von Stripe, Sperre.
 * Stripe selbst ist eine Attrappe - es geht kein Aufruf ins Netz.
 *
 * Eigene Datenbank im Speicher - die Dev-Datei ./data bleibt unberuehrt.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:zahlungtest;DB_CLOSE_DELAY=-1",
        "stempelkarte.stripe.webhook-secret=" + ZahlungTest.GEHEIM,
        "stempelkarte.stripe.betreiber-mail=betreiber@test.invalid",
        "FRONTEND_URL=https://app.test.invalid, https://zwei.test.invalid",
        // Vorschau-Build, den CORS durchlaesst (CORS_VORSCHAU), der aber keine Rueckkehr-Adresse ist.
        "stempelkarte.cors.vorschau=https://vorschau.vercel.app"
})
@AutoConfigureMockMvc
class ZahlungTest {

    static final String GEHEIM = "whsec_nur_fuer_diesen_test";
    // 01.12.2026, 11:00 Uhr Berlin
    static final Instant JETZT = Instant.parse("2026-12-01T10:00:00Z");

    /** Stripe als Attrappe: merkt sich jeden Aufruf, antwortet aus einer Tabelle. */
    static class Attrappe implements StripeApi {
        record Aufruf(String methode, String pfad, Map<String, String> felder) {}

        final ObjectMapper json = new ObjectMapper();
        final List<Aufruf> aufrufe = new ArrayList<>();
        final Map<String, JsonNode> antworten = new HashMap<>();
        boolean live = true;
        int kunden = 0;
        /** POST an diese Pfade lehnt die Attrappe ab, wie Stripe mit einem Fehler. */
        final java.util.Set<String> ablehnen = new java.util.HashSet<>();
        /** Fehler, mit dem abgelehnt wird; null = 400 parameter_invalid. */
        StripeFehler ablehnenMit = null;
        /** Laeuft bei jedem POST, bevor geantwortet wird (etwas aendert sich nebenher). */
        Runnable beimPost = null;
        /** GET an diese Pfade schlaegt mit dem hinterlegten Fehler fehl. */
        final Map<String, StripeFehler> fehlerBeimGet = new HashMap<>();

        @Override public boolean bereit() { return true; }
        @Override public boolean live() { return live; }

        @Override
        public JsonNode get(String pfad) {
            aufrufe.add(new Aufruf("GET", pfad, Map.of()));
            if (fehlerBeimGet.containsKey(pfad)) throw fehlerBeimGet.get(pfad);
            JsonNode a = antworten.get(pfad);
            // Liste offener Bezahlseiten: ohne Eintrag keine offen (wie bei Stripe).
            if (a == null && pfad.startsWith("/v1/checkout/sessions?")) return node("{\"data\":[]}");
            if (a == null) throw new StripeFehler(404, "resource_missing", "gibt es nicht: " + pfad);
            return a;
        }

        @Override
        public JsonNode post(String pfad, Map<String, String> felder) {
            aufrufe.add(new Aufruf("POST", pfad, new java.util.LinkedHashMap<>(felder)));
            if (beimPost != null) beimPost.run();
            if (ablehnen.contains(pfad)) {
                throw ablehnenMit != null ? ablehnenMit : new StripeFehler(400, "parameter_invalid", "abgelehnt: " + pfad);
            }
            return switch (pfad) {
                case "/v1/customers" -> node("{\"id\":\"cus_" + (++kunden) + "\"}");
                case "/v1/checkout/sessions" -> node("{\"url\":\"https://checkout.stripe.test/sitzung\"}");
                case "/v1/billing_portal/sessions" -> node("{\"url\":\"https://portal.stripe.test/sitzung\"}");
                case "/v1/invoiceitems" -> node("{\"id\":\"ii_" + (++posten) + "\"}");
                case "/v1/tax_rates" -> node("{\"id\":\"txr_ohne_ust\"}");
                default -> node("{\"id\":\"" + felder.getOrDefault("id", "x") + "\"}");
            };
        }

        /** Gesetzt: jedes DELETE scheitert damit (Kuendigung abgelehnt). */
        StripeFehler deleteFehler = null;
        /** Idempotency-Keys, wie Stripe sie bekam; gleicher Schluessel = gleiche Antwort, nichts Neues. */
        final List<String> schluessel = new ArrayList<>();
        final Map<String, JsonNode> schonAusgefuehrt = new HashMap<>();
        int posten = 0;

        @Override
        public JsonNode post(String pfad, Map<String, String> felder, String idempotenz) {
            schluessel.add(idempotenz);
            if (idempotenz != null && schonAusgefuehrt.containsKey(idempotenz)) return schonAusgefuehrt.get(idempotenz);
            JsonNode a = post(pfad, felder);
            if (idempotenz != null) schonAusgefuehrt.put(idempotenz, a);
            return a;
        }

        @Override
        public JsonNode delete(String pfad) {
            aufrufe.add(new Aufruf("DELETE", pfad, Map.of()));
            if (deleteFehler != null) throw deleteFehler;
            return node("{\"deleted\":true}");
        }

        JsonNode node(String text) {
            try {
                return json.readTree(text);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        Aufruf letzter(String methode, String pfad) {
            for (int i = aufrufe.size() - 1; i >= 0; i--) {
                Aufruf a = aufrufe.get(i);
                if (a.methode().equals(methode) && a.pfad().equals(pfad)) return a;
            }
            return null;
        }
    }

    @TestConfiguration
    static class Konfig {
        @Bean
        @Primary
        Attrappe stripeAttrappe() { return new Attrappe(); }
    }

    @Autowired private ZahlungService zahlung;
    @Autowired private Attrappe stripe;
    @Autowired private ShopRepository shops;
    @Autowired private ShopPaymentRepository payments;
    @Autowired private AboService abo;
    @Autowired private ZahlungBuchung buchung;
    @Autowired private MockMvc mockMvc;
    @Autowired private com.example.stemplekarte.security.JwtService jwt;
    @MockitoBean private EmailService mail;
    @Autowired private BetreiberHinweisService hinweise;
    @Autowired private ZahlungsmittelAbgleich zahlungsmittel;
    @Autowired private com.example.stemplekarte.repository.BetreiberHinweisRepository hinweisListe;
    @Autowired private com.example.stemplekarte.repository.StripeGebuehrRepository gebuehren;

    private int zaehler = 0;

    @BeforeEach
    void vorher() {
        stripe.aufrufe.clear();
        stripe.antworten.clear();
        stripe.ablehnen.clear();
        stripe.ablehnenMit = null;
        stripe.beimPost = null;
        stripe.fehlerBeimGet.clear();
        stripe.schluessel.clear();
        stripe.schonAusgefuehrt.clear();
        stripe.live = true;
        // Unsere zwei Produkte gibt es bei Stripe schon.
        stripe.antworten.put("/v1/products/stampit_abo", stripe.node("{\"id\":\"stampit_abo\"}"));
        stripe.antworten.put("/v1/products/stampit_filiale", stripe.node("{\"id\":\"stampit_filiale\"}"));
        zahlung.setNachher(Runnable::run);
        clearInvocations(mail);
    }

    // ── Helfer ──────────────────────────────────────────────────────────

    private Shop laden() {
        return shops.save(Shop.create("zahl-" + UUID.randomUUID() + "@test.invalid", "hash", "Café Test", 3));
    }

    private Shop frisch(Shop s) {
        return shops.findById(s.getId()).orElseThrow();
    }

    /** Steht der Betreiber-Hinweis zu diesem Laden im Admin-Panel? */
    private boolean gespeichert(Shop s, String art) {
        return hinweisListe.findAll().stream().anyMatch(h -> s.getId().equals(h.getShopId())
                && art.equals(h.getArt()) && "Café Test".equals(h.getShopName()) && !h.isGelesen());
    }

    private String nr(String vor) {
        return vor + "_" + (++zaehler) + "_" + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * Abos der Attrappe speichern die IBAN einer Nachzahlung schon als Standard
     * (so legt Stampit sie inzwischen an). Ohne diese Einstellung: Abschnitt "IBAN der Nachzahlung".
     */
    static final String SPEICHERN = "\"payment_settings\":{\"save_default_payment_method\":\"on_subscription\"}";

    /** Legt das Abo bei der Attrappe ab und gibt seine Kennung zurueck. */
    private String abo(String aboId, String kunde, Shop shop, String status, String zahlweise, Instant periodeBis) {
        stripe.antworten.put("/v1/subscriptions/" + aboId, stripe.node("{"
                + "\"id\":\"" + aboId + "\",\"customer\":\"" + kunde + "\",\"status\":\"" + status + "\","
                + "\"metadata\":{\"shopId\":\"" + shop.getId() + "\",\"zahlweise\":\"" + zahlweise + "\"},"
                + "\"current_period_end\":" + periodeBis.getEpochSecond() + ","
                + "\"cancel_at_period_end\":false,\"items\":{\"data\":[]}," + SPEICHERN + "}"));
        return aboId;
    }

    private void rechnung(String rechnungId, String aboId, long cent, Instant bis) {
        stripe.antworten.put("/v1/invoices/" + rechnungId, stripe.node("{"
                + "\"id\":\"" + rechnungId + "\",\"subscription\":\"" + aboId + "\",\"amount_paid\":" + cent + ","
                + "\"lines\":{\"data\":[{\"period\":{\"start\":1,\"end\":" + bis.getEpochSecond() + "}}]}}"));
    }

    private void melde(String typ, String objekt) {
        melde(typ, objekt, JETZT);
    }

    private void melde(String typ, String objekt, Instant jetzt) {
        melde(nr("evt"), typ, objekt, jetzt);
    }

    /** Meldung zu einem Abo: wie bei Stripe mit dem ganzen Objekt (Kunde, Metadaten). */
    private void meldeAbo(String typ, String aboId) {
        meldeAbo(nr("evt"), typ, aboId, JETZT);
    }

    private void meldeAbo(String ereignisId, String typ, String aboId, Instant jetzt) {
        melde(ereignisId, typ, stripe.antworten.get("/v1/subscriptions/" + aboId).toString(), jetzt);
    }

    private void meldeRechnung(String typ, String rechnungId, Instant jetzt) {
        melde(nr("evt"), typ, stripe.antworten.get("/v1/invoices/" + rechnungId).toString(), jetzt);
    }

    private void melde(String ereignisId, String typ, String objekt, Instant jetzt) {
        byte[] text = ("{\"id\":\"" + ereignisId + "\",\"type\":\"" + typ + "\",\"data\":{\"object\":" + objekt + "}}")
                .getBytes(StandardCharsets.UTF_8);
        zahlung.ereignis(text, StripeSignatur.kopf(text, GEHEIM, jetzt.getEpochSecond()), jetzt);
    }

    /** Laden mit eingerichteter Zahlung (Abo laeuft, Status wie angegeben). */
    private Shop eingerichtet(String aboId, String kunde, String status) {
        Shop s = laden();
        s.setStripeCustomerId(kunde);
        shops.save(s);
        abo(aboId, kunde, s, status, "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.created", aboId);
        clearInvocations(mail);
        return frisch(s);
    }

    // ── Bezahlseite ─────────────────────────────────────────────────────

    @Test
    void checkout_legtKundeUndBezahlseiteAn_abbuchungErstNachDemTestmonat() {
        Shop s = laden();
        Instant testende = JETZT.plus(Duration.ofDays(10));
        s.setTestBis(testende);
        shops.save(s);

        String url = zahlung.checkout(s, Preis.Zahlweise.MONAT, JETZT);

        assertThat(url).isEqualTo("https://checkout.stripe.test/sitzung");
        var kunde = stripe.letzter("POST", "/v1/customers");
        assertThat(kunde.felder()).containsEntry("email", s.getEmail()).containsEntry("metadata[shopId]", s.getId());
        assertThat(frisch(s).getStripeCustomerId()).isEqualTo("cus_" + stripe.kunden);

        Map<String, String> f = stripe.letzter("POST", "/v1/checkout/sessions").felder();
        assertThat(f).containsEntry("mode", "subscription")
                .containsEntry("customer", frisch(s).getStripeCustomerId())
                .containsEntry("payment_method_types[0]", "sepa_debit")
                .containsEntry("client_reference_id", s.getId())
                .containsEntry("line_items[0][price_data][product]", "stampit_abo")
                .containsEntry("line_items[0][price_data][currency]", "eur")
                .containsEntry("line_items[0][price_data][unit_amount]", "4900")
                .containsEntry("line_items[0][price_data][recurring][interval]", "month")
                .containsEntry("line_items[0][price_data][recurring][interval_count]", "1")
                .containsEntry("line_items[0][quantity]", "1")
                .containsEntry("subscription_data[metadata][shopId]", s.getId())
                .containsEntry("subscription_data[metadata][zahlweise]", "MONAT")
                .containsEntry("subscription_data[trial_end]", Long.toString(testende.getEpochSecond()))
                // Promo-Codes aus dem Stripe-Dashboard kann der Laden auf der Bezahlseite eingeben.
                .containsEntry("allow_promotion_codes", "true")
                // Eigene Rueckkehr-Seite ohne Login-Pflicht (iPhone: Stripe oeffnet ausserhalb der PWA).
                .containsEntry("success_url", "https://app.test.invalid/zahlung/fertig?ergebnis=ok")
                .containsEntry("cancel_url", "https://app.test.invalid/zahlung/fertig?ergebnis=abbruch");
        assertThat(f).doesNotContainKey("line_items[1][quantity]");
        // Ohne STRIPE_TAX_RATE steht keine Mehrwertsteuer auf der Rechnung.
        assertThat(f).doesNotContainKey("subscription_data[default_tax_rates][0]");
    }

    @Test
    void checkout_jaehrlichMitEinerFiliale_zweiZeilen() {
        Shop s = laden();
        s.setMaxOrte(1);
        shops.save(s);

        zahlung.checkout(s, Preis.Zahlweise.JAHR, JETZT);

        Map<String, String> f = stripe.letzter("POST", "/v1/checkout/sessions").felder();
        assertThat(f).containsEntry("line_items[0][price_data][unit_amount]", "52800")
                .containsEntry("line_items[0][price_data][recurring][interval]", "year")
                .containsEntry("line_items[0][price_data][recurring][interval_count]", "1")
                .containsEntry("line_items[1][price_data][product]", "stampit_filiale")
                .containsEntry("line_items[1][price_data][unit_amount]", "31200")
                .containsEntry("line_items[1][price_data][recurring][interval]", "year")
                .containsEntry("line_items[1][quantity]", "1");
    }

    @Test
    void checkout_zweiJahre_einmalAlleZweiJahre() {
        Shop s = laden();
        zahlung.checkout(s, Preis.Zahlweise.ZWEI_JAHRE, JETZT);
        Map<String, String> f = stripe.letzter("POST", "/v1/checkout/sessions").felder();
        assertThat(f).containsEntry("line_items[0][price_data][unit_amount]", "100800")
                .containsEntry("line_items[0][price_data][recurring][interval]", "year")
                .containsEntry("line_items[0][price_data][recurring][interval_count]", "2");
    }

    @Test
    void checkout_testmonatVorbeiOderFastVorbei_buchtSofortAb() {
        Shop vorbei = laden();
        vorbei.setTestBis(JETZT.minus(Duration.ofDays(3)));
        shops.save(vorbei);
        zahlung.checkout(vorbei, Preis.Zahlweise.MONAT, JETZT);
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .doesNotContainKey("subscription_data[trial_end]");

        // Stripe verlangt mindestens 48 Stunden Gratis-Zeit.
        Shop knapp = laden();
        knapp.setTestBis(JETZT.plus(Duration.ofHours(30)));
        shops.save(knapp);
        zahlung.checkout(knapp, Preis.Zahlweise.MONAT, JETZT);
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .doesNotContainKey("subscription_data[trial_end]");
    }

    /**
     * Gratis-Monat nur einmal (Inhaber 04.12.2026): derselbe Laden kuendigt
     * und kommt wieder. Mit der ersten Abbuchung ist die Testphase weg
     * (testBis = null), die neue Bezahlseite bucht sofort ab bzw. ab dem Tag
     * nach dem bezahlten Zeitraum - nie mit neuen 30 Tagen.
     */
    @Test
    void checkout_nachKuendigung_wiederkommen_keinNeuerGratisMonat() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = laden();
        s.setTestBis(JETZT.plus(Duration.ofDays(20)));
        s.setStripeCustomerId(kunde);
        shops.save(s);
        abo(aboId, kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.created", aboId);
        assertThat(frisch(s).getTestBis()).isNull();
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.deleted", aboId);

        zahlung.checkout(frisch(s), Preis.Zahlweise.MONAT, JETZT.plus(Duration.ofDays(40)));
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .doesNotContainKey("subscription_data[trial_end]");

        // Im Testmonat gekuendigt (Abo noch gratis): es bleibt beim alten Ende, nichts kommt dazu.
        String abo2 = nr("sub");
        String kunde2 = nr("cus");
        Shop t = laden();
        Instant testende = JETZT.plus(Duration.ofDays(20));
        t.setTestBis(testende);
        t.setStripeCustomerId(kunde2);
        shops.save(t);
        abo(abo2, kunde2, t, "trialing", "MONAT", testende);
        meldeAbo("customer.subscription.created", abo2);
        abo(abo2, kunde2, t, "canceled", "MONAT", testende);
        meldeAbo("customer.subscription.deleted", abo2);
        zahlung.checkout(frisch(t), Preis.Zahlweise.MONAT, JETZT.plus(Duration.ofDays(5)));
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .containsEntry("subscription_data[trial_end]", Long.toString(testende.getEpochSecond()));
    }

    @Test
    void checkout_schonBezahlterLaden_zahltNichtDoppelt() {
        Shop s = laden();
        s.setPaidUntil(LocalDate.of(2026, 12, 31));
        shops.save(s);
        zahlung.checkout(s, Preis.Zahlweise.MONAT, JETZT);
        // Erste Abbuchung am 01.01.2027, 0 Uhr Berlin.
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .containsEntry("subscription_data[trial_end]",
                        Long.toString(Instant.parse("2026-12-31T23:00:00Z").getEpochSecond()));
    }

    @Test
    void checkout_zweitesMal_nimmtDenselbenKunden() {
        Shop s = laden();
        zahlung.checkout(s, Preis.Zahlweise.MONAT, JETZT);
        String kunde = frisch(s).getStripeCustomerId();
        stripe.aufrufe.clear();
        zahlung.checkout(s, Preis.Zahlweise.MONAT, JETZT);
        assertThat(stripe.letzter("POST", "/v1/customers")).isNull();
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder()).containsEntry("customer", kunde);
    }

    @Test
    void checkout_fehlendesProdukt_wirdAngelegt() {
        stripe.antworten.remove("/v1/products/stampit_abo");
        // Eigener Dienst, damit der Merker "Produkt ist da" leer ist.
        Shop s = laden();
        ZahlungService neu = new ZahlungService(stripe, buchung, shops, mail, hinweise, zahlungsmittel, new ObjectMapper(),
                GEHEIM, "", "", "https://app.test.invalid");
        neu.checkout(s, Preis.Zahlweise.MONAT, JETZT);
        assertThat(stripe.letzter("POST", "/v1/products").felder())
                .containsEntry("id", "stampit_abo").containsEntry("name", "Stampit");
    }

    @Test
    void checkout_mitSteuersatz_setztIhnAnsAbo() {
        Shop s = laden();
        ZahlungService mitSteuer = new ZahlungService(stripe, buchung, shops, mail, hinweise, zahlungsmittel, new ObjectMapper(),
                GEHEIM, "txr_19", "", "https://app.test.invalid");
        mitSteuer.checkout(s, Preis.Zahlweise.MONAT, JETZT);
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .containsEntry("subscription_data[default_tax_rates][0]", "txr_19");
    }

    @Test
    void checkout_nichtFuerKetten_festenPreisNull_undLaufendeAbos() {
        Shop anfrage = laden();
        anfrage.setMaxOrte(2);
        shops.save(anfrage);
        assertThat(zahlung.moeglich(anfrage)).isFalse();
        assertThatThrownBy(() -> zahlung.checkout(anfrage, Preis.Zahlweise.MONAT, JETZT))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");

        Shop kette = laden();
        kette.setTarif(com.example.stemplekarte.model.Tarif.KETTE);
        shops.save(kette);
        assertThat(zahlung.moeglich(kette)).isFalse();

        // Fester Preis 0 Euro: nichts zu zahlen, also auch nichts einzurichten.
        Shop gratis = laden();
        gratis.setFesterPreisCent(0);
        shops.save(gratis);
        assertThat(zahlung.moeglich(gratis)).isFalse();
        assertThatThrownBy(() -> zahlung.checkout(gratis, Preis.Zahlweise.MONAT, JETZT))
                .isInstanceOf(ResponseStatusException.class);

        Shop laeuft = eingerichtet(nr("sub"), nr("cus"), "active");
        assertThatThrownBy(() -> zahlung.checkout(laeuft, Preis.Zahlweise.MONAT, JETZT))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("schon eingerichtet");

        assertThat(stripe.letzter("POST", "/v1/checkout/sessions")).isNull();
    }

    @Test
    void testschluessel_nurFuerFreigegebeneLaeden() {
        stripe.live = false;
        Shop s = laden();
        assertThat(zahlung.moeglich(s)).isFalse();
        assertThatThrownBy(() -> zahlung.checkout(s, Preis.Zahlweise.MONAT, JETZT))
                .isInstanceOf(ResponseStatusException.class);

        ZahlungService mitFreigabe = new ZahlungService(stripe, buchung, shops, mail, hinweise, zahlungsmittel, new ObjectMapper(),
                GEHEIM, "", "SHOP-ANDERER, " + s.getId(), "https://app.test.invalid");
        assertThat(mitFreigabe.moeglich(s)).isTrue();
        assertThat(mitFreigabe.moeglich(laden())).isFalse();
    }

    @Test
    void portal_brauchtEinenKunden() {
        Shop ohne = laden();
        assertThatThrownBy(() -> zahlung.portal(ohne)).isInstanceOf(ResponseStatusException.class);

        Shop mit = eingerichtet(nr("sub"), nr("cus"), "active");
        assertThat(zahlung.portal(mit)).isEqualTo("https://portal.stripe.test/sitzung");
        assertThat(stripe.letzter("POST", "/v1/billing_portal/sessions").felder())
                .containsEntry("customer", mit.getStripeCustomerId())
                .containsEntry("return_url", "https://app.test.invalid/zahlung/fertig?ergebnis=portal");
    }

    /**
     * Fehler 08.12.2026: Laden auf www.stampit-app.de angemeldet, Stripe schickte
     * ihn auf die erste Adresse aus FRONTEND_URL zurueck - andere Domain, anderer
     * localStorage, kein Login. Jetzt kommt er dorthin zurueck, wo er gestartet ist.
     */
    @Test
    void checkout_kommtAufDieDomainZurueck_vonDerErKam() throws Exception {
        Shop s = laden();
        mockMvc.perform(post("/api/shop/zahlung/checkout")
                        .header("Authorization", "Bearer " + jwt.generateToken(s.getId(), s.getEmail()))
                        .header("Origin", "https://www.stampit-app.de")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"zahlweise\":\"MONAT\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value("https://checkout.stripe.test/sitzung"));
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .containsEntry("success_url", "https://www.stampit-app.de/zahlung/fertig?ergebnis=ok")
                .containsEntry("cancel_url", "https://www.stampit-app.de/zahlung/fertig?ergebnis=abbruch");
    }

    @Test
    void checkout_ohneBekannteHerkunft_ersteAdresseAusFrontendUrl() throws Exception {
        Shop s = laden();
        // Ohne Origin (kein Browser) und mit einer Origin, die CORS durchlaesst,
        // die aber keine Rueckkehr-Adresse ist (Vorschau auf vercel.app).
        for (String herkunft : new String[]{null, "https://vorschau.vercel.app"}) {
            stripe.aufrufe.clear();
            var anfrage = post("/api/shop/zahlung/checkout")
                    .header("Authorization", "Bearer " + jwt.generateToken(s.getId(), s.getEmail()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"zahlweise\":\"MONAT\"}");
            if (herkunft != null) anfrage.header("Origin", herkunft);
            mockMvc.perform(anfrage).andExpect(status().isOk());
            assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                    .as(String.valueOf(herkunft))
                    .containsEntry("success_url", "https://app.test.invalid/zahlung/fertig?ergebnis=ok");
        }
    }

    @Test
    void checkout_nurReferer_ohneOrigin_kommtAufDieseDomainZurueck() throws Exception {
        Shop s = laden();
        mockMvc.perform(post("/api/shop/zahlung/checkout")
                        .header("Authorization", "Bearer " + jwt.generateToken(s.getId(), s.getEmail()))
                        .header("Referer", "https://www.stampit-app.de/profil")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"zahlweise\":\"MONAT\"}"))
                .andExpect(status().isOk());
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .containsEntry("success_url", "https://www.stampit-app.de/zahlung/fertig?ergebnis=ok");
    }

    @Test
    void portal_unbekannteHerkunft_ersteAdresseAusFrontendUrl() throws Exception {
        Shop mit = eingerichtet(nr("sub"), nr("cus"), "active");
        mockMvc.perform(post("/api/shop/zahlung/portal")
                        .header("Authorization", "Bearer " + jwt.generateToken(mit.getId(), mit.getEmail()))
                        .header("Origin", "https://vorschau.vercel.app"))
                .andExpect(status().isOk());
        assertThat(stripe.letzter("POST", "/v1/billing_portal/sessions").felder())
                .containsEntry("return_url", "https://app.test.invalid/zahlung/fertig?ergebnis=portal");
    }

    /**
     * Die erste Adresse aus FRONTEND_URL bleibt, wie sie ist (Pfad, Schreibweise):
     * die zweite Pruefung im Service darf sie nicht auf die reine Origin kuerzen.
     */
    @Test
    void kanonischeAdresse_bleibtUnveraendert_auchMitPfad() {
        ZahlungService mitPfad = new ZahlungService(stripe, buchung, shops, mail, hinweise, zahlungsmittel,
                new ObjectMapper(), GEHEIM, "", "", "https://App.Test.Invalid/app/, https://zwei.test.invalid");
        String basis = mitPfad.rueckkehrBasis("https://evil.test.invalid", null);
        assertThat(basis).isEqualTo("https://App.Test.Invalid/app");

        Shop s = laden();
        mitPfad.checkout(s, Preis.Zahlweise.MONAT, basis);
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .containsEntry("success_url", "https://App.Test.Invalid/app/zahlung/fertig?ergebnis=ok");

        Shop mit = eingerichtet(nr("sub"), nr("cus"), "active");
        mitPfad.portal(mit, basis);
        assertThat(stripe.letzter("POST", "/v1/billing_portal/sessions").felder())
                .containsEntry("return_url", "https://App.Test.Invalid/app/zahlung/fertig?ergebnis=portal");
    }

    @Test
    void portal_kommtAufDieDomainZurueck_vonDerErKam() throws Exception {
        Shop mit = eingerichtet(nr("sub"), nr("cus"), "active");
        mockMvc.perform(post("/api/shop/zahlung/portal")
                        .header("Authorization", "Bearer " + jwt.generateToken(mit.getId(), mit.getEmail()))
                        .header("Origin", "https://stampit-app.de"))
                .andExpect(status().isOk());
        assertThat(stripe.letzter("POST", "/v1/billing_portal/sessions").felder())
                .containsEntry("return_url", "https://stampit-app.de/zahlung/fertig?ergebnis=portal");
    }

    @Test
    void mails_nehmenWeiterDieErsteAdresseAusFrontendUrl() {
        // Nur die Rueckkehr von Stripe folgt der Herkunft, der Knopf in den Mails nicht.
        Shop s = laden();
        zahlung.checkout(s, Preis.Zahlweise.MONAT, "https://www.stampit-app.de");
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .containsEntry("success_url", "https://www.stampit-app.de/zahlung/fertig?ergebnis=ok");
        String kunde = frisch(s).getStripeCustomerId();
        String aboId = abo(nr("sub"), kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        melde("checkout.session.completed", "{\"id\":\"cs_herkunft\",\"mode\":\"subscription\","
                + "\"client_reference_id\":\"" + s.getId() + "\",\"customer\":\"" + kunde + "\","
                + "\"subscription\":\"" + aboId + "\"}");
        verify(mail).sendZahlungMail(eq(s.getEmail()), anyString(), anyBoolean(), any(), anyString(),
                eq("https://app.test.invalid/profil"));
    }

    // ── Rechnungen ──────────────────────────────────────────────────────

    /** Legt die Rechnungsliste eines Kunden bei der Attrappe ab. */
    private void rechnungsListe(String kunde, String... rechnungen) {
        stripe.antworten.put("/v1/invoices?customer=" + kunde + "&limit=24",
                stripe.node("{\"object\":\"list\",\"has_more\":false,\"data\":[" + String.join(",", rechnungen) + "]}"));
    }

    private static String stripeRechnung(String nummer, String status, long total, Instant erstellt) {
        return "{\"id\":\"in_" + UUID.randomUUID().toString().substring(0, 8) + "\","
                + "\"number\":" + (nummer == null ? "null" : "\"" + nummer + "\"") + ","
                + "\"status\":\"" + status + "\",\"total\":" + total + ",\"currency\":\"eur\","
                + "\"created\":" + erstellt.getEpochSecond() + ","
                + "\"invoice_pdf\":\"https://pay.stripe.test/" + nummer + ".pdf\","
                + "\"hosted_invoice_url\":\"https://pay.stripe.test/" + nummer + "\"}";
    }

    @Test
    void rechnungen_ohneKunde_leer_undKeinAufrufBeiStripe() {
        Shop ohne = laden();
        assertThat(zahlung.rechnungen(ohne)).isEmpty();
        assertThat(stripe.aufrufe).isEmpty();
    }

    @Test
    void rechnungen_werdenSchlankAbgebildet_entwuerfeFallenWeg() {
        Shop s = eingerichtet(nr("sub"), nr("cus"), "active");
        rechnungsListe(s.getStripeCustomerId(),
                // 31.12.2026, 23:30 Uhr UTC = 01.01.2027 in Berlin
                stripeRechnung("STAMP-0002", "open", 5831, Instant.parse("2026-12-31T23:30:00Z")),
                stripeRechnung(null, "draft", 5831, Instant.parse("2026-12-31T23:40:00Z")),
                stripeRechnung("STAMP-0001", "paid", 5831, Instant.parse("2026-12-01T10:00:00Z")),
                stripeRechnung("STAMP-0000", "uncollectible", 4900, Instant.parse("2026-11-01T10:00:00Z")));

        List<ZahlungService.Rechnung> liste = zahlung.rechnungen(s);

        assertThat(liste).extracting(ZahlungService.Rechnung::nummer)
                .containsExactly("STAMP-0002", "STAMP-0001", "STAMP-0000");
        ZahlungService.Rechnung erste = liste.get(0);
        assertThat(erste.datum()).isEqualTo("2027-01-01");
        assertThat(erste.betragCent()).isEqualTo(5831);
        assertThat(erste.waehrung()).isEqualTo("eur");
        assertThat(erste.status()).isEqualTo("open");
        assertThat(erste.pdfUrl()).isEqualTo("https://pay.stripe.test/STAMP-0002.pdf");
        assertThat(erste.ansehenUrl()).isEqualTo("https://pay.stripe.test/STAMP-0002");
        assertThat(liste.get(1).status()).isEqualTo("paid");
        assertThat(liste.get(2).status()).isEqualTo("uncollectible");
        assertThat(stripe.letzter("GET", "/v1/invoices?customer=" + s.getStripeCustomerId() + "&limit=24")).isNotNull();
    }

    @Test
    void rechnungen_stripeFehler_verstaendlicheMeldung_kundeUnbekannt_leer() {
        Shop s = eingerichtet(nr("sub"), nr("cus"), "active");
        // Keine Antwort hinterlegt: die Attrappe meldet "gibt es nicht".
        assertThat(zahlung.rechnungen(s)).isEmpty();

        StripeApi kaputt = new Attrappe() {
            @Override public JsonNode get(String pfad) { throw new StripeFehler(500, "api_error", "kaputt"); }
        };
        ZahlungService neu = new ZahlungService(kaputt, buchung, shops, mail, hinweise, zahlungsmittel, new ObjectMapper(),
                GEHEIM, "", "", "https://app.test.invalid");
        assertThatThrownBy(() -> neu.rechnungen(s))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Rechnungen lassen sich gerade nicht laden");
    }

    @Test
    void rechnungen_endpunkt_nurEigeneDaten() throws Exception {
        mockMvc.perform(get("/api/shop/zahlung/rechnungen")).andExpect(status().isForbidden());

        Shop mit = eingerichtet(nr("sub"), nr("cus"), "active");
        rechnungsListe(mit.getStripeCustomerId(),
                stripeRechnung("STAMP-0100", "paid", 5831, JETZT));
        Shop fremd = laden();

        mockMvc.perform(get("/api/shop/zahlung/rechnungen")
                        .header("Authorization", "Bearer " + jwt.generateToken(mit.getId(), mit.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].nummer").value("STAMP-0100"))
                .andExpect(jsonPath("$[0].betragCent").value(5831))
                .andExpect(jsonPath("$[0].pdfUrl").value("https://pay.stripe.test/STAMP-0100.pdf"));

        // Ein anderer Laden sieht nichts davon - er hat keinen eigenen Kunden bei Stripe.
        stripe.aufrufe.clear();
        mockMvc.perform(get("/api/shop/zahlung/rechnungen")
                        .header("Authorization", "Bearer " + jwt.generateToken(fremd.getId(), fremd.getEmail())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        assertThat(stripe.aufrufe).isEmpty();
    }

    // ── Eingerichtet ────────────────────────────────────────────────────

    @Test
    void eingerichtet_beendetDieTestphase_undSchicktEineMail() {
        Shop s = laden();
        Instant testende = JETZT.plus(Duration.ofDays(10));
        s.setTestBis(testende);
        shops.save(s);
        zahlung.checkout(s, Preis.Zahlweise.JAHR, JETZT);
        String kunde = frisch(s).getStripeCustomerId();
        String aboId = abo(nr("sub"), kunde, s, "trialing", "JAHR", testende);

        melde("checkout.session.completed", "{\"id\":\"cs_1\",\"mode\":\"subscription\","
                + "\"client_reference_id\":\"" + s.getId() + "\",\"customer\":\"" + kunde + "\","
                + "\"subscription\":\"" + aboId + "\"}");

        Shop danach = frisch(s);
        // Der Gratis-Monat bleibt stehen, solange noch nichts abgebucht wurde.
        assertThat(danach.getTestBis()).isEqualTo(testende);
        assertThat(danach.getStripeSubscriptionId()).isEqualTo(aboId);
        assertThat(danach.getStripeStatus()).isEqualTo("trialing");
        assertThat(danach.getZahlweise()).isEqualTo("JAHR");
        assertThat(danach.getStripePeriodeBis()).isEqualTo(Instant.ofEpochSecond(testende.getEpochSecond()));
        assertThat(danach.zahlungStatus()).isEqualTo(Shop.ZAHLUNG_EINGERICHTET);
        verify(mail).sendZahlungMail(eq(s.getEmail()), eq("Café Test"), eq(false),
                eq(EmailService.ZahlungMail.EINGERICHTET_SPAETER), anyString(), eq("https://app.test.invalid/profil"));

        // Stripe meldet dasselbe noch auf anderem Weg: keine zweite Mail.
        meldeAbo("customer.subscription.created", aboId);
        meldeAbo("customer.subscription.updated", aboId);
        verify(mail, times(1)).sendZahlungMail(any(), any(), anyBoolean(), any(), any(), any());

        // Der Gratis-Monat ist um, Stripe bucht ab: jetzt endet die Testphase.
        abo(aboId, kunde, s, "active", "JAHR", testende.plus(Duration.ofDays(365)));
        meldeAbo(nr("evt"), "customer.subscription.updated", aboId, testende.plusSeconds(60));
        Shop aktiv = frisch(s);
        assertThat(aktiv.getTestBis()).isNull();
        assertThat(TarifPruefung.testVorbei(aktiv, testende.plus(Duration.ofDays(60)))).isFalse();
        verify(mail, times(1)).sendZahlungMail(any(), any(), anyBoolean(), any(), any(), any());
    }

    /** Fehler: wer im Voraus bezahlt hat (ohne Gratis-Monat), bekam die Mail "bis dahin ist alles gratis". */
    @Test
    void eingerichtet_vorausbezahlt_mailSprichtNichtVomGratisMonat() {
        Shop s = laden();
        s.setPaidUntil(LocalDate.of(2027, 2, 28));
        shops.save(s);
        Instant start = ZahlungService.ersteAbbuchung(frisch(s));
        meldeAbo("customer.subscription.created", abo(nr("sub"), nr("cus"), s, "trialing", "MONAT", start));
        verify(mail).sendZahlungMail(any(), any(), anyBoolean(),
                eq(EmailService.ZahlungMail.EINGERICHTET_BEZAHLT), eq("01.03.2027"), any());
    }

    /** Der Gratis-Monat laeuft noch, aber bezahlt ist laenger: auch dann ist nicht "alles gratis". */
    @Test
    void eingerichtet_laengerBezahltAlsGratis_mailSprichtNichtVomGratisMonat() {
        Shop s = laden();
        s.setTestBis(JETZT.plus(Duration.ofDays(10)));
        s.setPaidUntil(LocalDate.of(2027, 2, 28));
        shops.save(s);
        Instant start = ZahlungService.ersteAbbuchung(frisch(s));
        meldeAbo("customer.subscription.created", abo(nr("sub"), nr("cus"), s, "trialing", "MONAT", start));
        verify(mail).sendZahlungMail(any(), any(), anyBoolean(),
                eq(EmailService.ZahlungMail.EINGERICHTET_BEZAHLT), eq("01.03.2027"), any());
    }

    @Test
    void gekuendigtImGratisMonat_esGiltWiederDerNormaleGratisMonat() {
        Shop s = laden();
        Instant testende = JETZT.plus(Duration.ofDays(25));
        s.setTestBis(testende);
        s.setStripeCustomerId(nr("cus"));
        shops.save(s);
        String kunde = s.getStripeCustomerId();
        String aboId = abo(nr("sub"), kunde, s, "trialing", "MONAT", testende);
        meldeAbo("customer.subscription.created", aboId);

        abo(aboId, kunde, s, "canceled", "MONAT", testende);
        meldeAbo(nr("evt"), "customer.subscription.deleted", aboId, JETZT.plus(Duration.ofDays(3)));

        Shop danach = frisch(s);
        assertThat(danach.zahlungStatus()).isEqualTo(Shop.ZAHLUNG_BEENDET);
        assertThat(danach.getTestBis()).isEqualTo(testende);
        assertThat(danach.getZahlungGesperrtAb()).isNull();
        // Nicht gesperrt: der Rest des Gratis-Monats und die Schonfrist gelten weiter.
        assertThat(TarifPruefung.testVorbei(danach, JETZT.plus(Duration.ofDays(4)))).isFalse();
        assertThat(TarifPruefung.testVorbei(danach, testende.plus(Duration.ofDays(7)))).isTrue();
        assertThat(TarifPruefung.sperrGrund(danach)).isEqualTo(TarifPruefung.GRUND_TEST);
    }

    @Test
    void eingerichtet_nachDerSperre_hebtSieSofortAuf() {
        Shop s = laden();
        s.setTestBis(JETZT.minus(Duration.ofDays(20)));
        shops.save(s);
        assertThat(TarifPruefung.testVorbei(frisch(s), JETZT)).isTrue();

        String aboId = abo(nr("sub"), nr("cus"), s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.created", aboId);

        assertThat(TarifPruefung.testVorbei(frisch(s), JETZT)).isFalse();
        verify(mail).sendZahlungMail(any(), any(), anyBoolean(), eq(EmailService.ZahlungMail.EINGERICHTET_SOFORT), any(), any());
    }

    @Test
    void dasselbeEreignisZweimal_wirktEinmal() {
        Shop s = laden();
        String aboId = abo(nr("sub"), nr("cus"), s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        String ereignis = nr("evt");
        meldeAbo(ereignis, "customer.subscription.created", aboId, JETZT);
        // Inzwischen steht bei Stripe etwas anderes; das wiederholte Ereignis darf es nicht uebernehmen.
        abo(aboId, frisch(s).getStripeCustomerId(), s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo(ereignis, "customer.subscription.created", aboId, JETZT);
        assertThat(frisch(s).getStripeStatus()).isEqualTo("active");
    }

    // ── Bezahlt ─────────────────────────────────────────────────────────

    @Test
    void bezahlt_buchtDieZahlung_undSetztBezahltBis() {
        String aboId = nr("sub");
        Shop s = eingerichtet(aboId, nr("cus"), "active");
        Instant bis = Instant.parse("2027-01-01T10:00:00Z");
        String rechnungId = nr("in");
        rechnung(rechnungId, aboId, 4900, bis);

        meldeRechnung("invoice.paid", rechnungId, JETZT);

        assertThat(frisch(s).getPaidUntil()).isEqualTo(LocalDate.of(2027, 1, 1));
        ShopPayment p = payments.findByReference("STRIPE-" + rechnungId).orElseThrow();
        assertThat(p.getShopId()).isEqualTo(s.getId());
        assertThat(p.getAmount()).isEqualByComparingTo(new BigDecimal("49.00"));
        assertThat(p.getMonths()).isEqualTo(1);
        assertThat(p.getQuelle()).isEqualTo(ShopPayment.QUELLE_STRIPE);

        // Stripe meldet dieselbe Rechnung mit neuer Ereignis-Kennung: keine zweite Buchung.
        meldeRechnung("invoice.paid", rechnungId, JETZT);
        assertThat(payments.findAll().stream().filter(x -> x.getShopId().equals(s.getId()))).hasSize(1);
    }

    @Test
    void bezahlt_neueFormDerRechnung_wirdAuchVerstanden() {
        String aboId = nr("sub");
        Shop s = eingerichtet(aboId, nr("cus"), "active");
        String rechnungId = nr("in");
        stripe.antworten.put("/v1/invoices/" + rechnungId, stripe.node("{\"id\":\"" + rechnungId + "\","
                + "\"parent\":{\"subscription_details\":{\"subscription\":\"" + aboId + "\"}},"
                + "\"amount_paid\":52800,\"lines\":{\"data\":[{\"period\":{\"end\":"
                + Instant.parse("2027-12-01T10:00:00Z").getEpochSecond() + "}}]}}"));

        meldeRechnung("invoice.paid", rechnungId, JETZT);

        assertThat(frisch(s).getPaidUntil()).isEqualTo(LocalDate.of(2027, 12, 1));
    }

    @Test
    void bezahlt_gratisRechnungDerTestphase_setztBezahltBisAufsTestende() {
        Shop s = laden();
        s.setStripeCustomerId(nr("cus"));
        shops.save(s);
        Instant testende = Instant.parse("2026-12-20T10:00:00Z");
        String aboId = abo(nr("sub"), s.getStripeCustomerId(), s, "trialing", "MONAT", testende);
        String rechnungId = nr("in");
        // Die Rechnung kommt vor der Meldung zum Abo: gefunden wird der Laden ueber den Kunden.
        stripe.antworten.put("/v1/invoices/" + rechnungId, stripe.node("{\"id\":\"" + rechnungId + "\","
                + "\"customer\":\"" + s.getStripeCustomerId() + "\",\"subscription\":\"" + aboId + "\","
                + "\"amount_paid\":0,\"lines\":{\"data\":[{\"period\":{\"end\":" + testende.getEpochSecond() + "}}]}}"));

        meldeRechnung("invoice.paid", rechnungId, JETZT);

        assertThat(frisch(s).getPaidUntil()).isEqualTo(LocalDate.of(2026, 12, 20));
        ShopPayment p = payments.findByReference("STRIPE-" + rechnungId).orElseThrow();
        assertThat(p.getAmount()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(p.getMonths()).isZero();
    }

    @Test
    void bezahltBis_istDerTagVorDemNaechstenZeitraum() {
        String aboId = nr("sub");
        Shop s = eingerichtet(aboId, nr("cus"), "active");
        String rechnungId = nr("in");
        // Der naechste Zeitraum beginnt am 01.02.2027 um 0 Uhr Berlin: bezahlt ist bis 31.01.
        rechnung(rechnungId, aboId, 4900, Instant.parse("2027-01-31T23:00:00Z"));
        meldeRechnung("invoice.paid", rechnungId, JETZT);
        assertThat(frisch(s).getPaidUntil()).isEqualTo(LocalDate.of(2027, 1, 31));
    }

    @Test
    void rechnungEinesAltenAbos_wirdTrotzdemGebucht() {
        String altesAbo = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(altesAbo, kunde, "active");
        abo(altesAbo, kunde, s, "canceled", "MONAT", JETZT);
        meldeAbo("customer.subscription.deleted", altesAbo);
        String neuesAbo = abo(nr("sub"), kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.created", neuesAbo);

        // Die letzte Rechnung des alten Abos wird erst jetzt als bezahlt gemeldet.
        String rechnungId = nr("in");
        rechnung(rechnungId, altesAbo, 4900, JETZT.plus(Duration.ofDays(10)));
        melde("invoice.paid", "{\"id\":\"" + rechnungId + "\",\"customer\":\"" + kunde + "\",\"subscription\":\"" + altesAbo + "\"}");

        assertThat(payments.findByReference("STRIPE-" + rechnungId)).isPresent();
        // Am Stand des neuen Abos aendert das nichts.
        assertThat(frisch(s).getStripeSubscriptionId()).isEqualTo(neuesAbo);
        assertThat(frisch(s).getStripeStatus()).isEqualTo("active");
    }

    @Test
    void fehlgeschlagen_aberInzwischenBezahlt_setztKeineFrist() {
        String aboId = nr("sub");
        Shop s = eingerichtet(aboId, nr("cus"), "active");
        String rechnungId = nr("in");
        rechnung(rechnungId, aboId, 4900, JETZT.plus(Duration.ofDays(30)));
        // Die Meldung "fehlgeschlagen" kommt verspaetet an; bei Stripe steht das Abo wieder auf active.
        meldeRechnung("invoice.payment_failed", rechnungId, JETZT);
        assertThat(frisch(s).getZahlungGesperrtAb()).isNull();
        verify(mail, never()).sendZahlungMail(any(), any(), anyBoolean(), any(), any(), any());
    }

    @Test
    void rechnungOhneAbo_wirdUebergangen() {
        String rechnungId = nr("in");
        stripe.antworten.put("/v1/invoices/" + rechnungId,
                stripe.node("{\"id\":\"" + rechnungId + "\",\"amount_paid\":1000}"));
        long vorher = payments.count();
        meldeRechnung("invoice.paid", rechnungId, JETZT);
        assertThat(payments.count()).isEqualTo(vorher);
    }

    // ── Fehlgeschlagen und Sperre ───────────────────────────────────────

    /** Selbst angemeldete Laeden waehlen den Namen frei: auch bei uns kein Link und keine Nummer zum Antippen. */
    @Test
    void fehlgeschlagen_selbstAngemeldet_nameInDerBetreiberMailIstEntschaerft() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        s = frisch(s);
        org.springframework.test.util.ReflectionTestUtils.setField(s, "name", "Hilfe evil.example/x 030 1234567");
        s.setSelbstAngemeldetAm(JETZT);
        shops.save(s);
        String rechnungId = nr("in");
        rechnung(rechnungId, aboId, 0, JETZT.plus(Duration.ofDays(30)));
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));

        meldeRechnung("invoice.payment_failed", rechnungId, JETZT);

        verify(mail).sendBetreiberHinweis(eq("betreiber@test.invalid"),
                eq("Abbuchung fehlgeschlagen: Hilfe evil example/x"),
                org.mockito.ArgumentMatchers.startsWith("Bei Hilfe evil example/x (" + s.getId() + ")"));
    }

    @Test
    void fehlgeschlagen_setztDieFrist_sperrtNachSiebenTagen_undZahlungLoestSie() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        String rechnungId = nr("in");
        rechnung(rechnungId, aboId, 0, JETZT.plus(Duration.ofDays(30)));
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));

        meldeRechnung("invoice.payment_failed", rechnungId, JETZT);

        Instant frist = JETZT.plus(Duration.ofDays(7));
        Shop offen = frisch(s);
        assertThat(offen.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(offen.zahlungStatus()).isEqualTo(Shop.ZAHLUNG_FEHLGESCHLAGEN);
        assertThat(TarifPruefung.sperrGrund(offen)).isEqualTo(TarifPruefung.GRUND_ZAHLUNG);
        assertThat(TarifPruefung.inSchonfrist(offen, JETZT.plus(Duration.ofDays(3)))).isTrue();
        assertThat(TarifPruefung.testVorbei(offen, frist.minusSeconds(1))).isFalse();
        assertThat(TarifPruefung.testVorbei(offen, frist)).isTrue();
        assertThat(TarifPruefung.inSchonfrist(offen, frist)).isFalse();
        verify(mail).sendZahlungMail(eq(s.getEmail()), any(), anyBoolean(), eq(EmailService.ZahlungMail.FEHLGESCHLAGEN),
                eq("08.12.2026"), any());
        verify(mail).sendBetreiberHinweis(eq("betreiber@test.invalid"), anyString(), anyString());
        assertThat(gespeichert(s, "FEHLGESCHLAGEN")).isTrue();

        // Stripe versucht es erneut und scheitert wieder: Frist bleibt, keine zweite Mail.
        meldeRechnung("invoice.payment_failed", rechnungId, JETZT.plus(Duration.ofDays(2)));
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(frist);
        verify(mail, times(1)).sendZahlungMail(any(), any(), anyBoolean(), any(), any(), any());

        // Der Laden korrigiert die IBAN, die Rechnung wird bezahlt.
        abo(aboId, kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        rechnung(rechnungId, aboId, 4900, JETZT.plus(Duration.ofDays(30)));
        meldeRechnung("invoice.paid", rechnungId, JETZT.plus(Duration.ofDays(4)));
        Shop wieder = frisch(s);
        assertThat(wieder.getZahlungGesperrtAb()).isNull();
        assertThat(wieder.zahlungStatus()).isEqualTo(Shop.ZAHLUNG_EINGERICHTET);
        assertThat(TarifPruefung.testVorbei(wieder, JETZT.plus(Duration.ofDays(40)))).isFalse();
    }

    @Test
    void gesperrtWegenZahlung_nenntDenGrund() {
        Shop s = laden();
        s.setZahlungGesperrtAb(Instant.now().minusSeconds(60));
        assertThatThrownBy(() -> TarifPruefung.pruefeTestphase(s))
                .isInstanceOf(TarifPruefung.TestVorbei.class)
                .hasMessage(TarifPruefung.ZAHLUNG_OFFEN_TEXT);

        Shop test = laden();
        test.setTestBis(Instant.now().minus(Duration.ofDays(30)));
        assertThatThrownBy(() -> TarifPruefung.pruefeTestphase(test))
                .hasMessage(TarifPruefung.TEST_VORBEI_TEXT);
    }

    @Test
    void vonHandVerlaengert_loeschtDieFrist() {
        Shop s = laden();
        s.setZahlungGesperrtAb(JETZT.plus(Duration.ofDays(2)));
        shops.save(s);
        abo.verlaengern(s.getId(), 1, "HAND-" + UUID.randomUUID(), null, ShopPayment.QUELLE_ADMIN);
        assertThat(frisch(s).getZahlungGesperrtAb()).isNull();
    }

    @Test
    void zurueckgeholt_setztDieFrist_undMeldetEsDemBetreiber() {
        String kunde = nr("cus");
        Shop s = eingerichtet(nr("sub"), kunde, "active");
        String abbuchung = nr("ch");
        stripe.antworten.put("/v1/charges/" + abbuchung,
                stripe.node("{\"id\":\"" + abbuchung + "\",\"customer\":\"" + kunde + "\"}"));

        melde("charge.dispute.created", "{\"id\":\"dp_1\",\"charge\":\"" + abbuchung + "\"}");

        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(JETZT.plus(Duration.ofDays(7)));
        verify(mail).sendZahlungMail(eq(s.getEmail()), any(), anyBoolean(), eq(EmailService.ZahlungMail.ZURUECKGEHOLT), any(), any());
        verify(mail).sendBetreiberHinweis(eq("betreiber@test.invalid"), anyString(), anyString());
        assertThat(gespeichert(s, "ZURUECKGEHOLT")).isTrue();
    }

    // ── Sperre nach Ausfall faellt erst mit echtem Geld ─────────────────
    // Vorher hob jedes neue Abo mit Status active/trialing die Frist auf.
    // Ein Laden mit geplatzter oder zurueckgeholter Lastschrift konnte
    // kuendigen, neu abschliessen und war sofort frei - bevor Geld da war.
    // Platzte die neue Lastschrift, gab es wieder 7 Tage: Gratis-Tage am Fliessband.

    /** Laden mit eingerichteter Zahlung, dessen Abbuchung fehlschlug, und der dann kuendigt. */
    private Shop ausgefallenUndGekuendigt(String altesAbo, String kunde) {
        Shop s = eingerichtet(altesAbo, kunde, "active");
        String rechnungId = nr("in");
        rechnung(rechnungId, altesAbo, 0, JETZT.plus(Duration.ofDays(30)));
        abo(altesAbo, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeRechnung("invoice.payment_failed", rechnungId, JETZT);
        abo(altesAbo, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo(nr("evt"), "customer.subscription.deleted", altesAbo, JETZT.plus(Duration.ofDays(1)));
        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(JETZT.plus(Duration.ofDays(7)));
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
        return danach;
    }

    @Test
    void ausfall_kuendigenUndNeuAbschliessen_bleibtGesperrt_bisEineRechnungBezahltIst() {
        String kunde = nr("cus");
        Shop s = ausgefallenUndGekuendigt(nr("sub"), kunde);
        Instant frist = JETZT.plus(Duration.ofDays(7));

        // Neues Abo per Bezahlseite: SEPA gilt bei Stripe sofort als active, Geld ist noch keins da.
        String neuesAbo = abo(nr("sub"), kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(32)));
        meldeAbo(nr("evt"), "customer.subscription.created", neuesAbo, JETZT.plus(Duration.ofDays(2)));

        Shop neu = frisch(s);
        assertThat(neu.getStripeSubscriptionId()).isEqualTo(neuesAbo);
        // Die Frist bleibt genau stehen: nicht kuerzer, nicht laenger.
        assertThat(neu.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(neu.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
        assertThat(TarifPruefung.testVorbei(neu, frist)).isTrue();

        // Platzt die neue Lastschrift, gibt es keine neuen 7 Tage.
        String geplatzt = nr("in");
        rechnung(geplatzt, neuesAbo, 0, JETZT.plus(Duration.ofDays(32)));
        abo(neuesAbo, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(32)));
        meldeRechnung("invoice.payment_failed", geplatzt, JETZT.plus(Duration.ofDays(6)));
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(frist);

        // Erst die bezahlte Rechnung mit Betrag hebt die Sperre auf.
        abo(neuesAbo, kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(32)));
        String bezahlt = nr("in");
        rechnung(bezahlt, neuesAbo, 4900, JETZT.plus(Duration.ofDays(32)));
        meldeRechnung("invoice.paid", bezahlt, JETZT.plus(Duration.ofDays(9)));
        Shop frei = frisch(s);
        assertThat(frei.getZahlungGesperrtAb()).isNull();
        assertThat(frei.getZahlungSperrGrund()).isNull();
        assertThat(TarifPruefung.testVorbei(frei, JETZT.plus(Duration.ofDays(9)))).isFalse();
    }

    @Test
    void ausfall_gratisRechnungDesNeuenAbos_hebtDieSperreNichtAuf() {
        String kunde = nr("cus");
        Shop s = ausgefallenUndGekuendigt(nr("sub"), kunde);
        Instant frist = JETZT.plus(Duration.ofDays(7));

        String neuesAbo = abo(nr("sub"), kunde, s, "trialing", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo(nr("evt"), "customer.subscription.created", neuesAbo, JETZT.plus(Duration.ofDays(2)));
        String gratis = nr("in");
        rechnung(gratis, neuesAbo, 0, JETZT.plus(Duration.ofDays(30)));
        meldeRechnung("invoice.paid", gratis, JETZT.plus(Duration.ofDays(2)));

        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
        assertThat(TarifPruefung.testVorbei(danach, frist)).isTrue();
    }

    @Test
    void zurueckgeholt_kuendigenUndNeuAbschliessen_bleibtGesperrt_bisEineRechnungBezahltIst() {
        String altesAbo = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(altesAbo, kunde, "active");
        String abbuchung = nr("ch");
        stripe.antworten.put("/v1/charges/" + abbuchung,
                stripe.node("{\"id\":\"" + abbuchung + "\",\"customer\":\"" + kunde + "\"}"));
        melde("charge.dispute.created", "{\"id\":\"dp_2\",\"charge\":\"" + abbuchung + "\"}");
        Instant frist = JETZT.plus(Duration.ofDays(7));
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);

        abo(altesAbo, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo(nr("evt"), "customer.subscription.deleted", altesAbo, JETZT.plus(Duration.ofDays(1)));
        String neuesAbo = abo(nr("sub"), kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(31)));
        melde(nr("evt"), "checkout.session.completed", "{\"id\":\"cs_3\",\"mode\":\"subscription\","
                + "\"client_reference_id\":\"" + s.getId() + "\",\"customer\":\"" + kunde + "\","
                + "\"subscription\":\"" + neuesAbo + "\"}", JETZT.plus(Duration.ofDays(1)));

        Shop neu = frisch(s);
        assertThat(neu.getStripeSubscriptionId()).isEqualTo(neuesAbo);
        assertThat(neu.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(TarifPruefung.testVorbei(neu, frist)).isTrue();

        String bezahlt = nr("in");
        rechnung(bezahlt, neuesAbo, 4900, JETZT.plus(Duration.ofDays(31)));
        meldeRechnung("invoice.paid", bezahlt, JETZT.plus(Duration.ofDays(8)));
        assertThat(frisch(s).getZahlungGesperrtAb()).isNull();
        assertThat(TarifPruefung.testVorbei(frisch(s), JETZT.plus(Duration.ofDays(8)))).isFalse();
    }

    @Test
    void zurueckgeholt_nachBeendetemAbo_hoechstensSiebenTage_faelltNurMitGeld() {
        String altesAbo = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(altesAbo, kunde, "active");
        Shop mitDatum = frisch(s);
        mitDatum.setPaidUntil(LocalDate.of(2026, 12, 31));
        shops.save(mitDatum);
        abo(altesAbo, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.deleted", altesAbo);
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(Instant.parse("2026-12-31T23:00:00Z"));
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);

        // Erst danach holt der Laden die letzte Lastschrift zurueck: das Geld fuer
        // den Zeitraum bis 31.12. ist weg, gesperrt wird wie sonst in 7 Tagen.
        String abbuchung = nr("ch");
        stripe.antworten.put("/v1/charges/" + abbuchung,
                stripe.node("{\"id\":\"" + abbuchung + "\",\"customer\":\"" + kunde + "\"}"));
        melde("charge.dispute.created", "{\"id\":\"dp_3\",\"charge\":\"" + abbuchung + "\"}");
        Instant frist = JETZT.plus(Duration.ofDays(7));
        Shop zurueck = frisch(s);
        assertThat(zurueck.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(zurueck.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);

        String neuesAbo = abo(nr("sub"), kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.created", neuesAbo);
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(frist);
    }

    /**
     * Gekuendigt und gesperrt, Monate spaeter kommen zwei Lastschriften zurueck.
     * Gesperrt bleibt ab dem alten Datum; gemerkt wird nur der erste Ausfall
     * (daran haengt die Loeschung, NichtzahlerLoeschung).
     */
    @Test
    void zurueckgeholt_langeNachDerKuendigung_sperreBleibt_nurDerErsteAusfallZaehlt() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        Shop mitDatum = frisch(s);
        mitDatum.setPaidUntil(LocalDate.of(2026, 12, 31));
        shops.save(mitDatum);
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.deleted", aboId);
        Instant ende = Instant.parse("2026-12-31T23:00:00Z");
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(ende);
        assertThat(frisch(s).getAusfallSeit()).isNull();

        Instant erster = ende.plus(Duration.ofDays(120));
        for (Instant am : List.of(erster, erster.plus(Duration.ofDays(40)), erster.plus(Duration.ofDays(80)))) {
            String abbuchung = nr("ch");
            stripe.antworten.put("/v1/charges/" + abbuchung,
                    stripe.node("{\"id\":\"" + abbuchung + "\",\"customer\":\"" + kunde + "\"}"));
            zurueckholen(abbuchung, am);
            Shop danach = frisch(s);
            assertThat(danach.getZahlungGesperrtAb()).isEqualTo(ende);
            assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
            assertThat(TarifPruefung.testVorbei(danach, am)).isTrue();
            assertThat(danach.getAusfallSeit()).isEqualTo(erster);
            assertThat(NichtzahlerLoeschung.sperreSeit(danach, am)).isEqualTo(erster);
        }
    }

    /** Dasselbe ueber eine geplatzte letzte Rechnung; nach echtem Geld ist der Ausfall vergessen. */
    @Test
    void geplatzt_nachDerKuendigung_zaehltAbDemAusfall_geldLoeschtIhn() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        Shop mitDatum = frisch(s);
        mitDatum.setPaidUntil(LocalDate.of(2026, 12, 2));
        shops.save(mitDatum);
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.deleted", aboId);
        Instant ende = Instant.parse("2026-12-02T23:00:00Z");

        Instant ausfall = ende.plus(Duration.ofDays(100));
        String offen = nr("in");
        rechnung(offen, aboId, 0, BEZAHLT_ENDE, "open");
        meldeRechnung("invoice.payment_failed", offen, ausfall);
        meldeRechnung("invoice.payment_failed", offen, ausfall.plus(Duration.ofDays(5)));
        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(ende);
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
        assertThat(danach.getAusfallSeit()).isEqualTo(ausfall);

        abo.verlaengern(s.getId(), 1, "HAND-" + UUID.randomUUID(), null, ShopPayment.QUELLE_ADMIN);
        assertThat(frisch(s).getZahlungGesperrtAb()).isNull();
        assertThat(frisch(s).getAusfallSeit()).isNull();
    }

    @Test
    void zurueckgeholt_kuerzereFristBleibt() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        Shop mitDatum = frisch(s);
        mitDatum.setPaidUntil(LocalDate.of(2026, 12, 2));
        shops.save(mitDatum);
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.deleted", aboId);
        Instant ende = Instant.parse("2026-12-02T23:00:00Z");
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(ende);

        String abbuchung = nr("ch");
        stripe.antworten.put("/v1/charges/" + abbuchung,
                stripe.node("{\"id\":\"" + abbuchung + "\",\"customer\":\"" + kunde + "\"}"));
        melde("charge.dispute.created", "{\"id\":\"dp_4\",\"charge\":\"" + abbuchung + "\"}");
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(ende);
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
    }

    @Test
    void normalGekuendigt_undNeuAbgeschlossen_istSofortFrei() {
        String altesAbo = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(altesAbo, kunde, "active");
        abo(altesAbo, kunde, s, "canceled", "MONAT", JETZT);
        meldeAbo("customer.subscription.deleted", altesAbo);
        Shop beendet = frisch(s);
        assertThat(beendet.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);
        Instant spaeter = JETZT.plus(Duration.ofDays(10));
        assertThat(TarifPruefung.testVorbei(beendet, spaeter)).isTrue();

        String neuesAbo = abo(nr("sub"), kunde, s, "active", "MONAT", spaeter.plus(Duration.ofDays(30)));
        meldeAbo(nr("evt"), "customer.subscription.created", neuesAbo, spaeter);

        Shop neu = frisch(s);
        assertThat(neu.getZahlungGesperrtAb()).isNull();
        assertThat(neu.getZahlungSperrGrund()).isNull();
        assertThat(TarifPruefung.testVorbei(neu, spaeter)).isFalse();
    }

    @Test
    void sperreOhneGrund_ausAlterZeit_faelltMitNeuemAboWieBisher() {
        Shop s = laden();
        s.setZahlungGesperrtAb(JETZT.minus(Duration.ofDays(1)));
        shops.save(s);
        assertThat(frisch(s).getZahlungSperrGrund()).isNull();

        String aboId = abo(nr("sub"), nr("cus"), s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.created", aboId);

        assertThat(frisch(s).getZahlungGesperrtAb()).isNull();
    }

    @Test
    void vonHandVerlaengert_loeschtAuchDenGrund() {
        Shop s = laden();
        s.setZahlungGesperrtAb(JETZT.plus(Duration.ofDays(2)), Shop.SPERRE_AUSFALL);
        shops.save(s);
        abo.verlaengern(s.getId(), 1, "HAND-" + UUID.randomUUID(), null, ShopPayment.QUELLE_ADMIN);
        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isNull();
        assertThat(danach.getZahlungSperrGrund()).isNull();

        // Derselbe Weg wie im Admin-Panel (Testphase setzen): Frist weg, Grund weg.
        Shop admin = laden();
        admin.setZahlungGesperrtAb(JETZT.plus(Duration.ofDays(2)), Shop.SPERRE_AUSFALL);
        admin.setZahlungGesperrtAb(null);
        assertThat(admin.getZahlungSperrGrund()).isNull();
    }

    // ── Beendet ─────────────────────────────────────────────────────────

    @Test
    void beendet_sperrtNachDemBezahltenZeitraum_neuesAboHebtAuf_altesWirdIgnoriert() {
        String altesAbo = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(altesAbo, kunde, "active");
        Shop mitDatum = frisch(s);
        mitDatum.setPaidUntil(LocalDate.of(2026, 12, 31));
        shops.save(mitDatum);

        abo(altesAbo, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.deleted", altesAbo);

        Shop beendet = frisch(s);
        assertThat(beendet.zahlungStatus()).isEqualTo(Shop.ZAHLUNG_BEENDET);
        assertThat(beendet.hatLaufendesAbo()).isFalse();
        // Gesperrt ab 01.01.2027, 0 Uhr Berlin.
        assertThat(beendet.getZahlungGesperrtAb()).isEqualTo(Instant.parse("2026-12-31T23:00:00Z"));
        verify(mail).sendBetreiberHinweis(eq("betreiber@test.invalid"), anyString(), anyString());
        assertThat(gespeichert(s, "BEENDET")).isTrue();
        verify(mail, never()).sendZahlungMail(any(), any(), anyBoolean(), any(), any(), any());

        // Der Laden richtet die Zahlung neu ein.
        String neuesAbo = abo(nr("sub"), kunde, s, "trialing", "MONAT", Instant.parse("2026-12-31T23:00:00Z"));
        meldeAbo("customer.subscription.created", neuesAbo);
        Shop neu = frisch(s);
        assertThat(neu.getStripeSubscriptionId()).isEqualTo(neuesAbo);
        assertThat(neu.getZahlungGesperrtAb()).isNull();
        assertThat(neu.zahlungStatus()).isEqualTo(Shop.ZAHLUNG_EINGERICHTET);

        // Eine verspaetete Meldung zum alten Abo aendert nichts mehr.
        meldeAbo("customer.subscription.updated", altesAbo);
        Shop danach = frisch(s);
        assertThat(danach.getStripeSubscriptionId()).isEqualTo(neuesAbo);
        assertThat(danach.getStripeStatus()).isEqualTo("trialing");
    }

    @Test
    void beendet_ohneBezahltenZeitraum_sperrtNachSiebenTagen() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT);
        meldeAbo("customer.subscription.deleted", aboId);
        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(JETZT.plus(Duration.ofDays(7)));
        assertThat(TarifPruefung.testVorbei(danach, JETZT)).isFalse();
        assertThat(TarifPruefung.testVorbei(danach, JETZT.plus(Duration.ofDays(7)))).isTrue();
    }

    @Test
    void vertragsende_kuendigungZumPeriodenende_setztEs_neuesAboNimmtEsZurueck() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        Shop mitDatum = frisch(s);
        mitDatum.setPaidUntil(LocalDate.of(2027, 1, 31));
        shops.save(mitDatum);
        assertThat(frisch(s).getVertragEndeAm()).isNull();

        abo(aboId, kunde, s, "canceled", "MONAT", JETZT);
        meldeAbo("customer.subscription.deleted", aboId);
        Instant ende = LocalDate.of(2027, 2, 1).atStartOfDay(AboService.BERLIN).toInstant();
        assertThat(frisch(s).getVertragEndeAm()).isEqualTo(ende);

        String neues = abo(nr("sub"), kunde, s, "active", "MONAT", ende.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.created", neues);
        assertThat(frisch(s).getVertragEndeAm()).isNull();
        assertThat(frisch(s).getLoeschMailAm()).isNull();
    }

    @Test
    void vertragsende_spaeteMeldungNachAdminAufhebung_setztNichtsNeu() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        Shop mitDatum = frisch(s);
        mitDatum.setPaidUntil(LocalDate.of(2027, 1, 31));
        shops.save(mitDatum);
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT);
        meldeAbo("customer.subscription.deleted", aboId);
        assertThat(frisch(s).getVertragEndeAm()).isNotNull();

        // Der Admin hebt die Sperre auf (Testphase 0 Tage = bezahlt markiert).
        Shop frei = frisch(s);
        frei.setTestBis(null);
        frei.setZahlungGesperrtAb(null);
        shops.save(frei);

        // Spaete Meldung zum selben, schon beendeten Abo.
        meldeAbo(nr("evt"), "customer.subscription.updated", aboId, JETZT.plus(Duration.ofDays(2)));
        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isNull();
        assertThat(danach.getVertragEndeAm()).isNull();
    }

    @Test
    void vertragsende_kuendigungImGratismonat_keinVertragsende() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "trialing");
        Shop test = frisch(s);
        test.setTestBis(JETZT.plus(Duration.ofDays(10)));
        shops.save(test);
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT);
        meldeAbo("customer.subscription.deleted", aboId);
        assertThat(frisch(s).getVertragEndeAm()).isNull();
    }

    // ── Nachzahlung nach beendetem Abo ──────────────────────────────────
    // Gesehen im Stripe-Testmodus: die SEPA-Abbuchung platzt, Stripe beendet
    // das Abo nach dem letzten Versuch, und der Laden zahlt danach die offene
    // Rechnung im Kundenportal. Vorher blieb die Ausfall-Frist stehen und der
    // Laden waere trotz Zahlung gesperrt worden.

    /** Bezahlt bis 02.02.2027: gesperrt ab 03.02.2027, 0 Uhr Berlin. */
    static final Instant BEZAHLT_ENDE = Instant.parse("2027-02-02T23:00:00Z");

    /** Laden, dessen Abbuchung geplatzt ist: Abo past_due, Frist wegen Ausfall. */
    private Shop ausgefallen(String aboId, String kunde) {
        Shop s = eingerichtet(aboId, kunde, "active");
        Shop mitDatum = frisch(s);
        mitDatum.setPaidUntil(LocalDate.of(2026, 12, 2));
        shops.save(mitDatum);
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.updated", aboId);
        Shop offen = frisch(s);
        assertThat(offen.getZahlungGesperrtAb()).isEqualTo(JETZT.plus(Duration.ofDays(7)));
        assertThat(offen.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
        return offen;
    }

    @Test
    void nachzahlung_nachBeendetemAbo_hebtDenAusfallAuf_gesperrtErstNachDemBezahltenZeitraum() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = ausgefallen(aboId, kunde);
        String rechnungId = nr("in");
        rechnung(rechnungId, aboId, 0, JETZT.plus(Duration.ofDays(30)));
        meldeRechnung("invoice.payment_failed", rechnungId, JETZT.plus(Duration.ofSeconds(5)));
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo(nr("evt"), "customer.subscription.deleted", aboId, JETZT.plus(Duration.ofSeconds(6)));
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(JETZT.plus(Duration.ofDays(7)));
        // Abo beendet wegen Ausfall: kein Vertragsende, also keine Loeschung.
        assertThat(frisch(s).getVertragEndeAm()).isNull();

        // Der Laden zahlt die offene Rechnung mit neuer IBAN.
        rechnung(rechnungId, aboId, 5831, BEZAHLT_ENDE);
        meldeRechnung("invoice.paid", rechnungId, JETZT.plus(Duration.ofMinutes(8)));

        Shop bezahlt = frisch(s);
        assertThat(bezahlt.getPaidUntil()).isEqualTo(LocalDate.of(2027, 2, 2));
        assertThat(bezahlt.getStripeStatus()).isEqualTo("canceled");
        assertThat(bezahlt.getZahlungGesperrtAb()).isEqualTo(BEZAHLT_ENDE);
        assertThat(bezahlt.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);
        // Ausfall erledigt, Abo beendet: Vertragsende = Ende des bezahlten Zeitraums.
        assertThat(bezahlt.getVertragEndeAm()).isEqualTo(BEZAHLT_ENDE);
        assertThat(TarifPruefung.testVorbei(bezahlt, JETZT.plus(Duration.ofDays(9)))).isFalse();
        assertThat(TarifPruefung.testVorbei(bezahlt, BEZAHLT_ENDE)).isTrue();

        // Spaete oder doppelte Meldungen zum beendeten Abo bringen den Ausfall nicht zurueck.
        meldeAbo(nr("evt"), "customer.subscription.deleted", aboId, JETZT.plus(Duration.ofMinutes(9)));
        meldeAbo(nr("evt"), "customer.subscription.updated", aboId, JETZT.plus(Duration.ofMinutes(10)));
        Shop spaeter = frisch(s);
        assertThat(spaeter.getZahlungGesperrtAb()).isEqualTo(BEZAHLT_ENDE);
        assertThat(spaeter.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);

        // Der Ausfall ist erledigt: ein neues Abo hebt die Sperre auf wie nach normaler Kuendigung.
        String neuesAbo = abo(nr("sub"), kunde, s, "active", "MONAT", BEZAHLT_ENDE.plus(Duration.ofDays(30)));
        meldeAbo(nr("evt"), "customer.subscription.created", neuesAbo, JETZT.plus(Duration.ofDays(1)));
        assertThat(frisch(s).getZahlungGesperrtAb()).isNull();
    }

    @Test
    void nachzahlung_meldungAboBeendetKommtErstDanach_gleichesErgebnis() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = ausgefallen(aboId, kunde);
        clearInvocations(mail);

        // Bei Stripe ist das Abo schon beendet, die Meldung dazu kommt erst nach der Zahlung.
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        String rechnungId = nr("in");
        rechnung(rechnungId, aboId, 5831, BEZAHLT_ENDE);
        meldeRechnung("invoice.paid", rechnungId, JETZT.plus(Duration.ofMinutes(8)));

        Shop bezahlt = frisch(s);
        assertThat(bezahlt.getStripeStatus()).isEqualTo("canceled");
        assertThat(bezahlt.getZahlungGesperrtAb()).isEqualTo(BEZAHLT_ENDE);
        assertThat(bezahlt.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);
        // Die Mail "Abo beendet" an den Betreiber nennt schon das neue Datum.
        verify(mail).sendBetreiberHinweis(eq("betreiber@test.invalid"), anyString(),
                org.mockito.ArgumentMatchers.contains("03.02.2027"));

        meldeAbo(nr("evt"), "customer.subscription.deleted", aboId, JETZT.plus(Duration.ofMinutes(9)));
        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(BEZAHLT_ENDE);
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);
        verify(mail, times(1)).sendBetreiberHinweis(any(), any(), any());
    }

    @Test
    void nachzahlung_ueberNullEuro_nachBeendetemAbo_ausfallBleibt() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = ausgefallen(aboId, kunde);
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo(nr("evt"), "customer.subscription.deleted", aboId, JETZT.plus(Duration.ofSeconds(6)));

        String gratis = nr("in");
        rechnung(gratis, aboId, 0, BEZAHLT_ENDE);
        meldeRechnung("invoice.paid", gratis, JETZT.plus(Duration.ofMinutes(8)));

        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(JETZT.plus(Duration.ofDays(7)));
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
    }

    @Test
    void beendet_zahlungVerlaengertBezahltBis_sperreFolgtDemNeuenEnde() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        Shop mitDatum = frisch(s);
        mitDatum.setPaidUntil(LocalDate.of(2026, 12, 31));
        shops.save(mitDatum);
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.deleted", aboId);
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(Instant.parse("2026-12-31T23:00:00Z"));
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);

        // Eine letzte Rechnung wird noch bezahlt und verlaengert "bezahlt bis" auf den 31.01.2027.
        String rechnungId = nr("in");
        rechnung(rechnungId, aboId, 4900, Instant.parse("2027-01-31T23:00:00Z"));
        meldeRechnung("invoice.paid", rechnungId, JETZT.plus(Duration.ofDays(1)));

        Shop danach = frisch(s);
        assertThat(danach.getPaidUntil()).isEqualTo(LocalDate.of(2027, 1, 31));
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(Instant.parse("2027-01-31T23:00:00Z"));
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);
    }

    @Test
    void unbezahlt_istAusfall_undErstDieBezahlteRechnungHebtDieFristAuf() {
        // Stripe-Einstellung "alle Versuche fehlgeschlagen -> Abo als unbezahlt markieren".
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.updated", aboId);
        abo(aboId, kunde, s, "unpaid", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo(nr("evt"), "customer.subscription.updated", aboId, JETZT.plus(Duration.ofDays(3)));

        Instant frist = JETZT.plus(Duration.ofDays(7));
        Shop offen = frisch(s);
        assertThat(offen.getStripeStatus()).isEqualTo("unpaid");
        assertThat(offen.hatLaufendesAbo()).isTrue();
        assertThat(offen.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(offen.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
        assertThat(TarifPruefung.testVorbei(offen, frist)).isTrue();
        verify(mail, times(1)).sendZahlungMail(any(), any(), anyBoolean(), eq(EmailService.ZahlungMail.FEHLGESCHLAGEN), any(), any());

        // Stripe meldet das Abo wieder active, bevor die Rechnung als bezahlt gemeldet ist: Frist bleibt.
        abo(aboId, kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo(nr("evt"), "customer.subscription.updated", aboId, JETZT.plus(Duration.ofDays(8)));
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(frist);

        String rechnungId = nr("in");
        rechnung(rechnungId, aboId, 4900, JETZT.plus(Duration.ofDays(30)));
        meldeRechnung("invoice.paid", rechnungId, JETZT.plus(Duration.ofDays(8)));
        Shop frei = frisch(s);
        assertThat(frei.getZahlungGesperrtAb()).isNull();
        assertThat(frei.getZahlungSperrGrund()).isNull();
        assertThat(TarifPruefung.testVorbei(frei, JETZT.plus(Duration.ofDays(8)))).isFalse();
    }

    /** Rechnung mit Status, wie Stripe sie frisch liefert (paid, open, ...). */
    private void rechnung(String rechnungId, String aboId, long cent, Instant bis, String status) {
        stripe.antworten.put("/v1/invoices/" + rechnungId, stripe.node("{"
                + "\"id\":\"" + rechnungId + "\",\"subscription\":\"" + aboId + "\",\"amount_paid\":" + cent + ","
                + "\"status\":\"" + status + "\","
                + "\"lines\":{\"data\":[{\"period\":{\"start\":1,\"end\":" + bis.getEpochSecond() + "}}]}}"));
    }

    private void letzteRechnung(String aboId, String rechnungId) {
        ((com.fasterxml.jackson.databind.node.ObjectNode) stripe.antworten.get("/v1/subscriptions/" + aboId))
                .put("latest_invoice", rechnungId);
    }

    /** Ausfall, Abo beendet, offene Rechnung nachgezahlt: Frist ENDE am 03.02.2027. */
    private Shop nachgezahlt(String aboId, String kunde, String rechnungId) {
        Shop s = ausgefallen(aboId, kunde);
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo(nr("evt"), "customer.subscription.deleted", aboId, JETZT.plus(Duration.ofSeconds(6)));
        rechnung(rechnungId, aboId, 5831, BEZAHLT_ENDE, "paid");
        meldeRechnung("invoice.paid", rechnungId, JETZT.plus(Duration.ofMinutes(8)));
        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(BEZAHLT_ENDE);
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);
        return danach;
    }

    @Test
    void zurueckgeholt_nachDerNachzahlung_wiederSiebenTage_auchWennDieRechnungNochmalKommt() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        String rechnungId = nr("in");
        Shop s = nachgezahlt(aboId, kunde, rechnungId);

        // Der Laden holt genau diese Zahlung bei seiner Bank zurueck.
        Instant spaeter = JETZT.plus(Duration.ofDays(3));
        String abbuchung = nr("ch");
        stripe.antworten.put("/v1/charges/" + abbuchung,
                stripe.node("{\"id\":\"" + abbuchung + "\",\"customer\":\"" + kunde + "\"}"));
        melde(nr("evt"), "charge.dispute.created", "{\"id\":\"dp_5\",\"charge\":\"" + abbuchung + "\"}", spaeter);
        Instant frist = spaeter.plus(Duration.ofDays(7));
        Shop zurueck = frisch(s);
        assertThat(zurueck.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(zurueck.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);

        // Stripe meldet die schon gebuchte Rechnung noch einmal (neue Ereignis-Kennung): aendert nichts.
        meldeRechnung("invoice.paid", rechnungId, spaeter.plus(Duration.ofMinutes(1)));
        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
        assertThat(payments.findAll().stream().filter(p -> p.getShopId().equals(s.getId())
                && p.getReference().equals("STRIPE-" + rechnungId))).hasSize(1);
    }

    @Test
    void fehlschlag_verspaetetNachDerNachzahlung_bringtDenAusfallNichtZurueck() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        String rechnungId = nr("in");
        Shop s = nachgezahlt(aboId, kunde, rechnungId);
        clearInvocations(mail);

        // Die Meldung zum Fehlschlag kommt erst jetzt an; bei Stripe ist die Rechnung bezahlt.
        meldeRechnung("invoice.payment_failed", rechnungId, JETZT.plus(Duration.ofMinutes(9)));

        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(BEZAHLT_ENDE);
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);
        verify(mail, never()).sendZahlungMail(any(), any(), anyBoolean(), any(), any(), any());
    }

    @Test
    void bezahltGemeldet_waehrendStripeNochUnpaidZeigt_aboWiederActive_hebtDieFristAuf() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "unpaid", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.updated", aboId);
        Instant frist = JETZT.plus(Duration.ofDays(7));
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);

        // invoice.paid kommt an, der frische Abruf zeigt das Abo aber noch als unpaid.
        String rechnungId = nr("in");
        rechnung(rechnungId, aboId, 4900, JETZT.plus(Duration.ofDays(30)), "paid");
        meldeRechnung("invoice.paid", rechnungId, JETZT.plus(Duration.ofDays(2)));
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(frist);

        // Kurz danach: Abo wieder active, letzte Rechnung mit Geld bezahlt.
        abo(aboId, kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        letzteRechnung(aboId, rechnungId);
        meldeAbo(nr("evt"), "customer.subscription.updated", aboId, JETZT.plus(Duration.ofDays(2)).plusSeconds(5));
        Shop frei = frisch(s);
        assertThat(frei.getStripeStatus()).isEqualTo("active");
        assertThat(frei.getZahlungGesperrtAb()).isNull();
        assertThat(frei.getZahlungSperrGrund()).isNull();
    }

    @Test
    void aboWiederActive_letzteRechnungOhneGeld_fristBleibt() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.updated", aboId);
        Instant frist = JETZT.plus(Duration.ofDays(7));

        String gratis = nr("in");
        rechnung(gratis, aboId, 0, JETZT.plus(Duration.ofDays(30)), "paid");
        abo(aboId, kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        letzteRechnung(aboId, gratis);
        meldeAbo(nr("evt"), "customer.subscription.updated", aboId, JETZT.plus(Duration.ofDays(1)));

        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
    }

    // ── Rueckholung kommt vor der Meldung "bezahlt" derselben Zahlung ───
    // Stripe liefert Meldungen nicht in der richtigen Reihenfolge. Kam die
    // Rueckholung zuerst, hob die danach gemeldete, schon zurueckgeholte
    // Rechnung die Ausfall-Frist wieder auf.

    /** Feld an einer schon abgelegten Rechnung setzen (charge, payment_intent, ...). */
    private void rechnungsFeld(String rechnungId, String feld, String wert) {
        ((com.fasterxml.jackson.databind.node.ObjectNode) stripe.antworten.get("/v1/invoices/" + rechnungId))
                .put(feld, wert);
    }

    /** Abbuchung bei der Attrappe; angefochten = Lastschrift zurueckgeholt. */
    private void abbuchung(String chargeId, String kunde, boolean angefochten) {
        stripe.antworten.put("/v1/charges/" + chargeId, stripe.node("{\"id\":\"" + chargeId + "\","
                + "\"customer\":\"" + kunde + "\",\"disputed\":" + angefochten + ",\"refunded\":false}"));
    }

    private void zahlungsvorgang(String intentId, String chargeId) {
        stripe.antworten.put("/v1/payment_intents/" + intentId,
                stripe.node("{\"id\":\"" + intentId + "\",\"latest_charge\":\"" + chargeId + "\"}"));
    }

    private void zurueckholen(String chargeId, Instant jetzt) {
        melde(nr("evt"), "charge.dispute.created", "{\"id\":\"" + nr("dp") + "\",\"charge\":\"" + chargeId + "\"}", jetzt);
    }

    /** Abfragen fuer "Geld da?" - die Frage nach der IBAN der Zahlung danach (ZahlungsmittelAbgleich) zaehlt nicht. */
    private long abfragenDerAbbuchung() {
        return stripe.aufrufe.stream().filter(a -> !a.pfad().contains("expand[]=payment_method"))
                .filter(a -> a.pfad().startsWith("/v1/charges/")
                || a.pfad().startsWith("/v1/payment_intents/") || a.pfad().contains("expand[]=payments")).count();
    }

    @Test
    void rueckholungZuerst_dannBezahltGemeldet_fristBleibt_neueZahlungHebtSieAuf() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");

        // Abbuchung A wird zurueckgeholt; die Meldung dazu kommt vor invoice.paid A.
        String a = nr("in");
        String chA = nr("ch");
        rechnung(a, aboId, 4900, JETZT.plus(Duration.ofDays(30)), "paid");
        rechnungsFeld(a, "charge", chA);
        abbuchung(chA, kunde, true);
        zurueckholen(chA, JETZT);
        Instant frist = JETZT.plus(Duration.ofDays(7));
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);

        meldeRechnung("invoice.paid", a, JETZT.plus(Duration.ofMinutes(1)));
        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);

        // Gegenprobe: eine neue, nicht angefochtene Zahlung B hebt die Frist auf.
        String b = nr("in");
        String chB = nr("ch");
        rechnung(b, aboId, 4900, JETZT.plus(Duration.ofDays(60)), "paid");
        rechnungsFeld(b, "charge", chB);
        abbuchung(chB, kunde, false);
        meldeRechnung("invoice.paid", b, JETZT.plus(Duration.ofDays(2)));
        Shop frei = frisch(s);
        assertThat(frei.getZahlungGesperrtAb()).isNull();
        assertThat(frei.getZahlungSperrGrund()).isNull();
    }

    @Test
    void rueckholungZuerst_dannAboWiederActive_fristBleibt_neueZahlungHebtSieAuf() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.updated", aboId);
        Instant frist = JETZT.plus(Duration.ofDays(7));
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);

        // Der zweite Versuch geht durch (Rechnung A bezahlt, ueber payment_intent),
        // wird aber zurueckgeholt - die Rueckholung kommt vor subscription.updated.
        String a = nr("in");
        String piA = nr("pi");
        String chA = nr("ch");
        rechnung(a, aboId, 4900, JETZT.plus(Duration.ofDays(30)), "paid");
        rechnungsFeld(a, "payment_intent", piA);
        zahlungsvorgang(piA, chA);
        abbuchung(chA, kunde, true);
        zurueckholen(chA, JETZT.plus(Duration.ofDays(1)));

        abo(aboId, kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        letzteRechnung(aboId, a);
        meldeAbo(nr("evt"), "customer.subscription.updated", aboId, JETZT.plus(Duration.ofDays(1)).plusSeconds(5));
        Shop danach = frisch(s);
        assertThat(danach.getStripeStatus()).isEqualTo("active");
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);

        // Gegenprobe: wieder past_due, dann Rechnung B bezahlt - neue API-Form
        // (parent statt subscription, Zahlung nur ueber expand[]=payments).
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo(nr("evt"), "customer.subscription.updated", aboId, JETZT.plus(Duration.ofDays(2)));
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(frist);
        String b = nr("in");
        String piB = nr("pi");
        String chB = nr("ch");
        stripe.antworten.put("/v1/invoices/" + b, stripe.node("{\"id\":\"" + b + "\",\"status\":\"paid\","
                + "\"amount_paid\":4900,\"parent\":{\"subscription_details\":{\"subscription\":\"" + aboId + "\"}}}"));
        stripe.antworten.put("/v1/invoices/" + b + "?expand[]=payments", stripe.node("{\"id\":\"" + b + "\","
                + "\"payments\":{\"data\":[{\"status\":\"paid\",\"payment\":{\"type\":\"payment_intent\","
                + "\"payment_intent\":\"" + piB + "\"}}]}}"));
        zahlungsvorgang(piB, chB);
        abbuchung(chB, kunde, false);
        abo(aboId, kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        letzteRechnung(aboId, b);
        meldeAbo(nr("evt"), "customer.subscription.updated", aboId, JETZT.plus(Duration.ofDays(3)));
        Shop frei = frisch(s);
        assertThat(frei.getZahlungGesperrtAb()).isNull();
        assertThat(frei.getZahlungSperrGrund()).isNull();
    }

    @Test
    void rueckholungZuerst_dannNachzahlungNachBeendetemAbo_ausfallBleibt_neueZahlungBeendetIhn() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = ausgefallen(aboId, kunde);
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo(nr("evt"), "customer.subscription.deleted", aboId, JETZT.plus(Duration.ofSeconds(6)));
        Instant frist = JETZT.plus(Duration.ofDays(7));

        String a = nr("in");
        String chA = nr("ch");
        rechnung(a, aboId, 5831, BEZAHLT_ENDE, "paid");
        rechnungsFeld(a, "charge", chA);
        abbuchung(chA, kunde, true);
        zurueckholen(chA, JETZT.plus(Duration.ofMinutes(7)));
        meldeRechnung("invoice.paid", a, JETZT.plus(Duration.ofMinutes(8)));
        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);

        // Gegenprobe: neue, nicht angefochtene Zahlung B - gesperrt erst am Ende des bezahlten Zeitraums.
        String b = nr("in");
        String chB = nr("ch");
        rechnung(b, aboId, 5831, BEZAHLT_ENDE, "paid");
        rechnungsFeld(b, "charge", chB);
        abbuchung(chB, kunde, false);
        meldeRechnung("invoice.paid", b, JETZT.plus(Duration.ofMinutes(9)));
        Shop bezahlt = frisch(s);
        assertThat(bezahlt.getZahlungGesperrtAb()).isEqualTo(BEZAHLT_ENDE);
        assertThat(bezahlt.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);
    }

    @Test
    void ohneAusfallFrist_wirdDieAbbuchungNichtAbgefragt() {
        // Laufendes Abo, keine Frist: Rechnung bezahlt.
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        String a = nr("in");
        rechnung(a, aboId, 4900, JETZT.plus(Duration.ofDays(30)), "paid");
        rechnungsFeld(a, "charge", nr("ch"));
        rechnungsFeld(a, "payment_intent", nr("pi"));
        meldeRechnung("invoice.paid", a, JETZT);
        assertThat(frisch(s).getPaidUntil()).isNotNull();

        // Abo beendet, Frist wegen Ende: die letzte Rechnung wird noch bezahlt.
        Shop mitDatum = frisch(s);
        mitDatum.setPaidUntil(LocalDate.of(2026, 12, 31));
        shops.save(mitDatum);
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.deleted", aboId);
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);
        String b = nr("in");
        rechnung(b, aboId, 4900, Instant.parse("2027-01-31T23:00:00Z"), "paid");
        rechnungsFeld(b, "charge", nr("ch"));
        meldeRechnung("invoice.paid", b, JETZT.plus(Duration.ofDays(1)));
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(Instant.parse("2027-01-31T23:00:00Z"));

        assertThat(abfragenDerAbbuchung()).isZero();
    }

    @Test
    void abbuchungBeiStripeUnbekannt_fristBleibt_andererFehler_meldungWirdWiederholt() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.updated", aboId);
        Instant frist = JETZT.plus(Duration.ofDays(7));
        abo(aboId, kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));

        // 404 auf die Abbuchung: Frist bleibt.
        String a = nr("in");
        rechnung(a, aboId, 4900, JETZT.plus(Duration.ofDays(30)), "paid");
        rechnungsFeld(a, "charge", nr("ch"));
        meldeRechnung("invoice.paid", a, JETZT.plus(Duration.ofDays(1)));
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);

        // Stripe gestoert: die Meldung schlaegt fehl, nichts wird gebucht.
        String b = nr("in");
        String chB = nr("ch");
        rechnung(b, aboId, 4900, JETZT.plus(Duration.ofDays(60)), "paid");
        rechnungsFeld(b, "charge", chB);
        abbuchung(chB, kunde, false);
        stripe.fehlerBeimGet.put("/v1/charges/" + chB, new StripeFehler(500, "api_error", "kaputt"));
        String ereignis = nr("evt");
        String objekt = stripe.antworten.get("/v1/invoices/" + b).toString();
        assertThatThrownBy(() -> melde(ereignis, "invoice.paid", objekt, JETZT.plus(Duration.ofDays(2))))
                .isInstanceOf(StripeFehler.class);
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(payments.findByReference("STRIPE-" + b)).isEmpty();

        // Stripe stellt dasselbe Ereignis erneut zu: jetzt klappt es.
        stripe.fehlerBeimGet.clear();
        melde(ereignis, "invoice.paid", objekt, JETZT.plus(Duration.ofDays(2)).plusSeconds(30));
        assertThat(frisch(s).getZahlungGesperrtAb()).isNull();
        assertThat(payments.findByReference("STRIPE-" + b)).isPresent();
    }

    /** Laufendes Abo mit Ausfall-Frist (past_due, dann wieder active). */
    private Shop mitAusfallWiederActive(String aboId, String kunde) {
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.updated", aboId);
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
        abo(aboId, kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        return s;
    }

    @Test
    void abbuchungDauerhaftVerweigert_403_buchungGehtDurch_fristBleibt() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = mitAusfallWiederActive(aboId, kunde);
        Instant frist = JETZT.plus(Duration.ofDays(7));
        // Eingeschraenkter Schluessel: PaymentIntents duerfen nicht gelesen werden.
        String a = nr("in");
        String piA = nr("pi");
        rechnung(a, aboId, 4900, JETZT.plus(Duration.ofDays(30)), "paid");
        rechnungsFeld(a, "payment_intent", piA);
        zahlungsvorgang(piA, nr("ch"));
        stripe.fehlerBeimGet.put("/v1/payment_intents/" + piA,
                new StripeFehler(403, "permission_denied", "nicht erlaubt"));

        meldeRechnung("invoice.paid", a, JETZT.plus(Duration.ofDays(1)));

        assertThat(payments.findByReference("STRIPE-" + a)).isPresent();
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
    }

    @Test
    void abbuchungDauerhaftVerweigert_400_buchungGehtDurch_fristBleibt() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = mitAusfallWiederActive(aboId, kunde);
        Instant frist = JETZT.plus(Duration.ofDays(7));
        String a = nr("in");
        String chA = nr("ch");
        rechnung(a, aboId, 4900, JETZT.plus(Duration.ofDays(30)), "paid");
        rechnungsFeld(a, "charge", chA);
        abbuchung(chA, kunde, false);
        stripe.fehlerBeimGet.put("/v1/charges/" + chA,
                new StripeFehler(400, "parameter_invalid", "ungueltig"));

        meldeRechnung("invoice.paid", a, JETZT.plus(Duration.ofDays(1)));

        assertThat(payments.findByReference("STRIPE-" + a)).isPresent();
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
    }

    @Test
    void abbuchungErstattet_hebtDieFristNichtAuf() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = mitAusfallWiederActive(aboId, kunde);
        Instant frist = JETZT.plus(Duration.ofDays(7));
        String a = nr("in");
        String chA = nr("ch");
        rechnung(a, aboId, 4900, JETZT.plus(Duration.ofDays(30)), "paid");
        rechnungsFeld(a, "charge", chA);
        stripe.antworten.put("/v1/charges/" + chA, stripe.node("{\"id\":\"" + chA + "\",\"customer\":\"" + kunde
                + "\",\"disputed\":false,\"refunded\":true,\"amount_refunded\":4900}"));

        meldeRechnung("invoice.paid", a, JETZT.plus(Duration.ofDays(1)));

        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(frisch(s).getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
    }

    @Test
    void schonGebuchteRechnung_unterNeuerEreignisKennung_hebtDieAusfallFristNichtAuf() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        // Rechnung A (ohne Abbuchungs-Kennung) wird bezahlt und gebucht.
        String a = nr("in");
        rechnung(a, aboId, 4900, JETZT.plus(Duration.ofDays(30)), "paid");
        meldeRechnung("invoice.paid", a, JETZT);
        assertThat(frisch(s).getZahlungGesperrtAb()).isNull();

        // Danach wird sie zurueckgeholt.
        String ch = nr("ch");
        abbuchung(ch, kunde, true);
        zurueckholen(ch, JETZT.plus(Duration.ofDays(1)));
        Instant frist = JETZT.plus(Duration.ofDays(8));
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(frist);

        // Stripe meldet A noch einmal, mit neuer Ereignis-Kennung: schon gebucht, Frist bleibt.
        stripe.aufrufe.clear();
        meldeRechnung("invoice.paid", a, JETZT.plus(Duration.ofDays(1)).plusSeconds(10));
        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);
        assertThat(abfragenDerAbbuchung()).isZero();
        assertThat(payments.findAll().stream().filter(p -> p.getReference().equals("STRIPE-" + a))).hasSize(1);
    }

    @Test
    void gekuendigt_zumPeriodenende_wirdAngezeigt() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        stripe.antworten.put("/v1/subscriptions/" + aboId, stripe.node("{\"id\":\"" + aboId + "\","
                + "\"customer\":\"" + kunde + "\",\"status\":\"active\",\"metadata\":{\"shopId\":\"" + s.getId() + "\"},"
                + "\"cancel_at_period_end\":true,"
                + "\"items\":{\"data\":[{\"current_period_end\":" + JETZT.plus(Duration.ofDays(30)).getEpochSecond() + "}]}}"));
        meldeAbo("customer.subscription.updated", aboId);

        Shop danach = frisch(s);
        assertThat(danach.isStripeKuendigung()).isTrue();
        // Neue Form: das Periodenende steht an der Abo-Zeile.
        assertThat(danach.getStripePeriodeBis()).isEqualTo(JETZT.plus(Duration.ofDays(30)));
        // Die Zahlweise bleibt, auch wenn sie in dieser Meldung fehlt.
        assertThat(danach.getZahlweise()).isEqualTo("MONAT");
        var stand = TarifPruefung.stand(danach, 0, 0, true);
        assertThat(stand.zahlungGekuendigt()).isTrue();
        assertThat(stand.naechsteAbbuchung()).isNull();
        assertThat(stand.zahlungMoeglich()).isTrue();
    }

    @Test
    void unvollstaendigesAbo_zaehltWieEingerichtet_stattEinrichtenAnzubieten() {
        Shop s = laden();
        String aboId = abo(nr("sub"), nr("cus"), s, "incomplete", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.created", aboId);
        Shop danach = frisch(s);
        // Beide Aussagen muessen zusammenpassen: checkout lehnt ab, also bietet die App es nicht an.
        assertThat(danach.hatLaufendesAbo()).isTrue();
        assertThat(danach.zahlungStatus()).isEqualTo(Shop.ZAHLUNG_EINGERICHTET);
    }

    @Test
    void zahlenderLaden_wirdVonEinerTestphaseDesAdminsNichtGesperrt() {
        Shop s = eingerichtet(nr("sub"), nr("cus"), "active");
        s.setTestBis(JETZT.minus(Duration.ofDays(30)));
        assertThat(s.schonfristBis()).isNull();
        assertThat(TarifPruefung.testVorbei(s, JETZT)).isFalse();
    }

    @Test
    void kunde_wirdEinmalAngelegt_undAmFrischenLadenGespeichert() {
        Shop s = laden();
        String erster = buchung.kunde(s.getId());
        // In der Zwischenzeit aendert sich der Laden an anderer Stelle.
        Shop anders = frisch(s);
        anders.setMaxOrte(1);
        shops.save(anders);
        stripe.aufrufe.clear();
        assertThat(buchung.kunde(s.getId())).isEqualTo(erster);
        assertThat(stripe.letzter("POST", "/v1/customers")).isNull();
        assertThat(frisch(s).getMaxOrte()).isEqualTo(1);
        assertThat(frisch(s).getStripeCustomerId()).isEqualTo(erster);
    }

    // ── Fremdes ─────────────────────────────────────────────────────────

    @Test
    void aboEinesAnderenKunden_wirdNichtUebernommen() {
        Shop s = laden();
        s.setStripeCustomerId(nr("cus"));
        shops.save(s);
        String aboId = abo(nr("sub"), "cus_fremd", s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.created", aboId);
        assertThat(frisch(s).getStripeSubscriptionId()).isNull();
        assertThat(frisch(s).zahlungStatus()).isEqualTo(Shop.ZAHLUNG_OHNE);
    }

    @Test
    void unbekanntesAbo_undUnbekannterTyp_stoerenNicht() {
        melde("customer.subscription.updated", "{\"id\":\"sub_gibt_es_nicht\",\"customer\":\"cus_gibt_es_nicht\"}");
        melde("payment_intent.created", "{\"id\":\"pi_1\"}");
        melde("checkout.session.completed", "{\"id\":\"cs_2\",\"mode\":\"payment\"}");
    }

    // ── Signatur ────────────────────────────────────────────────────────

    @Test
    void falscheSignatur_wirdAbgelehnt() {
        byte[] text = "{\"id\":\"evt_x\",\"type\":\"invoice.paid\",\"data\":{\"object\":{}}}".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> zahlung.ereignis(text, "t=1,v1=" + "00".repeat(32), JETZT))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        assertThatThrownBy(() -> zahlung.ereignis(text, null, JETZT))
                .isInstanceOf(ResponseStatusException.class);
        // Richtige Signatur, aber zu alt.
        String alt = StripeSignatur.kopf(text, GEHEIM, JETZT.getEpochSecond() - 3600);
        assertThatThrownBy(() -> zahlung.ereignis(text, alt, JETZT))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(stripe.aufrufe).isEmpty();
    }

    @Test
    void endpunkt_ohneLogin_aberNurMitSignatur() throws Exception {
        byte[] text = "{\"id\":\"evt_http\",\"type\":\"payment_intent.created\",\"data\":{\"object\":{\"id\":\"pi_2\"}}}"
                .getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(post("/api/stripe/webhook").contentType(MediaType.APPLICATION_JSON).content(text))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/stripe/webhook").contentType(MediaType.APPLICATION_JSON).content(text)
                        .header("Stripe-Signature", "t=1,v1=abc"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/stripe/webhook").contentType(MediaType.APPLICATION_JSON).content(text)
                        .header("Stripe-Signature", StripeSignatur.kopf(text, GEHEIM, Instant.now().getEpochSecond())))
                .andExpect(status().isOk());
    }

    @Test
    void bezahlseite_nurMitLogin() throws Exception {
        mockMvc.perform(post("/api/shop/zahlung/checkout").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"zahlweise\":\"MONAT\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/shop/zahlung/portal"))
                .andExpect(status().isForbidden());
    }

    // ── Filialen ────────────────────────────────────────────────────────

    @Test
    void filialen_neueFiliale_kommtAlsZeileInsAbo() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        // Grundzeile mit abweichendem Betrag: beim Filialen-Abgleich bleibt sie trotzdem.
        aboMitZeilen(aboId, kunde, s, "active", "{\"id\":\"si_abo\",\"quantity\":1,"
                + "\"price\":{\"product\":\"stampit_abo\",\"unit_amount\":4500,"
                + "\"recurring\":{\"interval\":\"month\",\"interval_count\":1}}}");
        s.setMaxOrte(1);
        shops.save(s);
        stripe.aufrufe.clear();

        String hinweis = zahlung.filialenNachziehen(frisch(s));

        assertThat(hinweis).contains("angepasst");
        Map<String, String> f = stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder();
        assertThat(f).containsEntry("items[0][price_data][product]", "stampit_filiale")
                .containsEntry("items[0][price_data][unit_amount]", "2900")
                .containsEntry("items[0][price_data][recurring][interval]", "month")
                .containsEntry("items[0][quantity]", "1")
                .doesNotContainKey("items[0][id]")
                // Filialen: Stripe verrechnet den Unterschied anteilig (wie bisher).
                .doesNotContainKey("proration_behavior");
        // Die Zeile "Stampit" stimmt schon und bleibt unberuehrt.
        assertThat(f).doesNotContainValue("si_abo");
    }

    @Test
    void filialen_wegfallendeFiliale_wirdAusDemAboGeloescht() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        stripe.antworten.put("/v1/subscriptions/" + aboId, stripe.node("{\"id\":\"" + aboId + "\","
                + "\"customer\":\"" + kunde + "\",\"status\":\"active\",\"items\":{\"data\":["
                + "{\"id\":\"si_abo\",\"price\":{\"product\":\"stampit_abo\",\"unit_amount\":4900}},"
                + "{\"id\":\"si_filiale\",\"quantity\":1,\"price\":{\"product\":\"stampit_filiale\",\"unit_amount\":2900}}]}}"));
        stripe.aufrufe.clear();

        zahlung.filialenNachziehen(frisch(s));

        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder())
                .containsEntry("items[0][id]", "si_filiale")
                .containsEntry("items[0][deleted]", "true")
                .hasSize(2);
    }

    @Test
    void filialen_abDreiStandorten_nurEinHinweis_undOhneAboNichts() {
        Shop s = eingerichtet(nr("sub"), nr("cus"), "active");
        s.setMaxOrte(2);
        shops.save(s);
        stripe.aufrufe.clear();
        assertThat(zahlung.filialenNachziehen(frisch(s))).contains("von Hand");
        assertThat(stripe.aufrufe).isEmpty();

        Shop ohne = laden();
        ohne.setMaxOrte(1);
        assertThat(zahlung.filialenNachziehen(ohne)).isNull();
    }

    // ── Fester Preis ────────────────────────────────────────────────────

    /** Abo bei der Attrappe mit diesen Zeilen (JSON-Objekte, durch Komma getrennt). */
    private void aboMitZeilen(String aboId, String kunde, Shop shop, String status, String zeilen) {
        aboMitZeilen(aboId, kunde, shop, status, zeilen, "");
    }

    private void aboMitZeilen(String aboId, String kunde, Shop shop, String status, String zeilen, String mehr) {
        stripe.antworten.put("/v1/subscriptions/" + aboId, stripe.node("{"
                + "\"id\":\"" + aboId + "\",\"customer\":\"" + kunde + "\",\"status\":\"" + status + "\","
                + "\"metadata\":{\"shopId\":\"" + shop.getId() + "\",\"zahlweise\":\"MONAT\"},"
                + "\"current_period_end\":" + JETZT.plus(Duration.ofDays(30)).getEpochSecond() + ","
                + "\"cancel_at_period_end\":false" + mehr + ",\"items\":{\"data\":[" + zeilen + "]},"
                + SPEICHERN + "}"));
    }

    private static String zeile(String id, String produkt, int cent, String intervall, int anzahl, int menge) {
        return "{\"id\":\"" + id + "\",\"quantity\":" + menge + ",\"price\":{\"product\":\"" + produkt + "\","
                + "\"unit_amount\":" + cent + ",\"recurring\":{\"interval\":\"" + intervall + "\","
                + "\"interval_count\":" + anzahl + "}}}";
    }

    @Test
    void festerPreis_kannSelbstZahlen_eineZeile_ohneFilialen() {
        Shop s = laden();
        s.setFesterPreisCent(3900);
        s.setMaxOrte(1); // der feste Preis deckt die Filiale mit ab
        shops.save(s);
        assertThat(zahlung.moeglich(s)).isTrue();

        zahlung.checkout(s, Preis.Zahlweise.MONAT, JETZT);
        Map<String, String> f = stripe.letzter("POST", "/v1/checkout/sessions").felder();
        assertThat(f).containsEntry("line_items[0][price_data][product]", "stampit_abo")
                .containsEntry("line_items[0][price_data][unit_amount]", "3900")
                .containsEntry("line_items[0][price_data][recurring][interval]", "month")
                .containsEntry("line_items[0][quantity]", "1")
                .containsEntry("allow_promotion_codes", "true")
                .doesNotContainKey("line_items[1][quantity]");
    }

    @Test
    void festerPreis_jaehrlichUndZweiJahre_wieDerListenpreisAbgerundet() {
        Shop s = laden();
        s.setFesterPreisCent(3900);
        shops.save(s);
        // 39 Euro * 11/12 = 35,75 -> 35 Euro im Monat, 420 Euro im Jahr.
        zahlung.checkout(s, Preis.Zahlweise.JAHR, JETZT);
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .containsEntry("line_items[0][price_data][unit_amount]", "42000")
                .containsEntry("line_items[0][price_data][recurring][interval]", "year")
                .containsEntry("line_items[0][price_data][recurring][interval_count]", "1");
        // 39 Euro * 21/24 = 34,125 -> 34 Euro im Monat, 816 Euro fuer zwei Jahre.
        zahlung.checkout(s, Preis.Zahlweise.ZWEI_JAHRE, JETZT);
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .containsEntry("line_items[0][price_data][unit_amount]", "81600")
                .containsEntry("line_items[0][price_data][recurring][interval_count]", "2");
    }

    @Test
    void festerPreis_gesetzt_laufendesAbo_neuerPreisAbNaechsterAbbuchung_filialZeileFaelltWeg() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        s.setMaxOrte(1);
        shops.save(s);
        aboMitZeilen(aboId, kunde, s, "active",
                zeile("si_abo", "stampit_abo", 4900, "month", 1, 1) + ","
                        + zeile("si_fil", "stampit_filiale", 2900, "month", 1, 1));
        stripe.aufrufe.clear();

        Shop neu = frisch(s);
        neu.setFesterPreisCent(3900);
        String hinweis = zahlung.festpreisNachziehen(neu);

        assertThat(hinweis).contains("ab der nächsten Abbuchung");
        Map<String, String> f = stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder();
        assertThat(f).containsEntry("items[0][id]", "si_abo")
                .containsEntry("items[0][price_data][product]", "stampit_abo")
                .containsEntry("items[0][price_data][unit_amount]", "3900")
                .containsEntry("items[0][price_data][currency]", "eur")
                .containsEntry("items[0][price_data][recurring][interval]", "month")
                .containsEntry("items[1][id]", "si_fil")
                .containsEntry("items[1][deleted]", "true")
                .containsEntry("proration_behavior", "none");
        // Ein einziger Aufruf: nie ein halb umgestelltes Abo.
        assertThat(stripe.aufrufe.stream().filter(a -> a.methode().equals("POST") || a.methode().equals("DELETE")))
                .hasSize(1);
    }

    @Test
    void festerPreis_entfernt_zurueckAufListenpreis_mitFiliale_imTaktDesAbos() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        s.setMaxOrte(1);
        s.setFesterPreisCent(3900);
        shops.save(s);
        // Jaehrlich mit festem Preis: 420 Euro im Jahr.
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 42000, "year", 1, 1));
        stripe.aufrufe.clear();

        Shop neu = frisch(s);
        neu.setFesterPreisCent(null);
        String hinweis = zahlung.festpreisNachziehen(neu);

        assertThat(hinweis).contains("ab der nächsten Abbuchung");
        Map<String, String> f = stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder();
        assertThat(f).containsEntry("items[0][id]", "si_abo")
                .containsEntry("items[0][price_data][unit_amount]", "52800")
                .containsEntry("items[0][price_data][recurring][interval]", "year")
                .doesNotContainKey("items[1][id]")
                .containsEntry("items[1][price_data][product]", "stampit_filiale")
                .containsEntry("items[1][price_data][unit_amount]", "31200")
                .containsEntry("items[1][quantity]", "1")
                .containsEntry("proration_behavior", "none");
    }

    @Test
    void festerPreis_ohneLaufendesAbo_gleicherPreis_oderKette_keineAenderungBeiStripe() {
        // Ohne Abo: nichts bei Stripe.
        Shop ohne = laden();
        ohne.setFesterPreisCent(3900);
        assertThat(zahlung.festpreisNachziehen(ohne)).isNull();
        assertThat(stripe.aufrufe).isEmpty();

        // Abo hat schon den Preis: nichts zu tun.
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 3900, "month", 1, 1));
        stripe.aufrufe.clear();
        Shop gleich = frisch(s);
        gleich.setFesterPreisCent(3900);
        assertThat(zahlung.festpreisNachziehen(gleich)).isNull();
        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId)).isNull();

        // Kette ohne festen Preis = auf Anfrage: nur ein Hinweis, kein Aufruf.
        Shop kette = frisch(s);
        kette.setTarif(com.example.stemplekarte.model.Tarif.KETTE);
        kette.setFesterPreisCent(null);
        stripe.aufrufe.clear();
        assertThat(zahlung.festpreisNachziehen(kette)).contains("von Hand");
        assertThat(stripe.aufrufe).isEmpty();
    }

    @Test
    void festerPreis_unvollstaendigesAbo_nurHinweis() {
        Shop s = laden();
        String kunde = nr("cus");
        String aboId = abo(nr("sub"), kunde, s, "incomplete", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.created", aboId);
        stripe.aufrufe.clear();
        Shop neu = frisch(s);
        neu.setFesterPreisCent(3900);
        assertThat(zahlung.festpreisNachziehen(neu)).contains("von Hand");
        assertThat(stripe.aufrufe).isEmpty();
    }

    @Test
    void festerPreis_imTestmonat_trialing_wirdAuchUmgestellt() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "trialing");
        aboMitZeilen(aboId, kunde, s, "trialing", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));
        Shop neu = frisch(s);
        neu.setFesterPreisCent(2900);
        assertThat(zahlung.festpreisNachziehen(neu)).contains("ab der nächsten Abbuchung");
        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder())
                .containsEntry("items[0][price_data][unit_amount]", "2900")
                .containsEntry("proration_behavior", "none");
    }

    @Test
    void admin_festerPreis_stelltAboUm_undSagtAbWann() throws Exception {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));

        mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/preis")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                .user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"cent\":3900}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.festerPreisCent").value(3900))
                .andExpect(jsonPath("$.preisArt").value("FEST"))
                .andExpect(jsonPath("$.stripeHinweis").value(ZahlungService.AB_NAECHSTER_ABBUCHUNG));

        assertThat(frisch(s).getFesterPreisCent()).isEqualTo(3900);
        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder())
                .containsEntry("items[0][price_data][unit_amount]", "3900");
    }

    @Test
    void admin_festerPreis_stripeLehntAb_preisBleibtWieBisher() throws Exception {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        s.setFesterPreisCent(4500);
        shops.save(s);
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4500, "month", 1, 1));
        stripe.ablehnen.add("/v1/subscriptions/" + aboId);

        mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/preis")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                .user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"cent\":3900}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("bleibt wie bisher")));

        assertThat(frisch(s).getFesterPreisCent()).isEqualTo(4500);
    }

    @Test
    void admin_festerPreis_ohneZahlung_wieBisher_ohneHinweis() throws Exception {
        Shop s = laden();
        mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/preis")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                .user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"cent\":3900}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stripeHinweis").doesNotExist());
        assertThat(frisch(s).getFesterPreisCent()).isEqualTo(3900);
        assertThat(stripe.aufrufe).isEmpty();
    }

    @Test
    void filialen_beiFestemPreis_bleibtDasAboWieEsIst() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        s.setFesterPreisCent(3900);
        s.setMaxOrte(1);
        shops.save(s);
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 3900, "month", 1, 1));
        stripe.aufrufe.clear();
        assertThat(zahlung.filialenNachziehen(frisch(s))).isNull();
        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId)).isNull();
    }

    // ── Promo-Codes ─────────────────────────────────────────────────────

    @Test
    void promo_alteApi_rabattObjekt_codeTextWirdGeholt() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = laden();
        s.setStripeCustomerId(kunde);
        shops.save(s);
        aboMitZeilen(aboId, kunde, s, "active", "", ",\"discount\":{\"id\":\"di_1\","
                + "\"promotion_code\":\"promo_1\",\"coupon\":{\"id\":\"c_1\",\"name\":\"Herbst\"}},"
                + "\"discounts\":[\"di_1\"]");
        stripe.antworten.put("/v1/promotion_codes/promo_1", stripe.node("{\"id\":\"promo_1\",\"code\":\"HERBST20\"}"));

        meldeAbo("customer.subscription.created", aboId);

        Shop danach = frisch(s);
        assertThat(danach.getStripePromoId()).isEqualTo("promo_1");
        assertThat(danach.getStripePromoCode()).isEqualTo("HERBST20");

        // Naechste Meldung zum selben Code: kein neuer Abruf bei Stripe.
        stripe.aufrufe.clear();
        meldeAbo("customer.subscription.updated", aboId);
        assertThat(stripe.letzter("GET", "/v1/promotion_codes/promo_1")).isNull();
        assertThat(frisch(s).getStripePromoCode()).isEqualTo("HERBST20");

        // Rabatt abgelaufen, Stripe nimmt ihn vom Abo: der Code bleibt sichtbar.
        aboMitZeilen(aboId, kunde, s, "active", "", ",\"discount\":null,\"discounts\":[]");
        meldeAbo("customer.subscription.updated", aboId);
        assertThat(frisch(s).getStripePromoId()).isEqualTo("promo_1");
        assertThat(frisch(s).getStripePromoCode()).isEqualTo("HERBST20");

        // Ein neuer Rabatt ueberschreibt ihn.
        aboMitZeilen(aboId, kunde, s, "active", "", ",\"discount\":{\"id\":\"di_9\","
                + "\"promotion_code\":{\"id\":\"promo_9\",\"code\":\"TREUE\"}}");
        meldeAbo("customer.subscription.updated", aboId);
        assertThat(frisch(s).getStripePromoId()).isEqualTo("promo_9");
        assertThat(frisch(s).getStripePromoCode()).isEqualTo("TREUE");
    }

    @Test
    void promo_neueApi_nurKennungen_aboWirdMitExpandNachgeladen() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = laden();
        s.setStripeCustomerId(kunde);
        shops.save(s);
        aboMitZeilen(aboId, kunde, s, "active", "", ",\"discounts\":[\"di_2\"]");
        stripe.antworten.put("/v1/subscriptions/" + aboId + "?expand[]=discounts", stripe.node("{\"id\":\"" + aboId + "\","
                + "\"discounts\":[{\"id\":\"di_2\",\"promotion_code\":{\"id\":\"promo_2\",\"code\":\"WINTER\"},"
                + "\"source\":{\"coupon\":\"c_2\",\"type\":\"coupon\"}}]}"));

        meldeAbo("customer.subscription.created", aboId);

        assertThat(frisch(s).getStripePromoId()).isEqualTo("promo_2");
        assertThat(frisch(s).getStripePromoCode()).isEqualTo("WINTER");
    }

    @Test
    void promo_gutscheinOhneCode_zeigtDenNamen() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = laden();
        s.setStripeCustomerId(kunde);
        shops.save(s);
        aboMitZeilen(aboId, kunde, s, "active", "", ",\"discounts\":[{\"id\":\"di_3\",\"promotion_code\":null,"
                + "\"source\":{\"coupon\":{\"id\":\"c_3\",\"name\":\"Treue\"},\"type\":\"coupon\"}}]");

        meldeAbo("customer.subscription.created", aboId);

        assertThat(frisch(s).getStripePromoId()).isEqualTo("c_3");
        assertThat(frisch(s).getStripePromoCode()).isEqualTo("Treue");
    }

    @Test
    void promo_fehlerBeimNachladen_kipptDieBuchungNicht() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = laden();
        s.setStripeCustomerId(kunde);
        shops.save(s);
        // Promo-Code bei Stripe nicht abrufbar (Attrappe: 404), Expand ebenso.
        aboMitZeilen(aboId, kunde, s, "active", "", ",\"discount\":{\"id\":\"di_4\",\"promotion_code\":\"promo_4\"}");
        rechnung("in_promo", aboId, 4900, JETZT.plus(Duration.ofDays(30)));

        meldeAbo("customer.subscription.created", aboId);
        meldeRechnung("invoice.paid", "in_promo", JETZT);

        Shop danach = frisch(s);
        assertThat(danach.zahlungStatus()).isEqualTo(Shop.ZAHLUNG_EINGERICHTET);
        assertThat(danach.getPaidUntil()).isNotNull();
        // Ohne Text steht wenigstens die Kennung da.
        assertThat(danach.getStripePromoId()).isEqualTo("promo_4");
        assertThat(danach.getStripePromoCode()).isEqualTo("promo_4");

        // Nur Kennungen, Nachladen scheitert: Buchung laeuft trotzdem, Stand bleibt.
        aboMitZeilen(aboId, kunde, s, "past_due", "", ",\"discounts\":[\"di_5\"]");
        meldeAbo("customer.subscription.updated", aboId);
        assertThat(frisch(s).getStripeStatus()).isEqualTo("past_due");
        assertThat(frisch(s).getStripePromoId()).isEqualTo("promo_4");
    }

    @Test
    void admin_ladenListe_zeigtDenPromoCode() throws Exception {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = laden();
        s.setStripeCustomerId(kunde);
        shops.save(s);
        aboMitZeilen(aboId, kunde, s, "active", "", ",\"discount\":{\"id\":\"di_6\","
                + "\"promotion_code\":{\"id\":\"promo_6\",\"code\":\"START10\"}}");
        meldeAbo("customer.subscription.created", aboId);

        mockMvc.perform(get("/api/admin/shops")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                .user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + s.getId() + "')].promoCode").value("START10"));
    }

    // ── Nachbesserungen aus dem Review ──────────────────────────────────

    private static org.springframework.test.web.servlet.request.RequestPostProcessor admin() {
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                .user("admin").roles("ADMIN");
    }

    private org.springframework.test.web.servlet.ResultActions preisSetzen(Shop s, String cent) throws Exception {
        return mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/preis").with(admin())
                .contentType(MediaType.APPLICATION_JSON).content("{\"cent\":" + cent + "}"));
    }

    @Test
    void festerPreis_mitCent_monatlichCentgenau_jaehrlichAbgerundet() {
        Shop s = laden();
        s.setFesterPreisCent(3950);
        shops.save(s);
        zahlung.checkout(s, Preis.Zahlweise.MONAT, JETZT);
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .containsEntry("line_items[0][price_data][unit_amount]", "3950");
        // 39,50 * 11/12 = 36,20 -> 36 Euro im Monat, 432 Euro im Jahr.
        zahlung.checkout(s, Preis.Zahlweise.JAHR, JETZT);
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .containsEntry("line_items[0][price_data][unit_amount]", "43200");
        // 39,50 * 21/24 = 34,56 -> 34 Euro im Monat, 816 Euro fuer zwei Jahre.
        zahlung.checkout(s, Preis.Zahlweise.ZWEI_JAHRE, JETZT);
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .containsEntry("line_items[0][price_data][unit_amount]", "81600");
        var liste = TarifPruefung.stand(frisch(s), 0, 0).zahlweisen();
        assertThat(liste).extracting(TarifPruefung.ZahlweisePreis::monatCent).containsExactly(3950, 3600, 3400);
    }

    @Test
    void festerPreis_mitCent_abgleichImAbo_centgenau() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));
        Shop neu = frisch(s);
        neu.setFesterPreisCent(3950);
        zahlung.festpreisNachziehen(neu);
        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder())
                .containsEntry("items[0][price_data][unit_amount]", "3950");
    }

    @Test
    void bezahlseite_laeuftNachEinerHalbenStundeAb() {
        Shop s = laden();
        zahlung.checkout(s, Preis.Zahlweise.MONAT, JETZT);
        long ablauf = Long.parseLong(stripe.letzter("POST", "/v1/checkout/sessions").felder().get("expires_at"));
        // Stripe verlangt mindestens 30 Minuten, hoechstens 24 Stunden.
        assertThat(ablauf - JETZT.getEpochSecond()).isBetween(30 * 60L + 1, 24 * 3600L);
    }

    @Test
    void admin_festerPreis_unterEinemEuro_abgelehnt_nullUndEinEuroErlaubt() throws Exception {
        Shop s = laden();
        preisSetzen(s, "50").andExpect(status().isBadRequest());
        preisSetzen(s, "99").andExpect(status().isBadRequest());
        assertThat(frisch(s).getFesterPreisCent()).isNull();
        preisSetzen(s, "0").andExpect(status().isOk());
        assertThat(frisch(s).getFesterPreisCent()).isZero();
        preisSetzen(s, "100").andExpect(status().isOk());
        assertThat(frisch(s).getFesterPreisCent()).isEqualTo(100);
        preisSetzen(s, "null").andExpect(status().isOk());
        assertThat(frisch(s).getFesterPreisCent()).isNull();
    }

    @Test
    void admin_festerPreis_gleicherPreisNochmal_heiltFehlstandBeiStripe() throws Exception {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        s.setFesterPreisCent(3900);
        shops.save(s);
        // Bei Stripe steht noch der alte Preis.
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));
        stripe.aufrufe.clear();

        preisSetzen(s, "3900").andExpect(status().isOk())
                .andExpect(jsonPath("$.stripeHinweis").value(ZahlungService.AB_NAECHSTER_ABBUCHUNG));
        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder())
                .containsEntry("items[0][price_data][unit_amount]", "3900")
                .containsEntry("proration_behavior", "none");
    }

    @Test
    void admin_festerPreis_stripeNichtErreichbar_standUnklar() throws Exception {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));
        stripe.ablehnen.add("/v1/subscriptions/" + aboId);
        stripe.ablehnenMit = new StripeFehler(0, "nicht_erreichbar", "Stripe ist nicht erreichbar");

        preisSetzen(s, "3900").andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("Stripe nicht erreichbar, Stand unklar, bitte erneut speichern."));
        assertThat(frisch(s).getFesterPreisCent()).isNull();
    }

    @Test
    void admin_festerPreis_aenderungenWaehrendDesStripeAufrufs_gehenNichtVerloren() throws Exception {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));
        // Waehrend Stripe antwortet, kommt nebenher eine Meldung: Laden hat gekuendigt.
        stripe.beimPost = () -> {
            Shop nebenher = frisch(s);
            nebenher.setStripeAbo(aboId, "active", "MONAT", JETZT.plus(Duration.ofDays(30)), true);
            shops.save(nebenher);
        };

        preisSetzen(s, "3900").andExpect(status().isOk());

        Shop danach = frisch(s);
        assertThat(danach.getFesterPreisCent()).isEqualTo(3900);
        assertThat(danach.isStripeKuendigung()).isTrue();
    }

    // ── Sonderpreis 0 Euro beendet das Abo ─────────────────────────────
    // Inhaber 04.12.2026: vorher lief das Abo bei Stripe mit 0 EUR weiter, und
    // ein beendetes Abo haette den Laden nach dem bezahlten Zeitraum gesperrt.
    // Jetzt: Abo endet mit dem Zeitraum, der Laden bleibt dauerhaft frei.

    @Test
    void admin_festerPreisNull_laufendesAbo_endetMitDemZeitraum_ladenBleibtFrei() throws Exception {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));

        preisSetzen(s, "0").andExpect(status().isOk())
                .andExpect(jsonPath("$.stripeHinweis").value(org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("gekündigt und endet am 31.12.2026"),
                        org.hamcrest.Matchers.containsString("dauerhaft frei"))));
        Map<String, String> f = stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder();
        assertThat(f).containsEntry("cancel_at_period_end", "true")
                .containsEntry("metadata[stampit_ende]", "preis_null")
                .doesNotContainKey("items[0][price_data][unit_amount]");
        assertThat(frisch(s).getFesterPreisCent()).isZero();

        // Stripe meldet die Kuendigung, dann das Ende: keine Frist, keine Sperre, keine Mail an den Laden.
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1),
                ",\"cancel_at_period_end\":true");
        meldeAbo("customer.subscription.updated", aboId);
        assertThat(frisch(s).isStripeKuendigung()).isTrue();
        aboMitZeilen(aboId, kunde, s, "canceled", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));
        meldeAbo("customer.subscription.deleted", aboId);

        Shop danach = frisch(s);
        assertThat(danach.zahlungStatus()).isEqualTo(Shop.ZAHLUNG_BEENDET);
        assertThat(danach.getZahlungGesperrtAb()).isNull();
        assertThat(danach.schonfristBis()).isNull();
        assertThat(TarifPruefung.testVorbei(danach, JETZT.plus(Duration.ofDays(400)))).isFalse();
        assertThat(TarifPruefung.inSchonfrist(danach, JETZT.plus(Duration.ofDays(40)))).isFalse();
        assertThat(TarifPruefung.sperrGrund(danach)).isNull();
        verify(mail, never()).sendZahlungMail(any(), any(), anyBoolean(), any(), any(), any());
        assertThat(hinweisListe.findAll().stream().anyMatch(h -> s.getId().equals(h.getShopId())
                && "BEENDET".equals(h.getArt()) && h.getText().contains("Sonderpreis 0 €"))).isTrue();
        // Die App bietet nichts zum Bezahlen an.
        assertThat(zahlung.moeglich(danach)).isFalse();
        assertThat(TarifPruefung.stand(danach, 0, 0, false).zahlweisen()).isEmpty();
    }

    @Test
    void festerPreisNull_auchMitFristOderAbgelaufenerTestphase_nieGesperrt() {
        Shop s = laden();
        s.setTestBis(JETZT.minus(Duration.ofDays(30)));
        s.setZahlungGesperrtAb(JETZT.minus(Duration.ofDays(1)), Shop.SPERRE_AUSFALL);
        s.setFesterPreisCent(0);
        assertThat(TarifPruefung.testVorbei(s, JETZT)).isFalse();
        assertThat(TarifPruefung.inSchonfrist(s, JETZT)).isFalse();
        assertThat(TarifPruefung.sperrGrund(s)).isNull();
        // Mit Preis wieder: die alte Frist gilt.
        s.setFesterPreisCent(4900);
        assertThat(TarifPruefung.testVorbei(s, JETZT)).isTrue();
    }

    @Test
    void festerPreisNull_aboSchonGekuendigt_keinAufrufNurHinweis() throws Exception {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1),
                ",\"cancel_at_period_end\":true");
        stripe.aufrufe.clear();
        preisSetzen(s, "0").andExpect(status().isOk())
                .andExpect(jsonPath("$.stripeHinweis").value(org.hamcrest.Matchers.containsString("schon gekündigt")));
        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId)).isNull();
    }

    @Test
    void festerPreisNull_ohneAbo_nurHinweis_unvollstaendig_vonHand() throws Exception {
        Shop ohne = laden();
        preisSetzen(ohne, "0").andExpect(status().isOk())
                .andExpect(jsonPath("$.stripeHinweis").value(ZahlungService.KOSTENLOS_HINWEIS));
        assertThat(stripe.aufrufe).isEmpty();

        String aboId = nr("sub");
        Shop halb = eingerichtet(aboId, nr("cus"), "incomplete");
        stripe.aufrufe.clear();
        preisSetzen(halb, "0").andExpect(status().isOk())
                .andExpect(jsonPath("$.stripeHinweis").value(org.hamcrest.Matchers.containsString("von Hand kündigen")));
        // Nur die Frage nach offenen Bezahlseiten (Preis geaendert), am Abo nichts.
        assertThat(stripe.aufrufe).allMatch(a -> a.methode().equals("GET") && a.pfad().startsWith("/v1/checkout/sessions?"));
        assertThat(frisch(halb).getFesterPreisCent()).isZero();
    }

    @Test
    void festerPreisNull_stripeLehntAb_preisBleibt() throws Exception {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));
        stripe.ablehnen.add("/v1/subscriptions/" + aboId);
        preisSetzen(s, "0").andExpect(status().isBadGateway());
        assertThat(frisch(s).getFesterPreisCent()).isNull();
    }

    @Test
    void festerPreis_vonNullWiederHoch_aboLaeuftNoch_kuendigungZurueck_nurUnsere() throws Exception {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));
        preisSetzen(s, "0").andExpect(status().isOk());
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1),
                ",\"cancel_at_period_end\":true");
        ((com.fasterxml.jackson.databind.node.ObjectNode) stripe.antworten.get("/v1/subscriptions/" + aboId)
                .path("metadata")).put("stampit_ende", "preis_null");
        stripe.aufrufe.clear();

        preisSetzen(s, "3900").andExpect(status().isOk())
                .andExpect(jsonPath("$.stripeHinweis").value(org.hamcrest.Matchers.containsString("zurückgenommen")));
        List<Attrappe.Aufruf> posts = stripe.aufrufe.stream()
                .filter(a -> a.methode().equals("POST") && a.pfad().equals("/v1/subscriptions/" + aboId)).toList();
        assertThat(posts.get(0).felder()).containsEntry("cancel_at_period_end", "false")
                .containsEntry("metadata[stampit_ende]", "");
        assertThat(posts.get(1).felder()).containsEntry("items[0][price_data][unit_amount]", "3900");
        assertThat(frisch(s).getZahlungGesperrtAb()).isNull();

        // Hat der Laden selbst gekuendigt (kein Merker), bleibt die Kuendigung.
        String abo2 = nr("sub");
        String kunde2 = nr("cus");
        Shop t = eingerichtet(abo2, kunde2, "active");
        aboMitZeilen(abo2, kunde2, t, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));
        preisSetzen(t, "0").andExpect(status().isOk());
        aboMitZeilen(abo2, kunde2, t, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1),
                ",\"cancel_at_period_end\":true");
        stripe.aufrufe.clear();
        preisSetzen(t, "3900").andExpect(status().isOk());
        assertThat(stripe.aufrufe.stream().anyMatch(a -> a.methode().equals("POST")
                && "false".equals(a.felder().get("cancel_at_period_end")))).isFalse();
    }

    @Test
    void festerPreis_vonNullWiederHoch_aboBeendet_ladenRichtetNeuEin_mitFrist() throws Exception {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));
        preisSetzen(s, "0").andExpect(status().isOk());
        aboMitZeilen(aboId, kunde, s, "canceled", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));
        meldeAbo("customer.subscription.deleted", aboId);
        assertThat(frisch(s).getZahlungGesperrtAb()).isNull();
        stripe.aufrufe.clear();

        Instant vorher = Instant.now();
        preisSetzen(s, "4900").andExpect(status().isOk())
                .andExpect(jsonPath("$.stripeHinweis").value(org.hamcrest.Matchers.containsString("„Dein Preis“ neu ein")));
        // Kein Abo bei Stripe angelegt.
        assertThat(stripe.aufrufe.stream().filter(a -> a.methode().equals("POST"))).isEmpty();

        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isAfter(vorher.plus(Duration.ofDays(7)).minusSeconds(5))
                .isBefore(Instant.now().plus(Duration.ofDays(7)).plusSeconds(5));
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_PREIS);
        // Preisaenderung durch den Admin ist keine Kuendigung: kein Vertragsende.
        assertThat(danach.getVertragEndeAm()).isNull();
        assertThat(TarifPruefung.inSchonfrist(danach, Instant.now())).isTrue();
        assertThat(TarifPruefung.sperrGrund(danach)).isEqualTo(TarifPruefung.GRUND_ZAHLUNG);
        // Die App bietet "Zahlung einrichten" an, die Bezahlseite bucht sofort ab.
        assertThat(zahlung.moeglich(danach)).isTrue();
        TarifPruefung.Stand stand = TarifPruefung.stand(danach, 0, 0, zahlung.moeglich(danach));
        assertThat(stand.zahlungStatus()).isEqualTo(Shop.ZAHLUNG_BEENDET);
        assertThat(stand.zahlweisen()).isNotEmpty();
        zahlung.checkout(danach, Preis.Zahlweise.MONAT, Instant.now());
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder())
                .doesNotContainKey("subscription_data[trial_end]");
        // Neues Abo eingerichtet: Frist faellt (Grund ENDE, nicht Ausfall).
        String neu = nr("sub");
        abo(neu, kunde, danach, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.created", neu);
        assertThat(frisch(s).getZahlungGesperrtAb()).isNull();
    }

    // Review-Fund: von 0 EUR wieder hoch wurde der Laden SOFORT gesperrt, wenn
    // aus der Zeit davor eine abgelaufene Testphase oder eine in der 0-Euro-
    // Zeit gesetzte, inzwischen abgelaufene Frist stehen blieb
    // (schonfristBis nimmt das Frueheste).

    private static String tag(Instant t) {
        return java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")
                .withZone(java.time.ZoneId.of("Europe/Berlin")).format(t);
    }

    /** Nach dem Hochsetzen: nicht gesperrt, Frist ~7 Tage, Meldung nennt genau dieses Datum. */
    private Shop hochgesetztNichtGesperrt(Shop s, String grund) throws Exception {
        Instant vorher = Instant.now();
        String antwort = preisSetzen(s, "4900").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        Shop danach = frisch(s);
        Instant jetzt = Instant.now();
        assertThat(TarifPruefung.testVorbei(danach, jetzt)).isFalse();
        assertThat(TarifPruefung.inSchonfrist(danach, jetzt)).isTrue();
        assertThat(danach.schonfristBis()).isAfter(vorher.plus(Duration.ofDays(7)).minusSeconds(5))
                .isBefore(jetzt.plus(Duration.ofDays(7)).plusSeconds(5));
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(grund);
        assertThat(antwort).contains("ab dem " + tag(danach.schonfristBis()) + " gesperrt");
        assertThat(TarifPruefung.testVorbei(danach, danach.schonfristBis())).isTrue();
        return danach;
    }

    @Test
    void vonNullHoch_abgelaufeneTestphase_nichtSofortGesperrt() throws Exception {
        // Neuer Laden ohne Gratis-Monat (testBis = Anlage), dann 0 EUR, Wochen spaeter wieder 49 EUR.
        Shop s = laden();
        s.setTestBis(Instant.now().minus(Duration.ofDays(20)));
        shops.save(s);
        preisSetzen(s, "0").andExpect(status().isOk());
        assertThat(TarifPruefung.testVorbei(frisch(s), Instant.now())).isFalse();

        Shop danach = hochgesetztNichtGesperrt(s, Shop.SPERRE_PREIS);
        assertThat(danach.getTestBis()).isNull();
    }

    @Test
    void vonNullHoch_aboImTestmonatAufNullGesetzt_nichtSofortGesperrt() throws Exception {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = laden();
        s.setTestBis(Instant.now().minus(Duration.ofDays(3)));
        s.setStripeCustomerId(kunde);
        shops.save(s);
        abo(aboId, kunde, s, "trialing", "MONAT", Instant.now().minus(Duration.ofDays(3)));
        meldeAbo("customer.subscription.created", aboId);
        assertThat(frisch(s).getTestBis()).isNotNull(); // faellt erst bei active
        preisSetzen(s, "0").andExpect(status().isOk());
        abo(aboId, kunde, s, "canceled", "MONAT", Instant.now().minus(Duration.ofDays(3)));
        meldeAbo("customer.subscription.deleted", aboId);

        hochgesetztNichtGesperrt(s, Shop.SPERRE_PREIS);
    }

    @Test
    void vonNullHoch_aboNochIncomplete_laeuftDannAb_nichtSofortGesperrt() throws Exception {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = laden();
        s.setTestBis(Instant.now().minus(Duration.ofDays(20)));
        s.setFesterPreisCent(0);
        s.setStripeCustomerId(kunde);
        shops.save(s);
        abo(aboId, kunde, s, "incomplete", "MONAT", Instant.now().plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.created", aboId);
        assertThat(frisch(s).hatLaufendesAbo()).isTrue();

        preisSetzen(s, "4900").andExpect(status().isOk());
        assertThat(frisch(s).getTestBis()).isNull();

        // Die erste Abbuchung kommt nie zustande: Stripe beendet das Abo.
        abo(aboId, kunde, s, "incomplete_expired", "MONAT", Instant.now().plus(Duration.ofDays(30)));
        meldeAbo(nr("evt"), "customer.subscription.updated", aboId, Instant.now());
        Shop danach = frisch(s);
        Instant jetzt = Instant.now();
        assertThat(TarifPruefung.testVorbei(danach, jetzt)).isFalse();
        assertThat(danach.schonfristBis()).isAfter(jetzt.plus(Duration.ofDays(6)));
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_ENDE);
    }

    @Test
    void vonNullHoch_fehlschlagInDerNullEuroZeit_abgelaufeneFrist_nichtSofortGesperrt() throws Exception {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));
        preisSetzen(s, "0").andExpect(status().isOk());

        // Die letzte Abbuchung platzt in der 0-Euro-Zeit: Frist wegen Ausfall, sperrt aber nicht.
        Instant damals = Instant.now().minus(Duration.ofDays(20));
        String rechnungId = nr("in");
        rechnung(rechnungId, aboId, 0, damals.plus(Duration.ofDays(30)));
        abo(aboId, kunde, s, "past_due", "MONAT", damals.plus(Duration.ofDays(30)));
        meldeRechnung("invoice.payment_failed", rechnungId, damals);
        Shop nullZeit = frisch(s);
        assertThat(nullZeit.sperreWegenAusfall()).isTrue();
        assertThat(nullZeit.getZahlungGesperrtAb()).isBefore(Instant.now());
        assertThat(TarifPruefung.testVorbei(nullZeit, Instant.now())).isFalse();
        abo(aboId, kunde, s, "canceled", "MONAT", damals.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.deleted", aboId);

        // Grund bleibt Ausfall (faellt nur mit Geld), aber 7 Tage ab jetzt.
        hochgesetztNichtGesperrt(s, Shop.SPERRE_AUSFALL);
    }

    /** AGB § 5 Abs. 4 (Rechtspruefung Frage 11): kein Abo wird nachtraeglich auf einen anderen Preis umgestellt. */
    private boolean aboUmgestellt(String aboId) {
        return stripe.aufrufe.stream().anyMatch(a -> a.methode().equals("POST")
                && a.pfad().equals("/v1/subscriptions/" + aboId)
                && a.felder().keySet().stream().anyMatch(k -> k.startsWith("items[")));
    }

    @Test
    void neuesAbo_zumAltenPreis_bleibtBeimPreisDerBezahlseite_betreiberBekommtHinweis() {
        // Bezahlseite mit 49 Euro geoeffnet, dann setzt der Admin 39 Euro fest.
        Shop s = laden();
        String kunde = nr("cus");
        s.setStripeCustomerId(kunde);
        s.setFesterPreisCent(3900);
        shops.save(s);
        String aboId = nr("sub");
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));

        meldeAbo("customer.subscription.created", aboId);

        assertThat(frisch(s).zahlungStatus()).isEqualTo(Shop.ZAHLUNG_EINGERICHTET);
        assertThat(aboUmgestellt(aboId)).isFalse();
        assertThat(hinweisListe.findAll()).anyMatch(h -> s.getId().equals(h.getShopId())
                && "PREIS_ABGLEICH".equals(h.getArt()) && h.getText().contains("AGB § 5 Abs. 4"));

        // Preis stimmt: kein Aufruf, kein Hinweis.
        Shop t = laden();
        String kunde2 = nr("cus");
        t.setStripeCustomerId(kunde2);
        shops.save(t);
        String abo2 = nr("sub");
        aboMitZeilen(abo2, kunde2, t, "active", zeile("si_abo2", "stampit_abo", 4900, "month", 1, 1));
        meldeAbo("customer.subscription.created", abo2);
        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + abo2)).isNull();
        assertThat(hinweisListe.findAll()).noneMatch(h -> t.getId().equals(h.getShopId()));
    }

    @Test
    void neuesAbo_pruefungScheitertAnStripe_betreiberBekommtHinweis_nichtsUmgestellt() {
        String aboId = nr("sub");
        Shop s = eingerichtet(aboId, nr("cus"), "active");
        stripe.fehlerBeimGet.put("/v1/subscriptions/" + aboId, new StripeFehler(500, "api_error", "kaputt"));
        stripe.aufrufe.clear();

        zahlung.neuesAboPruefen(s.getId());

        assertThat(aboUmgestellt(aboId)).isFalse();
        assertThat(hinweisListe.findAll()).anyMatch(h -> s.getId().equals(h.getShopId())
                && "PREIS_ABGLEICH".equals(h.getArt()) && h.getText().contains("nicht prüfen"));
    }

    @Test
    void neuesAbo_mitFilialen_neuerFilialeNichtNachgezogen() {
        // Bezahlseite ohne Filialen, inzwischen hat der Admin eine weitere Filiale erlaubt.
        Shop s = laden();
        String kunde = nr("cus");
        s.setStripeCustomerId(kunde);
        s.setMaxOrte(1);
        shops.save(s);
        org.junit.jupiter.api.Assumptions.assumeTrue(ZahlungService.weitereFilialen(s) > 0);
        String aboId = nr("sub");
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_abo", "stampit_abo", 4900, "month", 1, 1));

        meldeAbo("customer.subscription.created", aboId);

        assertThat(aboUmgestellt(aboId)).isFalse();
        assertThat(frisch(s).zahlungStatus()).isEqualTo(Shop.ZAHLUNG_EINGERICHTET);
    }

    private void offeneSitzungen(String kunde, String... ids) {
        StringBuilder d = new StringBuilder();
        for (String id : ids) d.append(d.length() == 0 ? "" : ",").append("{\"id\":\"").append(id).append("\"}");
        stripe.antworten.put("/v1/checkout/sessions?customer=" + kunde + "&status=open&limit=100",
                stripe.node("{\"data\":[" + d + "]}"));
    }

    @Test
    void preisGeaendert_offeneBezahlseiteEndetSofort() throws Exception {
        Shop s = laden();
        String kunde = nr("cus");
        s.setStripeCustomerId(kunde);
        shops.save(s);
        offeneSitzungen(kunde, "cs_offen_1", "cs_offen_2");

        preisSetzen(s, "3900").andExpect(status().isOk())
                .andExpect(jsonPath("$.stripeHinweis").value(org.hamcrest.Matchers.containsString("Bezahlseite")));

        assertThat(stripe.letzter("POST", "/v1/checkout/sessions/cs_offen_1/expire")).isNotNull();
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions/cs_offen_2/expire")).isNotNull();

        // Gleicher Preis nochmal gespeichert: keine Abfrage bei Stripe.
        stripe.aufrufe.clear();
        preisSetzen(s, "3900").andExpect(status().isOk());
        assertThat(stripe.aufrufe).noneMatch(a -> a.pfad().startsWith("/v1/checkout/sessions"));
    }

    @Test
    void preisGeaendert_ohneStripeKunde_keineAbfrage() throws Exception {
        Shop s = laden();
        preisSetzen(s, "3900").andExpect(status().isOk());
        assertThat(stripe.aufrufe).noneMatch(a -> a.pfad().startsWith("/v1/checkout/sessions"));
    }

    @Test
    void preisGeaendert_stripeAntwortetNicht_hinweisAnDenAdmin_preisGespeichert() throws Exception {
        Shop s = laden();
        String kunde = nr("cus");
        s.setStripeCustomerId(kunde);
        shops.save(s);
        stripe.fehlerBeimGet.put("/v1/checkout/sessions?customer=" + kunde + "&status=open&limit=100",
                new StripeFehler(500, "api_error", "kaputt"));

        preisSetzen(s, "3900").andExpect(status().isOk())
                .andExpect(jsonPath("$.stripeHinweis").value(org.hamcrest.Matchers.containsString("nicht sicher beenden")));
        assertThat(frisch(s).getFesterPreisCent()).isEqualTo(3900);
    }

    @Test
    void filialenOderTarifGeaendert_offeneBezahlseiteEndet() throws Exception {
        Shop s = laden();
        String kunde = nr("cus");
        s.setStripeCustomerId(kunde);
        shops.save(s);
        offeneSitzungen(kunde, "cs_filiale");

        // Eine weitere Filiale: 49 Euro werden 49 + 29 Euro.
        mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/max-orte").with(admin())
                .contentType(MediaType.APPLICATION_JSON).content("{\"max\":1}")).andExpect(status().isOk());
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions/cs_filiale/expire")).isNotNull();

        // Dieselbe Zahl nochmal: Preis gleich, keine Abfrage.
        stripe.aufrufe.clear();
        mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/max-orte").with(admin())
                .contentType(MediaType.APPLICATION_JSON).content("{\"max\":1}")).andExpect(status().isOk());
        assertThat(stripe.aufrufe).noneMatch(a -> a.pfad().startsWith("/v1/checkout/sessions"));

        // Kette: Preis auf Anfrage.

        stripe.aufrufe.clear();
        offeneSitzungen(kunde, "cs_kette");
        mockMvc.perform(post("/api/admin/shops/" + s.getId() + "/tarif").with(admin())
                .contentType(MediaType.APPLICATION_JSON).content("{\"tarif\":\"KETTE\"}")).andExpect(status().isOk());
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions/cs_kette/expire")).isNotNull();
    }

    @Test
    void promo_ueberlangeKennung_wirdGekuerzt_buchungLaeuft() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = laden();
        s.setStripeCustomerId(kunde);
        shops.save(s);
        String lang = "gutschein_" + "x".repeat(120);
        aboMitZeilen(aboId, kunde, s, "active", "", ",\"discount\":{\"id\":\"di_7\",\"promotion_code\":null,"
                + "\"coupon\":{\"id\":\"" + lang + "\",\"name\":null}}");

        meldeAbo("customer.subscription.created", aboId);

        Shop danach = frisch(s);
        assertThat(danach.zahlungStatus()).isEqualTo(Shop.ZAHLUNG_EINGERICHTET);
        assertThat(danach.getStripePromoId()).hasSize(64).isEqualTo(lang.substring(0, 64));
        assertThat(danach.getStripePromoCode()).hasSize(100);
    }

    // ── IBAN der Nachzahlung ────────────────────────────────────────────
    //
    // Fehler: Eine Abbuchung platzt (falsche IBAN), der Laden zahlt die offene
    // Rechnung auf der Rechnungsseite von Stripe mit einer neuen IBAN. Die
    // Rechnung war bezahlt, am Abo blieb aber die alte IBAN - die naechste
    // Abbuchung platzte wieder. Jetzt bekommt jedes Abo on_subscription, und
    // nach jeder bezahlten Rechnung wird die IBAN der Zahlung zum Standard.

    private static final long ALT = 1_700_000_000L;
    private static final long NEU = 1_760_000_000L;
    private static final String PFAD_ABO_MIT_IBAN =
            "?expand[]=default_payment_method&expand[]=customer.invoice_settings.default_payment_method";

    /** Das Abo, wie ZahlungsmittelAbgleich es holt: Standard-IBAN und Stripe-Kunde als Objekte. */
    private void aboMitIban(String aboId, String kunde, String status, String standard, long standardSeit,
                            String kundeStandard, boolean speichern) {
        aboMitIban(aboId, kunde, status, standard, standardSeit, kundeStandard,
                kundeStandard != null && kundeStandard.equals(standard) ? standardSeit : ALT, speichern);
    }

    private void aboMitIban(String aboId, String kunde, String status, String standard, long standardSeit,
                            String kundeStandard, long kundeStandardSeit, boolean speichern) {
        stripe.antworten.put("/v1/subscriptions/" + aboId + PFAD_ABO_MIT_IBAN, stripe.node("{"
                + "\"id\":\"" + aboId + "\",\"status\":\"" + status + "\","
                + "\"default_payment_method\":" + (standard == null ? "null"
                        : "{\"id\":\"" + standard + "\",\"created\":" + standardSeit + "}") + ","
                + "\"customer\":{\"id\":\"" + kunde + "\",\"invoice_settings\":{\"default_payment_method\":"
                + (kundeStandard == null ? "null"
                        : "{\"id\":\"" + kundeStandard + "\",\"created\":" + kundeStandardSeit + "}") + "}}"
                + (speichern ? "," + SPEICHERN : "") + "}"));
    }

    /** Erfolgreicher Zahlungsvorgang mit dieser IBAN; kundeDerIban null = nicht beim Kunden gespeichert. */
    private void bezahltMit(String intentId, String iban, String kundeDerIban, long seit, String mandat) {
        bezahltMit(intentId, iban, "sepa_debit", "succeeded", kundeDerIban, seit, mandat);
    }

    private void bezahltMit(String intentId, String iban, String art, String status, String kundeDerIban, long seit,
                            String mandat) {
        stripe.antworten.put(PFAD_ZAHLUNGSVORGANG.apply(intentId),
                stripe.node("{\"id\":\"" + intentId + "\",\"status\":\"" + status + "\","
                        + "\"payment_method\":{\"id\":\"" + iban + "\",\"type\":\"" + art + "\",\"created\":" + seit
                        + ",\"customer\":" + (kundeDerIban == null ? "null" : "\"" + kundeDerIban + "\"") + "},"
                        + "\"latest_charge\":{\"id\":\"" + nr("ch") + "\",\"payment_method_details\":{\"sepa_debit\":"
                        + "{\"mandate\":" + (mandat == null ? "null" : "\"" + mandat + "\"") + "}}}}"));
    }

    private static final java.util.function.Function<String, String> PFAD_ZAHLUNGSVORGANG =
            id -> "/v1/payment_intents/" + id + "?expand[]=payment_method&expand[]=latest_charge";

    private void mandat(String id, String status, String typ) {
        stripe.antworten.put("/v1/mandates/" + id, stripe.node("{\"id\":\"" + id + "\",\"status\":\"" + status
                + "\",\"type\":\"" + typ + "\"}"));
    }

    /**
     * Abbuchung geplatzt, dann die Rechnung nachgezahlt; Stripe meldet
     * invoice.paid mit dem Zahlungsvorgang intentId. Gibt den Laden zurueck.
     */
    private Shop geplatztUndNachgezahlt(String aboId, String kunde, String rechnungId, String intentId) {
        Shop s = eingerichtet(aboId, kunde, "active");
        rechnung(rechnungId, aboId, 0, JETZT.plus(Duration.ofDays(30)));
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeRechnung("invoice.payment_failed", rechnungId, JETZT);
        assertThat(frisch(s).getZahlungGesperrtAb()).isNotNull();
        abo(aboId, kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        rechnung(rechnungId, aboId, 4900, JETZT.plus(Duration.ofDays(30)), "paid");
        rechnungsFeld(rechnungId, "payment_intent", intentId);
        // Das Geld ist da (Pruefung in ZahlungBuchung.geldDa).
        String ch = nr("ch");
        zahlungsvorgang(intentId, ch);
        abbuchung(ch, kunde, false);
        stripe.aufrufe.clear();
        meldeRechnung("invoice.paid", rechnungId, JETZT.plus(Duration.ofDays(2)));
        return frisch(s);
    }

    private long posts(String pfad) {
        return stripe.aufrufe.stream().filter(a -> a.methode().equals("POST") && a.pfad().equals(pfad)).count();
    }

    @Test
    void nachzahlung_mitNeuerIban_wirdStandardAmAbo_undBeimKunden() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        String rechnungId = nr("in");
        String pi = nr("pi");
        bezahltMit(pi, "pm_neu", kunde, NEU, "mandate_neu");
        mandat("mandate_neu", "active", "multi_use");
        aboMitIban(aboId, kunde, "active", "pm_alt", ALT, "pm_alt", true);

        Shop s = geplatztUndNachgezahlt(aboId, kunde, rechnungId, pi);

        assertThat(s.getZahlungGesperrtAb()).isNull();
        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder())
                .containsExactly(Map.entry("default_payment_method", "pm_neu"));
        assertThat(stripe.letzter("POST", "/v1/customers/" + kunde).felder())
                .containsExactly(Map.entry("invoice_settings[default_payment_method]", "pm_neu"));
        assertThat(gespeichert(s, "ZAHLUNGSMITTEL")).isFalse();
    }

    @Test
    void nachzahlung_aboOhneEinstellung_bekommtSieGleichMit_kundeOhneStandardBleibtOhne() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        String rechnungId = nr("in");
        String pi = nr("pi");
        bezahltMit(pi, "pm_neu", kunde, NEU, "mandate_neu2");
        mandat("mandate_neu2", "active", "multi_use");
        aboMitIban(aboId, kunde, "active", "pm_alt", ALT, null, false);

        geplatztUndNachgezahlt(aboId, kunde, rechnungId, pi);

        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder())
                .containsEntry("default_payment_method", "pm_neu")
                .containsEntry("payment_settings[save_default_payment_method]", "on_subscription");
        assertThat(stripe.letzter("POST", "/v1/customers/" + kunde)).isNull();
    }

    @Test
    void stripeHatDieNeueIbanSchonUebernommen_nurDerKundeWirdNachgezogen() {
        // on_subscription hat gegriffen: am Abo steht schon pm_neu, beim Kunden noch die alte.
        String aboId = nr("sub");
        String kunde = nr("cus");
        String rechnungId = nr("in");
        String pi = nr("pi");
        bezahltMit(pi, "pm_neu", kunde, NEU, "mandate_neu3");
        aboMitIban(aboId, kunde, "active", "pm_neu", NEU, "pm_alt", true);

        geplatztUndNachgezahlt(aboId, kunde, rechnungId, pi);

        assertThat(posts("/v1/subscriptions/" + aboId)).isZero();
        assertThat(stripe.letzter("POST", "/v1/customers/" + kunde).felder())
                .containsExactly(Map.entry("invoice_settings[default_payment_method]", "pm_neu"));
    }

    @Test
    void normaleAbbuchung_mitDerHinterlegtenIban_aendertNichts() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        String rechnungId = nr("in");
        rechnung(rechnungId, aboId, 4900, JETZT.plus(Duration.ofDays(30)), "paid");
        String pi = nr("pi");
        rechnungsFeld(rechnungId, "payment_intent", pi);
        bezahltMit(pi, "pm_alt", kunde, ALT, "mandate_alt");
        aboMitIban(aboId, kunde, "active", "pm_alt", ALT, "pm_alt", true);

        meldeRechnung("invoice.paid", rechnungId, JETZT);

        assertThat(frisch(s).getPaidUntil()).isNotNull();
        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("POST"));
        assertThat(stripe.aufrufe).noneMatch(a -> a.pfad().startsWith("/v1/mandates/"));
    }

    @Test
    void ibanNurFuerDieseZahlung_nichtGespeichert_bleibtAlt_betreiberBekommtHinweis() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        String rechnungId = nr("in");
        String pi = nr("pi");
        bezahltMit(pi, "pm_einmal", null, NEU, "mandate_e");
        mandat("mandate_e", "active", "multi_use");
        aboMitIban(aboId, kunde, "active", "pm_alt", ALT, "pm_alt", true);

        Shop s = geplatztUndNachgezahlt(aboId, kunde, rechnungId, pi);

        // Die Zahlung zaehlt trotzdem: Frist weg, nur die IBAN bleibt.
        assertThat(s.getZahlungGesperrtAb()).isNull();
        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("POST"));
        assertThat(gespeichert(s, "ZAHLUNGSMITTEL")).isTrue();
        assertThat(hinweisListe.findAll()).anyMatch(h -> s.getId().equals(h.getShopId())
                && "ZAHLUNGSMITTEL".equals(h.getArt()) && h.getText().contains(rechnungId)
                && h.getText().contains("nicht gespeichert"));
    }

    @Test
    void ohneMehrfachMandat_oderInaktiv_oderOhneMandat_bleibtDieAlteIban() {
        for (String[] fall : new String[][] {
                {"mandate_s1", "active", "single_use"},
                {"mandate_s2", "inactive", "multi_use"},
                {null, null, null}}) {
            String aboId = nr("sub");
            String kunde = nr("cus");
            String rechnungId = nr("in");
            String pi = nr("pi");
            bezahltMit(pi, "pm_neu", kunde, NEU, fall[0]);
            if (fall[0] != null) mandat(fall[0], fall[1], fall[2]);
            aboMitIban(aboId, kunde, "active", "pm_alt", ALT, "pm_alt", true);

            Shop s = geplatztUndNachgezahlt(aboId, kunde, rechnungId, pi);

            assertThat(stripe.aufrufe).as("Mandat %s", fall[0]).noneMatch(a -> a.methode().equals("POST"));
            assertThat(gespeichert(s, "ZAHLUNGSMITTEL")).as("Mandat %s", fall[0]).isTrue();
        }
    }

    @Test
    void neuereIbanAmAbo_bleibt() {
        // Der Laden hat nach der Zahlung im Kundenportal noch einmal gewechselt.
        String aboId = nr("sub");
        String kunde = nr("cus");
        String rechnungId = nr("in");
        String pi = nr("pi");
        bezahltMit(pi, "pm_bezahlt", kunde, ALT + 10, "mandate_b");
        mandat("mandate_b", "active", "multi_use");
        aboMitIban(aboId, kunde, "active", "pm_spaeter", NEU, "pm_spaeter", true);

        geplatztUndNachgezahlt(aboId, kunde, rechnungId, pi);

        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("POST"));
    }

    @Test
    void stripeLehntDasUmstellenAb_zahlungIstTrotzdemGebucht() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        String rechnungId = nr("in");
        String pi = nr("pi");
        bezahltMit(pi, "pm_neu", kunde, NEU, "mandate_x");
        mandat("mandate_x", "active", "multi_use");
        aboMitIban(aboId, kunde, "active", "pm_alt", ALT, "pm_alt", true);
        stripe.ablehnen.add("/v1/subscriptions/" + aboId);

        Shop s = geplatztUndNachgezahlt(aboId, kunde, rechnungId, pi);

        assertThat(s.getZahlungGesperrtAb()).isNull();
        assertThat(payments.findByReference("STRIPE-" + rechnungId)).isPresent();
        // Abo nicht umgestellt, also auch der Kunde nicht.
        assertThat(stripe.letzter("POST", "/v1/customers/" + kunde)).isNull();
    }

    @Test
    void neueFormDerRechnung_zahlungsvorgangAusPayments() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        String rechnungId = nr("in");
        String pi = nr("pi");
        String rechnung = "{\"id\":\"" + rechnungId + "\",\"status\":\"paid\","
                + "\"parent\":{\"subscription_details\":{\"subscription\":\"" + aboId + "\"}},"
                + "\"amount_paid\":4900,\"lines\":{\"data\":[{\"period\":{\"end\":"
                + JETZT.plus(Duration.ofDays(30)).getEpochSecond() + "}}]}}";
        stripe.antworten.put("/v1/invoices/" + rechnungId, stripe.node(rechnung));
        stripe.antworten.put("/v1/invoices/" + rechnungId + "?expand[]=payments", stripe.node(rechnung.substring(0,
                rechnung.length() - 1) + ",\"payments\":{\"data\":[{\"status\":\"paid\",\"payment\":{"
                + "\"type\":\"payment_intent\",\"payment_intent\":\"" + pi + "\"}}]}}"));
        bezahltMit(pi, "pm_neu", kunde, NEU, "mandate_n");
        mandat("mandate_n", "active", "multi_use");
        aboMitIban(aboId, kunde, "active", "pm_alt", ALT, null, true);

        meldeRechnung("invoice.paid", rechnungId, JETZT);

        assertThat(frisch(s).getPaidUntil()).isNotNull();
        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder())
                .containsExactly(Map.entry("default_payment_method", "pm_neu"));
    }

    /**
     * Meldung in der neuen Form, unsere Anfragen in der alten API-Version
     * (STRIPE_API_VERSION, Vorgabe 2024-06-20): die frisch geholte Rechnung
     * hat payment_intent - expand[]=payments kennt diese Version nicht.
     */
    @Test
    void neueFormDerMeldung_alteFormDerAnfrage_zahlungsvorgangAusDerFrischenRechnung() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        String rechnungId = nr("in");
        String pi = nr("pi");
        String meldung = "{\"id\":\"" + rechnungId + "\",\"status\":\"paid\","
                + "\"parent\":{\"subscription_details\":{\"subscription\":\"" + aboId + "\"}},"
                + "\"amount_paid\":4900,\"lines\":{\"data\":[{\"period\":{\"end\":"
                + JETZT.plus(Duration.ofDays(30)).getEpochSecond() + "}}]}}";
        stripe.antworten.put("/v1/invoices/" + rechnungId, stripe.node("{\"id\":\"" + rechnungId + "\","
                + "\"status\":\"paid\",\"subscription\":\"" + aboId + "\",\"amount_paid\":4900,"
                + "\"payment_intent\":\"" + pi + "\",\"lines\":{\"data\":[{\"period\":{\"end\":"
                + JETZT.plus(Duration.ofDays(30)).getEpochSecond() + "}}]}}"));
        bezahltMit(pi, "pm_neu", kunde, NEU, "mandate_v");
        mandat("mandate_v", "active", "multi_use");
        aboMitIban(aboId, kunde, "active", "pm_alt", ALT, null, true);

        melde(nr("evt"), "invoice.paid", meldung, JETZT);

        assertThat(frisch(s).getPaidUntil()).isNotNull();
        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder())
                .containsExactly(Map.entry("default_payment_method", "pm_neu"));
        assertThat(stripe.aufrufe).noneMatch(a -> a.pfad().contains("expand[]=payments"));
    }

    @Test
    void rechnungEinesErsetztenAbos_stelltAmNeuenNichtsUm() {
        String altesAbo = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(altesAbo, kunde, "active");
        String neuesAbo = nr("sub");
        abo(neuesAbo, kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        abo(altesAbo, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        meldeAbo("customer.subscription.created", neuesAbo);
        assertThat(frisch(s).getStripeSubscriptionId()).isEqualTo(neuesAbo);
        String rechnungId = nr("in");
        rechnung(rechnungId, altesAbo, 4900, JETZT.plus(Duration.ofDays(30)), "paid");
        String pi = nr("pi");
        rechnungsFeld(rechnungId, "payment_intent", pi);
        bezahltMit(pi, "pm_neu", kunde, NEU, "mandate_r");
        mandat("mandate_r", "active", "multi_use");
        aboMitIban(altesAbo, kunde, "active", "pm_alt", ALT, "pm_alt", true);
        stripe.aufrufe.clear();

        meldeRechnung("invoice.paid", rechnungId, JETZT);

        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("POST"));
        assertThat(stripe.aufrufe).noneMatch(a -> a.pfad().contains("expand[]=payment_method"));
    }

    @Test
    void bestehendesAboOhneEinstellung_bekommtSieBeiDerNaechstenMeldung() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        // Abo von vor der Aenderung: Stripe meldet es ohne on_subscription.
        aboMitZeilen(aboId, kunde, s, "past_due", "");
        ((com.fasterxml.jackson.databind.node.ObjectNode) stripe.antworten.get("/v1/subscriptions/" + aboId))
                .remove("payment_settings");
        stripe.aufrufe.clear();

        meldeAbo("customer.subscription.updated", aboId);

        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder())
                .containsExactly(Map.entry("payment_settings[save_default_payment_method]", "on_subscription"));

        // Stripe meldet die Aenderung zurueck, jetzt mit der Einstellung: kein zweiter Aufruf.
        ((com.fasterxml.jackson.databind.node.ObjectNode) stripe.antworten.get("/v1/subscriptions/" + aboId))
                .set("payment_settings", stripe.node("{\"save_default_payment_method\":\"on_subscription\"}"));
        meldeAbo("customer.subscription.updated", aboId);
        assertThat(posts("/v1/subscriptions/" + aboId)).isEqualTo(1);
    }

    @Test
    void neuesAboAusDerBezahlseite_bekommtDieEinstellung() {
        // Checkout kennt kein payment_settings: die Einstellung kommt mit der ersten Meldung.
        Shop s = laden();
        zahlung.checkout(s, Preis.Zahlweise.MONAT, JETZT);
        assertThat(stripe.letzter("POST", "/v1/checkout/sessions").felder().keySet())
                .noneMatch(k -> k.contains("payment_settings"));
        String kunde = frisch(s).getStripeCustomerId();
        String aboId = nr("sub");
        aboMitZeilen(aboId, kunde, s, "active", zeile("si_neu", "stampit_abo", Preis.GRUND_CENT, "month", 1, 1));
        ((com.fasterxml.jackson.databind.node.ObjectNode) stripe.antworten.get("/v1/subscriptions/" + aboId))
                .remove("payment_settings");

        meldeAbo("customer.subscription.created", aboId);

        assertThat(frisch(s).zahlungStatus()).isEqualTo(Shop.ZAHLUNG_EINGERICHTET);
        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder())
                .containsExactly(Map.entry("payment_settings[save_default_payment_method]", "on_subscription"));
    }

    @Test
    void einstellung_nichtFuerBeendeteOderFremdeAbos_undAblehnungStoertNicht() {
        // Beendet: Stripe laesst es nicht mehr aendern.
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "canceled", "MONAT", JETZT.plus(Duration.ofDays(30)));
        ((com.fasterxml.jackson.databind.node.ObjectNode) stripe.antworten.get("/v1/subscriptions/" + aboId))
                .remove("payment_settings");
        stripe.aufrufe.clear();
        meldeAbo("customer.subscription.deleted", aboId);
        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("POST"));

        // Gehoert keinem Laden.
        Shop fremd = laden();
        String fremdesAbo = nr("sub");
        abo(fremdesAbo, nr("cus"), fremd, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        String ohneLaden = stripe.antworten.get("/v1/subscriptions/" + fremdesAbo).toString()
                .replace(fremd.getId(), "gibt-es-nicht").replace("," + SPEICHERN, "");
        stripe.aufrufe.clear();
        melde("customer.subscription.updated", ohneLaden);
        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("POST"));

        // Stripe lehnt ab: die Meldung ist trotzdem verarbeitet.
        String drittes = nr("sub");
        Shop t = eingerichtet(drittes, nr("cus"), "active");
        abo(drittes, t.getStripeCustomerId(), t, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        ((com.fasterxml.jackson.databind.node.ObjectNode) stripe.antworten.get("/v1/subscriptions/" + drittes))
                .remove("payment_settings");
        stripe.ablehnen.add("/v1/subscriptions/" + drittes);
        meldeAbo("customer.subscription.updated", drittes);
        assertThat(frisch(t).getStripeStatus()).isEqualTo("past_due");
        assertThat(posts("/v1/subscriptions/" + drittes)).isEqualTo(1);
    }

    @Test
    void neuereIbanBeimKunden_bleibt_wederAboNochKundeWerdenUmgestellt() {
        // Laden zahlt mit pm_neu nach; in den SEPA-Tagen bis invoice.paid
        // traegt er im Kundenportal noch pm_portal ein (Standard beim Kunden).
        String aboId = nr("sub");
        String kunde = nr("cus");
        String rechnungId = nr("in");
        String pi = nr("pi");
        bezahltMit(pi, "pm_neu", kunde, NEU, "mandate_k");
        mandat("mandate_k", "active", "multi_use");
        aboMitIban(aboId, kunde, "active", "pm_alt", ALT, "pm_portal", NEU + 100, true);

        geplatztUndNachgezahlt(aboId, kunde, rechnungId, pi);

        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("POST"));

        // Gegenprobe: der Kundenstandard ist aelter - dann wird umgestellt.
        String abo2 = nr("sub");
        String kunde2 = nr("cus");
        String pi2 = nr("pi");
        bezahltMit(pi2, "pm_neu2", kunde2, NEU, "mandate_k2");
        mandat("mandate_k2", "active", "multi_use");
        aboMitIban(abo2, kunde2, "active", "pm_alt2", ALT, "pm_kunde_alt", ALT - 100, true);
        geplatztUndNachgezahlt(abo2, kunde2, nr("in"), pi2);
        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + abo2).felder())
                .containsEntry("default_payment_method", "pm_neu2");
        assertThat(stripe.letzter("POST", "/v1/customers/" + kunde2).felder())
                .containsEntry("invoice_settings[default_payment_method]", "pm_neu2");
    }

    @Test
    void rechnungUeberNullEuro_fragtNachKeinerIban() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        eingerichtet(aboId, kunde, "trialing");
        String rechnungId = nr("in");
        rechnung(rechnungId, aboId, 0, JETZT.plus(Duration.ofDays(30)), "paid");
        String pi = nr("pi");
        rechnungsFeld(rechnungId, "payment_intent", pi);
        bezahltMit(pi, "pm_neu", kunde, NEU, null);
        aboMitIban(aboId, kunde, "trialing", "pm_alt", ALT, null, true);
        stripe.aufrufe.clear();

        meldeRechnung("invoice.paid", rechnungId, JETZT);

        assertThat(stripe.aufrufe).noneMatch(a -> a.pfad().equals(PFAD_ZAHLUNGSVORGANG.apply(pi)));
        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("POST"));
    }

    @Test
    void karteStattSepa_gespeichert_wirdOhneMandatStandard() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        String rechnungId = nr("in");
        String pi = nr("pi");
        bezahltMit(pi, "pm_karte", "card", "succeeded", kunde, NEU, null);
        aboMitIban(aboId, kunde, "active", "pm_alt", ALT, null, true);

        geplatztUndNachgezahlt(aboId, kunde, rechnungId, pi);

        assertThat(stripe.letzter("POST", "/v1/subscriptions/" + aboId).felder())
                .containsExactly(Map.entry("default_payment_method", "pm_karte"));
        assertThat(stripe.aufrufe).noneMatch(a -> a.pfad().startsWith("/v1/mandates/"));

        // Eine nicht gespeicherte Karte taugt genauso wenig wie eine einmalige IBAN.
        String abo2 = nr("sub");
        String kunde2 = nr("cus");
        String pi2 = nr("pi");
        bezahltMit(pi2, "pm_karte2", "card", "succeeded", null, NEU, null);
        aboMitIban(abo2, kunde2, "active", "pm_alt", ALT, null, true);
        Shop t = geplatztUndNachgezahlt(abo2, kunde2, nr("in"), pi2);
        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("POST"));
        assertThat(gespeichert(t, "ZAHLUNGSMITTEL")).isTrue();
    }

    @Test
    void zahlungsvorgangNochNichtErfolgreich_stelltNichtsUm() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        String pi = nr("pi");
        bezahltMit(pi, "pm_neu", "sepa_debit", "processing", kunde, NEU, "mandate_p");
        mandat("mandate_p", "active", "multi_use");
        aboMitIban(aboId, kunde, "active", "pm_alt", ALT, "pm_alt", true);

        geplatztUndNachgezahlt(aboId, kunde, nr("in"), pi);

        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("POST"));
        assertThat(stripe.aufrufe).noneMatch(a -> a.pfad().contains(PFAD_ABO_MIT_IBAN));
    }

    @Test
    void stripeFehlerBeimLesen_buchungBleibt_nichtsUmgestellt() {
        // Zahlungsvorgang nicht lesbar (Stripe 500).
        String aboId = nr("sub");
        String kunde = nr("cus");
        String rechnungId = nr("in");
        String pi = nr("pi");
        bezahltMit(pi, "pm_neu", kunde, NEU, "mandate_f");
        mandat("mandate_f", "active", "multi_use");
        aboMitIban(aboId, kunde, "active", "pm_alt", ALT, "pm_alt", true);
        stripe.fehlerBeimGet.put(PFAD_ZAHLUNGSVORGANG.apply(pi), new StripeFehler(500, "api_error", "kaputt"));

        Shop s = geplatztUndNachgezahlt(aboId, kunde, rechnungId, pi);

        assertThat(s.getZahlungGesperrtAb()).isNull();
        assertThat(payments.findByReference("STRIPE-" + rechnungId)).isPresent();
        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("POST"));

        // Abo nicht lesbar (nicht erreichbar).
        String abo2 = nr("sub");
        String kunde2 = nr("cus");
        String pi2 = nr("pi");
        bezahltMit(pi2, "pm_neu", kunde2, NEU, "mandate_f");
        stripe.fehlerBeimGet.put("/v1/subscriptions/" + abo2 + PFAD_ABO_MIT_IBAN,
                new StripeFehler(0, "nicht_erreichbar", "Stripe ist nicht erreichbar"));
        Shop t = geplatztUndNachgezahlt(abo2, kunde2, nr("in"), pi2);
        assertThat(t.getZahlungGesperrtAb()).isNull();
        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("POST"));
    }

    @Test
    void aboInzwischenBeendet_stelltNichtsUm() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        String pi = nr("pi");
        bezahltMit(pi, "pm_neu", kunde, NEU, "mandate_c");
        mandat("mandate_c", "active", "multi_use");
        aboMitIban(aboId, kunde, "canceled", "pm_alt", ALT, "pm_alt", true);

        geplatztUndNachgezahlt(aboId, kunde, nr("in"), pi);

        assertThat(stripe.aufrufe).noneMatch(a -> a.methode().equals("POST"));
        assertThat(stripe.aufrufe).noneMatch(a -> a.pfad().startsWith("/v1/mandates/"));
    }

    // ── Ruecklastschrift-Gebuehr weitergeben ────────────────────────────
    // Inhaber 04.12.2026: Stripe berechnet uns 3,50 EUR fuer eine geplatzte
    // und 15 EUR fuer eine zurueckgeholte SEPA-Lastschrift. Das kommt als
    // eigener Posten (ohne USt) auf die naechste Rechnung des Ladens - nur
    // bei SEPA, nur bei echter Abbuchung, je Anlass genau einmal.

    /** Abbuchung bei der Attrappe mit Zahlart und Status. */
    private void abbuchungMitArt(String chargeId, String kunde, String art, String status) {
        stripe.antworten.put("/v1/charges/" + chargeId, stripe.node("{\"id\":\"" + chargeId + "\","
                + "\"customer\":\"" + kunde + "\",\"status\":\"" + status + "\",\"created\":"
                + JETZT.getEpochSecond() + ",\"payment_method_details\":{\"type\":\"" + art + "\"},"
                + "\"disputed\":false,\"refunded\":false}"));
    }

    /** Fehlgeschlagene Rechnung ueber betrag Cent mit dieser Abbuchung. */
    private String geplatzteRechnung(String aboId, String chargeId, long betrag) {
        String rechnungId = nr("in");
        rechnung(rechnungId, aboId, 0, JETZT.plus(Duration.ofDays(30)), "open");
        com.fasterxml.jackson.databind.node.ObjectNode r =
                (com.fasterxml.jackson.databind.node.ObjectNode) stripe.antworten.get("/v1/invoices/" + rechnungId);
        r.put("amount_due", betrag);
        if (chargeId != null) r.put("charge", chargeId);
        return rechnungId;
    }

    private List<Attrappe.Aufruf> posten() {
        return stripe.aufrufe.stream().filter(a -> a.methode().equals("POST") && a.pfad().equals("/v1/invoiceitems")).toList();
    }

    @Test
    void gebuehr_sepaGeplatzt_postenAufDerNaechstenRechnung_jeAbbuchungEinmal() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        String ch = nr("ch");
        abbuchungMitArt(ch, kunde, "sepa_debit", "failed");
        String rechnungId = geplatzteRechnung(aboId, ch, 4900);
        String ereignis = nr("evt");
        String text = stripe.antworten.get("/v1/invoices/" + rechnungId).toString();

        melde(ereignis, "invoice.payment_failed", text, JETZT);

        assertThat(posten()).hasSize(1);
        assertThat(posten().get(0).felder()).containsEntry("customer", kunde)
                .containsEntry("amount", "350").containsEntry("currency", "eur")
                .containsEntry("metadata[shopId]", s.getId())
                .containsEntry("metadata[stampit_gebuehr]", "FEHL-" + ch)
                .containsEntry("discountable", "false")
                .doesNotContainKey("tax_rates[0]");
        assertThat(posten().get(0).felder().get("description")).contains("Rücklastschrift-Gebühr").contains("01.12.2026");
        assertThat(stripe.schluessel).contains("stampit-FEHL-" + ch);
        assertThat(gebuehren.findById("FEHL-" + ch)).get()
                .satisfies(g -> assertThat(g.getCent()).isEqualTo(350))
                .satisfies(g -> assertThat(g.getShopId()).isEqualTo(s.getId()));
        assertThat(gespeichert(s, "GEBUEHR")).isTrue();
        assertThat(hinweisListe.findAll().stream().filter(h -> "GEBUEHR".equals(h.getArt()) && s.getId().equals(h.getShopId()))
                .findFirst().orElseThrow().getText()).contains("3,50 €").contains("ohne Umsatzsteuer");

        // Dieselbe Meldung nochmal und dieselbe Abbuchung unter neuer Meldung: keine zweite Gebuehr.
        melde(ereignis, "invoice.payment_failed", text, JETZT);
        meldeRechnung("invoice.payment_failed", rechnungId, JETZT.plusSeconds(60));
        assertThat(posten()).hasSize(1);

        // Stripe versucht es erneut, die neue Abbuchung platzt wieder: neue Gebuehr bei Stripe, neue bei uns.
        String ch2 = nr("ch");
        abbuchungMitArt(ch2, kunde, "sepa_debit", "failed");
        rechnungsFeld(rechnungId, "charge", ch2);
        meldeRechnung("invoice.payment_failed", rechnungId, JETZT.plus(Duration.ofDays(3)));
        assertThat(posten()).hasSize(2);
        assertThat(posten().get(1).felder()).containsEntry("metadata[stampit_gebuehr]", "FEHL-" + ch2);
    }

    @Test
    void gebuehr_nichtBeiKarte_nichtOhneAbbuchung_nichtBeiNullEuro_nichtWennNichtGeplatzt() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));

        String karte = nr("ch");
        abbuchungMitArt(karte, kunde, "card", "failed");
        meldeRechnung("invoice.payment_failed", geplatzteRechnung(aboId, karte, 4900), JETZT);

        meldeRechnung("invoice.payment_failed", geplatzteRechnung(aboId, null, 4900), JETZT);

        String null_ = nr("ch");
        abbuchungMitArt(null_, kunde, "sepa_debit", "failed");
        meldeRechnung("invoice.payment_failed", geplatzteRechnung(aboId, null_, 0), JETZT);

        String laeuft = nr("ch");
        abbuchungMitArt(laeuft, kunde, "sepa_debit", "pending");
        meldeRechnung("invoice.payment_failed", geplatzteRechnung(aboId, laeuft, 4900), JETZT);

        assertThat(posten()).isEmpty();
        assertThat(gespeichert(s, "GEBUEHR")).isFalse();
    }

    @Test
    void gebuehr_abbuchungUeberDenZahlungsvorgang_gefunden() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        String ch = nr("ch");
        String pi = nr("pi");
        abbuchungMitArt(ch, kunde, "sepa_debit", "failed");
        zahlungsvorgang(pi, ch);
        String rechnungId = geplatzteRechnung(aboId, null, 4900);
        rechnungsFeld(rechnungId, "payment_intent", pi);
        meldeRechnung("invoice.payment_failed", rechnungId, JETZT);
        assertThat(posten()).hasSize(1);
        assertThat(posten().get(0).felder()).containsEntry("metadata[stampit_gebuehr]", "FEHL-" + ch);
    }

    @Test
    void gebuehr_rueckholung_sepa_15Euro_einmal_karteNicht() {
        String kunde = nr("cus");
        Shop s = eingerichtet(nr("sub"), kunde, "active");
        String ch = nr("ch");
        abbuchungMitArt(ch, kunde, "sepa_debit", "succeeded");
        String dp = nr("dp");
        String text = "{\"id\":\"" + dp + "\",\"charge\":\"" + ch + "\"}";

        // Stripe stellt dieselbe Meldung zweimal zu.
        String ereignis = nr("evt");
        melde(ereignis, "charge.dispute.created", text, JETZT);
        melde(ereignis, "charge.dispute.created", text, JETZT);

        assertThat(posten()).hasSize(1);
        assertThat(posten().get(0).felder()).containsEntry("amount", "1500")
                .containsEntry("customer", kunde)
                .containsEntry("metadata[stampit_gebuehr]", "RUECK-" + dp);
        assertThat(posten().get(0).felder().get("description")).contains("zurückgeholte Lastschrift");
        // Sperre und Mail wie bisher.
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(JETZT.plus(Duration.ofDays(7)));
        verify(mail).sendZahlungMail(eq(s.getEmail()), any(), anyBoolean(), eq(EmailService.ZahlungMail.ZURUECKGEHOLT), any(), any());

        String karte = nr("ch");
        abbuchungMitArt(karte, kunde, "card", "succeeded");
        melde("charge.dispute.created", "{\"id\":\"" + nr("dp") + "\",\"charge\":\"" + karte + "\"}");
        assertThat(posten()).hasSize(1);
    }

    @Test
    void gebuehr_stripeNichtErreichbar_meldungKommtNochmal_gebuehrGenauEinmal_mailEinmal() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        String ch = nr("ch");
        abbuchungMitArt(ch, kunde, "sepa_debit", "failed");
        String rechnungId = geplatzteRechnung(aboId, ch, 4900);
        String ereignis = nr("evt");
        String text = stripe.antworten.get("/v1/invoices/" + rechnungId).toString();
        stripe.ablehnen.add("/v1/invoiceitems");
        stripe.ablehnenMit = new StripeFehler(0, "nicht_erreichbar", "Stripe ist nicht erreichbar");

        assertThatThrownBy(() -> melde(ereignis, "invoice.payment_failed", text, JETZT)).isInstanceOf(StripeFehler.class);
        // Die Buchung (Frist, Mail) ist schon durch.
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(JETZT.plus(Duration.ofDays(7)));
        assertThat(gebuehren.findById("FEHL-" + ch)).isEmpty();

        stripe.ablehnen.clear();
        stripe.ablehnenMit = null;
        melde(ereignis, "invoice.payment_failed", text, JETZT.plusSeconds(60));

        assertThat(gebuehren.findById("FEHL-" + ch)).isPresent();
        assertThat(stripe.schluessel).containsOnly("stampit-FEHL-" + ch);
        verify(mail, times(1)).sendZahlungMail(any(), any(), anyBoolean(), eq(EmailService.ZahlungMail.FEHLGESCHLAGEN), any(), any());
    }

    @Test
    void gebuehr_stripeLehntAb_keinWiederholen_hinweisAnDenBetreiber() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        String ch = nr("ch");
        abbuchungMitArt(ch, kunde, "sepa_debit", "failed");
        stripe.ablehnen.add("/v1/invoiceitems");

        meldeRechnung("invoice.payment_failed", geplatzteRechnung(aboId, ch, 4900), JETZT);

        assertThat(gebuehren.findById("FEHL-" + ch)).isEmpty();
        assertThat(hinweisListe.findAll().stream().anyMatch(h -> s.getId().equals(h.getShopId())
                && "GEBUEHR".equals(h.getArt()) && h.getBetreff().startsWith("Gebühr nicht weitergegeben"))).isTrue();
    }

    /**
     * Stripe stellt dieselbe Meldung parallel zu: die zweite Anfrage mit
     * demselben Idempotency-Key bekommt 409 idempotency_key_in_use. Das ist
     * voruebergehend - kein "nicht weitergegeben"-Alarm, Stripe stellt erneut zu.
     */
    @Test
    void gebuehr_idempotencyKeyInUse_istVoruebergehend_keinAlarm_auchBeimSteuersatz() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        String ch = nr("ch");
        abbuchungMitArt(ch, kunde, "sepa_debit", "failed");
        String rechnungId = geplatzteRechnung(aboId, ch, 4900);
        String ereignis = nr("evt");
        String text = stripe.antworten.get("/v1/invoices/" + rechnungId).toString();
        stripe.ablehnen.add("/v1/invoiceitems");
        stripe.ablehnenMit = new StripeFehler(409, "idempotency_key_in_use", "Schluessel wird gerade benutzt");

        assertThatThrownBy(() -> melde(ereignis, "invoice.payment_failed", text, JETZT)).isInstanceOf(StripeFehler.class);
        assertThat(gespeichert(s, "GEBUEHR")).isFalse();

        stripe.ablehnen.clear();
        stripe.ablehnenMit = null;
        melde(ereignis, "invoice.payment_failed", text, JETZT.plusSeconds(30));
        assertThat(gebuehren.findById("FEHL-" + ch)).isPresent();
        assertThat(hinweisListe.findAll().stream().noneMatch(h -> s.getId().equals(h.getShopId())
                && h.getBetreff().startsWith("Gebühr nicht weitergegeben"))).isTrue();

        // Dasselbe beim Anlegen des 0-%-Steuersatzes.
        stripe.antworten.put("/v1/tax_rates?active=true&limit=100", stripe.node("{\"data\":[]}"));
        stripe.ablehnen.add("/v1/tax_rates");
        stripe.ablehnenMit = new StripeFehler(409, "idempotency_key_in_use", "Schluessel wird gerade benutzt");
        String ch2 = nr("ch");
        abbuchungMitArt(ch2, kunde, "sepa_debit", "succeeded");
        assertThatThrownBy(() -> gebuehrMitSteuer("", "txr_19").rueckholung(
                stripe.node("{\"id\":\"" + nr("dp") + "\"}"), stripe.antworten.get("/v1/charges/" + ch2)))
                .isInstanceOf(StripeFehler.class);
        assertThat(hinweisListe.findAll().stream().noneMatch(h -> s.getId().equals(h.getShopId())
                && h.getBetreff().startsWith("Gebühr nicht weitergegeben"))).isTrue();
    }

    /** Gebuehr-Dienst mit eigener Steuer-Einstellung, an der Attrappe. */
    private RuecklastschriftGebuehr gebuehrMitSteuer(String gebuehrSatz, String aboSatz) {
        return new RuecklastschriftGebuehr(stripe, shops, gebuehren, hinweise, 350, 1500, gebuehrSatz, aboSatz);
    }

    @Test
    void gebuehr_steuer_aboMit19Prozent_postenBekommtEigenenNullProzentSatz_einmalAngelegt() {
        String kunde = nr("cus");
        eingerichtet(nr("sub"), kunde, "active");
        stripe.antworten.put("/v1/tax_rates?active=true&limit=100", stripe.node("{\"data\":["
                + "{\"id\":\"txr_19\",\"percentage\":19.0,\"metadata\":{}}]}"));
        RuecklastschriftGebuehr dienst = gebuehrMitSteuer("", "txr_19");

        String ch = nr("ch");
        abbuchungMitArt(ch, kunde, "sepa_debit", "succeeded");
        dienst.rueckholung(stripe.node("{\"id\":\"" + nr("dp") + "\"}"), stripe.antworten.get("/v1/charges/" + ch));

        Attrappe.Aufruf satz = stripe.letzter("POST", "/v1/tax_rates");
        assertThat(satz.felder()).containsEntry("percentage", "0").containsEntry("inclusive", "false")
                .containsEntry("metadata[stampit]", RuecklastschriftGebuehr.OHNE_UST_MERKER);
        assertThat(posten().get(0).felder()).containsEntry("tax_rates[0]", "txr_ohne_ust");

        // Zweite Gebuehr: Satz gemerkt, nicht nochmal gesucht oder angelegt.
        stripe.aufrufe.clear();
        dienst.rueckholung(stripe.node("{\"id\":\"" + nr("dp") + "\"}"), stripe.antworten.get("/v1/charges/" + ch));
        assertThat(stripe.letzter("GET", "/v1/tax_rates?active=true&limit=100")).isNull();
        assertThat(stripe.letzter("POST", "/v1/tax_rates")).isNull();
        assertThat(posten().get(0).felder()).containsEntry("tax_rates[0]", "txr_ohne_ust");
    }

    @Test
    void gebuehr_steuer_vorhandenerNullProzentSatzWirdGefunden_undUmstellbarAuf19() {
        String kunde = nr("cus");
        eingerichtet(nr("sub"), kunde, "active");
        stripe.antworten.put("/v1/tax_rates?active=true&limit=100", stripe.node("{\"data\":["
                + "{\"id\":\"txr_schon_da\",\"percentage\":0,\"metadata\":{\"stampit\":\""
                + RuecklastschriftGebuehr.OHNE_UST_MERKER + "\"}}]}"));
        String ch = nr("ch");
        abbuchungMitArt(ch, kunde, "sepa_debit", "succeeded");

        gebuehrMitSteuer("", "txr_19").rueckholung(stripe.node("{\"id\":\"" + nr("dp") + "\"}"),
                stripe.antworten.get("/v1/charges/" + ch));
        assertThat(stripe.letzter("POST", "/v1/tax_rates")).isNull();
        assertThat(posten().get(0).felder()).containsEntry("tax_rates[0]", "txr_schon_da");

        // Steuerberater sagt "doch 19 %": STRIPE_GEBUEHR_TAX_RATE auf den Satz des Abos.
        stripe.aufrufe.clear();
        gebuehrMitSteuer("txr_19", "txr_19").rueckholung(stripe.node("{\"id\":\"" + nr("dp") + "\"}"),
                stripe.antworten.get("/v1/charges/" + ch));
        assertThat(posten().get(0).felder()).containsEntry("tax_rates[0]", "txr_19");
    }

    @Test
    void gebuehr_betragNull_istAus() {
        String kunde = nr("cus");
        eingerichtet(nr("sub"), kunde, "active");
        String ch = nr("ch");
        abbuchungMitArt(ch, kunde, "sepa_debit", "succeeded");
        new RuecklastschriftGebuehr(stripe, shops, gebuehren, hinweise, 0, 0, "", "")
                .rueckholung(stripe.node("{\"id\":\"" + nr("dp") + "\"}"), stripe.antworten.get("/v1/charges/" + ch));
        assertThat(posten()).isEmpty();
    }

    // ── Gebuehr bei Rechnungen in der neuen API-Form (ab 2025-03-31.basil) ──
    // Test 08.12.2026 (SHOP-988C4EC6): Die Meldung kam ohne charge und
    // payment_intent (stehen nur noch unter invoice.payments), die Gebuehr
    // brach still ab.

    /** Fehlgeschlagene Rechnung in der neuen Form: Abo unter parent, keine Abbuchung an der Rechnung. */
    private String geplatzteRechnungNeueForm(String aboId, long betrag) {
        String rechnungId = nr("in");
        stripe.antworten.put("/v1/invoices/" + rechnungId, stripe.node("{\"id\":\"" + rechnungId + "\","
                + "\"status\":\"open\",\"amount_due\":" + betrag + ",\"amount_paid\":0,"
                + "\"parent\":{\"subscription_details\":{\"subscription\":\"" + aboId + "\"}},"
                + "\"lines\":{\"data\":[{\"period\":{\"start\":1,\"end\":"
                + JETZT.plus(Duration.ofDays(30)).getEpochSecond() + "}}]}}"));
        return rechnungId;
    }

    /** invoice.payments der Rechnung (nur mit expand[]=payments), Eintraege als JSON. */
    private void rechnungsZahlungen(String rechnungId, String... eintraege) {
        stripe.antworten.put("/v1/invoices/" + rechnungId + "?expand[]=payments", stripe.node("{\"id\":\""
                + rechnungId + "\",\"parent\":{},\"payments\":{\"data\":[" + String.join(",", eintraege) + "]}}"));
    }

    private static String rechnungsZahlung(String status, String intentId) {
        return "{\"status\":\"" + status + "\",\"payment\":{\"type\":\"payment_intent\","
                + "\"payment_intent\":\"" + intentId + "\"}}";
    }

    @Test
    void gebuehr_neueFormDerRechnung_abbuchungUeberPayments_jeAbbuchungEinmal() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        String ch = nr("ch");
        String pi = nr("pi");
        abbuchungMitArt(ch, kunde, "sepa_debit", "failed");
        zahlungsvorgang(pi, ch);
        String rechnungId = geplatzteRechnungNeueForm(aboId, 4900);
        // Eine frueher abgebrochene Zahlung steht mit in der Liste - die offene zaehlt.
        String alt = nr("pi");
        zahlungsvorgang(alt, nr("ch"));
        rechnungsZahlungen(rechnungId, rechnungsZahlung("canceled", alt), rechnungsZahlung("open", pi));
        String ereignis = nr("evt");
        String text = stripe.antworten.get("/v1/invoices/" + rechnungId).toString();

        melde(ereignis, "invoice.payment_failed", text, JETZT);

        assertThat(posten()).hasSize(1);
        assertThat(posten().get(0).felder()).containsEntry("customer", kunde)
                .containsEntry("amount", "350")
                .containsEntry("metadata[stampit_gebuehr]", "FEHL-" + ch);
        assertThat(gebuehren.findById("FEHL-" + ch)).isPresent();
        assertThat(frisch(s).getZahlungGesperrtAb()).isEqualTo(JETZT.plus(Duration.ofDays(7)));

        // Doppelt zugestellt und unter neuer Meldung: keine zweite Gebuehr.
        melde(ereignis, "invoice.payment_failed", text, JETZT);
        melde(nr("evt"), "invoice.payment_failed", text, JETZT.plusSeconds(60));
        assertThat(posten()).hasSize(1);
        assertThat(gebuehren.findAll().stream().filter(g -> s.getId().equals(g.getShopId())).count()).isEqualTo(1);
    }

    /**
     * Meldung in der neuen Form, unsere Anfragen aber mit der alten
     * API-Version (STRIPE_API_VERSION, Vorgabe 2024-06-20): Die frisch
     * geholte Rechnung hat charge wieder - expand[]=payments kennt diese
     * Version nicht und darf gar nicht erst gefragt werden.
     */
    @Test
    void gebuehr_neueFormDerMeldung_alteFormDerAnfrage_abbuchungAusDerFrischenRechnung() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        String ch = nr("ch");
        abbuchungMitArt(ch, kunde, "sepa_debit", "failed");
        String rechnungId = geplatzteRechnungNeueForm(aboId, 4900);
        String text = stripe.antworten.get("/v1/invoices/" + rechnungId).toString();
        // So antwortet Stripe uns (alte Version): subscription und charge an der Rechnung.
        stripe.antworten.put("/v1/invoices/" + rechnungId, stripe.node("{\"id\":\"" + rechnungId + "\","
                + "\"subscription\":\"" + aboId + "\",\"amount_due\":4900,\"charge\":\"" + ch + "\"}"));

        melde(nr("evt"), "invoice.payment_failed", text, JETZT);

        assertThat(posten()).hasSize(1);
        assertThat(posten().get(0).felder()).containsEntry("metadata[stampit_gebuehr]", "FEHL-" + ch);
        assertThat(stripe.aufrufe).noneMatch(a -> a.pfad().contains("expand[]=payments"));
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void gebuehr_abbruch_stehtImLog(org.springframework.boot.test.system.CapturedOutput log) {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));

        // Neue Form, aber keine Zahlung an der Rechnung (etwa kein Zahlungsmittel).
        String ohne = geplatzteRechnungNeueForm(aboId, 4900);
        rechnungsZahlungen(ohne);
        meldeRechnung("invoice.payment_failed", ohne, JETZT);
        assertThat(log.getOut()).contains("[GEBUEHR]").contains(ohne).contains("keine Abbuchung");

        // Karte statt SEPA.
        String karte = nr("ch");
        abbuchungMitArt(karte, kunde, "card", "failed");
        meldeRechnung("invoice.payment_failed", geplatzteRechnung(aboId, karte, 4900), JETZT);
        assertThat(log.getOut()).contains("keine SEPA-Lastschrift").contains(karte);

        // Abbuchung nicht geplatzt.
        String laeuft = nr("ch");
        abbuchungMitArt(laeuft, kunde, "sepa_debit", "pending");
        meldeRechnung("invoice.payment_failed", geplatzteRechnung(aboId, laeuft, 4900), JETZT);
        assertThat(log.getOut()).contains("nicht geplatzt").contains(laeuft);

        // 0-Euro-Rechnung.
        String gratis = geplatzteRechnung(aboId, null, 0);
        meldeRechnung("invoice.payment_failed", gratis, JETZT);
        assertThat(log.getOut()).contains("0-Euro-Rechnung").contains(gratis);

        assertThat(posten()).isEmpty();
    }

    /**
     * geldDa bei einer Meldung in der neuen Form, unsere Anfragen aber in der
     * alten API-Version: die frisch geholte Rechnung hat charge wieder. Die
     * zurueckgeholte Abbuchung haelt die Frist, expand[]=payments wird nie
     * gefragt; eine neue, nicht angefochtene Zahlung hebt die Frist auf.
     */
    @Test
    void geldDa_neueFormDerMeldung_alteFormDerAnfrage_rueckholungHaeltDieFrist() {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = ausgefallen(aboId, kunde);
        Instant frist = JETZT.plus(Duration.ofDays(7));

        String a = nr("in");
        String chA = nr("ch");
        String meldungA = neueFormBezahlt(a, aboId);
        rechnung(a, aboId, 4900, JETZT.plus(Duration.ofDays(30)), "paid");
        rechnungsFeld(a, "charge", chA);
        abbuchung(chA, kunde, true);
        abo(aboId, kunde, s, "active", "MONAT", JETZT.plus(Duration.ofDays(30)));
        melde(nr("evt"), "invoice.paid", meldungA, JETZT.plus(Duration.ofMinutes(1)));
        Shop danach = frisch(s);
        assertThat(danach.getZahlungGesperrtAb()).isEqualTo(frist);
        assertThat(danach.getZahlungSperrGrund()).isEqualTo(Shop.SPERRE_AUSFALL);

        String b = nr("in");
        String chB = nr("ch");
        String meldungB = neueFormBezahlt(b, aboId);
        rechnung(b, aboId, 4900, JETZT.plus(Duration.ofDays(60)), "paid");
        rechnungsFeld(b, "charge", chB);
        abbuchung(chB, kunde, false);
        melde(nr("evt"), "invoice.paid", meldungB, JETZT.plus(Duration.ofDays(2)));
        assertThat(frisch(s).getZahlungGesperrtAb()).isNull();
        assertThat(stripe.aufrufe).noneMatch(x -> x.pfad().contains("expand[]=payments"));
    }

    /** invoice.paid in der neuen Form: Abo unter parent, keine Abbuchung an der Rechnung. */
    private String neueFormBezahlt(String rechnungId, String aboId) {
        return "{\"id\":\"" + rechnungId + "\",\"status\":\"paid\",\"amount_paid\":4900,"
                + "\"parent\":{\"subscription_details\":{\"subscription\":\"" + aboId + "\"}}}";
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void gebuehr_neueForm_rechnungDauerhaftNichtLesbar_keineGebuehr_warnung(
            org.springframework.boot.test.system.CapturedOutput log) {
        String aboId = nr("sub");
        String kunde = nr("cus");
        Shop s = eingerichtet(aboId, kunde, "active");
        abo(aboId, kunde, s, "past_due", "MONAT", JETZT.plus(Duration.ofDays(30)));
        String rechnungId = geplatzteRechnungNeueForm(aboId, 4900);
        stripe.fehlerBeimGet.put("/v1/invoices/" + rechnungId,
                new StripeFehler(403, "permission_denied", "eingeschraenkter Schluessel"));

        // Direkt am Dienst: ueber die Meldung liefe schon die Buchung auf
        // denselben Fehler (rechnungBezahlt), die Gebuehr kaeme gar nicht dran.
        gebuehrMitSteuer("", "").fehlschlag(stripe.antworten.get("/v1/invoices/" + rechnungId));

        assertThat(posten()).isEmpty();
        assertThat(gespeichert(s, "GEBUEHR")).isFalse();
        assertThat(log.getOut()).contains("WARN").contains("[GEBUEHR] /v1/invoices/" + rechnungId + " nicht lesbar")
                .contains("lesbar=false");
        assertThat(stripe.aufrufe).noneMatch(x -> x.pfad().contains("expand[]=payments"));
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void gebuehr_betragNull_istAus_nurInfo(org.springframework.boot.test.system.CapturedOutput log) {
        String kunde = nr("cus");
        eingerichtet(nr("sub"), kunde, "active");
        String ch = nr("ch");
        abbuchungMitArt(ch, kunde, "sepa_debit", "failed");
        RuecklastschriftGebuehr aus = new RuecklastschriftGebuehr(stripe, shops, gebuehren, hinweise, 0, 0, "", "");
        aus.fehlschlag(stripe.node("{\"id\":\"in_x\",\"amount_due\":4900,\"charge\":\"" + ch + "\"}"));
        aus.rueckholung(stripe.node("{\"id\":\"" + nr("dp") + "\"}"), stripe.antworten.get("/v1/charges/" + ch));
        assertThat(posten()).isEmpty();
        assertThat(log.getOut()).contains("INFO").contains("[GEBUEHR] Gebuehr fuer geplatzte Lastschriften ist aus")
                .contains("[GEBUEHR] Gebuehr fuer zurueckgeholte Lastschriften ist aus");
        assertThat(log.getOut().lines().filter(z -> z.contains("ist aus (Betrag 0)")))
                .allMatch(z -> z.contains(" INFO ")).hasSize(2);
    }
}
