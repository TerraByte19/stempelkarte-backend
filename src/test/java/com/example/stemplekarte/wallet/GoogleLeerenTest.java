package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.GoogleLoeschungRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.LadenLoeschung;
import com.example.stemplekarte.service.RewardService;
import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.http.LowLevelHttpResponse;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import com.google.api.services.walletobjects.Walletobjects;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Nach dem Loeschen steht bei Google nichts mehr vom Kunden, und der
 * Einmal-Lauf nimmt Altobjekten ohne Nutzer den Namen.
 *
 * Echte Datenbank und echter Google-Client; am anderen Ende der Leitung sitzt
 * ein kleiner Google-Nachbau, der patch (null loescht) und update (Fehlendes
 * wird geleert) so behandelt wie in der Doku beschrieben. Nichts geht ins Netz.
 */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:googleleeren;DB_CLOSE_DELAY=-1",
        "GOOGLE_ALTKARTEN_STOPPEN_AKTIV=true"})
@ExtendWith(OutputCaptureExtension.class)
class GoogleLeerenTest {

    private static final String NAME = "Maxi Muster";

    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;
    @Autowired private CustomerCardRepository kundenkarten;
    @Autowired private GoogleLoeschungRepository offen;
    @Autowired private CustomerService kundenDienst;
    @Autowired private LadenLoeschung ladenLoeschung;
    @Autowired private WalletEntwertung entwertung;
    @Autowired private RewardService rewards;
    @Autowired private AppProperties props;
    @Autowired private JdbcTemplate sql;
    @Autowired private GoogleWalletService echterDienst;

    private final Map<String, JsonObject> beiGoogle = new TreeMap<>();
    private final List<String> aufrufe = new ArrayList<>();
    /** Fehler fuer alle Anfragen; 0 = keiner. */
    private int stoerung;
    private Runnable vorPatch = () -> { };

    private GoogleWalletService google;
    private GoogleLoeschungen loeschungen;
    private final List<Long> pausen = new ArrayList<>();
    private GoogleTakt takt;
    private Shop shop;
    private Card karte;

    @BeforeEach
    void aufbau() throws Exception {
        sql.update("delete from google_loeschungen");
        sql.update("update customer_cards set google_geholt = false");
        var schluessel = KeyPairGenerator.getInstance("RSA");
        schluessel.initialize(2048);
        var creds = ServiceAccountCredentials.newBuilder().setClientEmail("test@test.invalid")
                .setPrivateKey(schluessel.generateKeyPair().getPrivate()).build();
        MockHttpTransport leitung = new MockHttpTransport() {
            @Override
            public LowLevelHttpRequest buildRequest(String method, String url) {
                return new MockLowLevelHttpRequest(url) {
                    @Override
                    public LowLevelHttpResponse execute() throws IOException {
                        return nachbau(method, url, getContentAsString());
                    }
                };
            }
        };
        google = new GoogleWalletService(props, kundenkarten, rewards, creds,
                new Walletobjects.Builder(leitung, GsonFactory.getDefaultInstance(), null).setApplicationName("Test").build());
        google.altkartenStoppen(true);
        long[] uhr = {0};
        takt = new GoogleTakt() {
            @Override long jetztMs() { return uhr[0]; }
            @Override void schlafe(long ms) { pausen.add(ms); uhr[0] += ms; }
        };
        loeschungen = new GoogleLoeschungen(offen, kundenkarten, google, takt);
        entwertung.executor(Runnable::run);
        entwertung.googleLoeschungen(loeschungen);

        shop = shops.save(Shop.create("leer-" + UUID.randomUUID() + "@test.invalid", "hash", "Laden", 3));
        karte = cards.save(Card.create(shop, "Kaffeekarte", "x", 10, "Kaffee"));
    }

    private MockLowLevelHttpResponse nachbau(String method, String url, String body) {
        String id = url.replaceAll(".*/(loyaltyObject|loyaltyClass)/?", "").replaceAll("\\?.*", "");
        if (url.contains("/loyaltyClass")) return antwort(200, "{}");
        aufrufe.add(method);
        if (stoerung != 0) return antwort(stoerung, "{}");
        if (method.equals("POST")) {
            JsonObject neu = JsonParser.parseString(body).getAsJsonObject();
            beiGoogle.put(neu.get("id").getAsString(), neu);
            return antwort(200, neu.toString());
        }
        if (method.equals("PATCH")) vorPatch.run();
        JsonObject da = beiGoogle.get(id);
        if (da == null) return antwort(404, "{}");
        if (method.equals("PUT")) {
            JsonObject neu = JsonParser.parseString(body).getAsJsonObject();
            if (da.has("hasUsers")) neu.add("hasUsers", da.get("hasUsers"));
            beiGoogle.put(id, neu);
        } else if (method.equals("PATCH")) {
            for (Map.Entry<String, JsonElement> f : JsonParser.parseString(body).getAsJsonObject().entrySet()) {
                if (f.getValue().isJsonNull()) da.remove(f.getKey());
                else da.add(f.getKey(), f.getValue());
            }
        }
        return antwort(200, beiGoogle.get(id).toString());
    }

    private static MockLowLevelHttpResponse antwort(int status, String json) {
        return new MockLowLevelHttpResponse().setStatusCode(status).setContentType("application/json").setContent(json);
    }

    private CustomerCard kunde() {
        Customer c = customers.save(Customer.create(NAME, UUID.randomUUID() + "@test.invalid"));
        return kundenkarten.save(CustomerCard.create(c, karte));
    }

    /** Karte von vor dem Merker, mit dem Objekt, das das Anzeigen der Seite frueher anlegte. */
    private CustomerCard altbestand(Boolean hasUsers) {
        CustomerCard cc = kunde();
        objekt(cc, hasUsers);
        sql.update("update customer_cards set google_geholt = null where id = ?", cc.getId());
        return cc;
    }

    private void objekt(CustomerCard cc, Boolean hasUsers) {
        google.generateSaveUrl(cc);
        JsonObject o = bei(cc);
        o.add("messages", JsonParser.parseString("[{\"id\":\"winback\",\"body\":\"Wir vermissen dich\"}]"));
        if (hasUsers != null) o.addProperty("hasUsers", hasUsers);
        aufrufe.clear();
        pausen.clear();
    }

    private JsonObject bei(CustomerCard cc) {
        return beiGoogle.get(props.google().issuerId() + "." + cc.getId().replace("-", "_"));
    }

    private GoogleNamenLauf lauf(boolean aktiv) {
        return new GoogleNamenLauf(kundenkarten, google, takt, aktiv);
    }

    private void nurNochHuelle(CustomerCard cc) {
        assertThat(bei(cc).keySet()).isSubsetOf("id", "classId", "state", "hasUsers");
        assertThat(bei(cc).get("state").getAsString()).isEqualTo("EXPIRED");
    }

    // ── Loeschen ────────────────────────────────────────────────────────

    @Test
    void kundeGeloescht_beiGoogleBleibtNurEineLeereHuelle(CapturedOutput log) {
        CustomerCard cc = kunde();
        objekt(cc, true);
        assertThat(bei(cc).toString()).contains(NAME, cc.getCustomer().getId(), "barcode", "loyaltyPoints");
        int bisher = log.getAll().length();

        kundenDienst.deleteCustomerData(cc.getCustomer().getId());

        nurNochHuelle(cc);
        assertThat(log.getAll().substring(bisher)).contains("[GOOGLE-LOESCHUNG] Sofort: karten=1 geleert=1")
                .doesNotContain(NAME);
        // Bleibt fuer die Nachkontrolle vorgemerkt.
        assertThat(offen.existsById(cc.getId())).isTrue();
    }

    @Test
    void nieGedrueckt_aberObjektVonAelteremServerstand_wirdGeleert() {
        CustomerCard cc = kunde();
        objekt(cc, false);
        sql.update("update customer_cards set google_geholt = false, google_geholt_am = null where id = ?", cc.getId());
        kundenDienst.deleteCustomerData(cc.getCustomer().getId());
        nurNochHuelle(cc);
    }

    @Test
    void keinObjekt_wirdNichtAngelegt() {
        CustomerCard cc = kunde();
        kundenDienst.deleteCustomerData(cc.getCustomer().getId());
        assertThat(aufrufe).containsExactly("GET");
        assertThat(beiGoogle).isEmpty();
    }

    @Test
    void ladenGeloescht_alleKartenGeleert() {
        CustomerCard a = kunde();
        CustomerCard b = kunde();
        objekt(a, true);
        objekt(b, false);
        ladenLoeschung.loesche(shop.getId());
        nurNochHuelle(a);
        nurNochHuelle(b);
    }

    @Test
    void karteNurDeaktiviert_nameBleibt() {
        CustomerCard cc = kunde();
        objekt(cc, true);
        entwertung.google(google);
        entwertung.karteDeaktiviert(karte);
        assertThat(bei(cc).get("state").getAsString()).isEqualTo("EXPIRED");
        assertThat(bei(cc).get("accountName").getAsString()).isEqualTo(NAME);
    }

    @Test
    void googleNichtErreichbar_nachkontrolleHoltEsNach() {
        CustomerCard cc = kunde();
        objekt(cc, true);
        stoerung = 503;
        kundenDienst.deleteCustomerData(cc.getCustomer().getId());
        assertThat(bei(cc).toString()).contains(NAME);

        Instant spaeter = Instant.now().plus(Duration.ofHours(2));
        loeschungen.nachkontrolle(spaeter);
        assertThat(offen.existsById(cc.getId())).isTrue();

        stoerung = 0;
        loeschungen.nachkontrolle(spaeter);
        nurNochHuelle(cc);
        assertThat(offen.existsById(cc.getId())).isFalse();
    }

    @Test
    void nachkontrolle_faengtUpdateAbDasBeimLoeschenUnterwegsWar() {
        CustomerCard cc = kunde();
        objekt(cc, true);
        kundenDienst.deleteCustomerData(cc.getCustomer().getId());
        bei(cc).addProperty("accountName", NAME);

        // Vor Ablauf der Stunde noch nicht.
        loeschungen.nachkontrolle(Instant.now());
        assertThat(bei(cc).has("accountName")).isTrue();

        loeschungen.nachkontrolle(Instant.now().plus(Duration.ofHours(2)));
        nurNochHuelle(cc);
        assertThat(offen.count()).isZero();
    }

    @Test
    void nachkontrolle_brichtBeiStoerungAb() {
        Instant frueher = Instant.now().minus(Duration.ofHours(3));
        for (int i = 0; i < 12; i++) {
            offen.save(com.example.stemplekarte.model.GoogleLoeschung.von("CC-" + (100 + i), frueher));
        }
        stoerung = 429;
        loeschungen.nachkontrolle(Instant.now());
        assertThat(aufrufe).hasSize(GoogleLoeschungen.FEHLER_GRENZE);
        assertThat(offen.count()).isEqualTo(12);
    }

    @Test
    void karteGibtEsNoch_wirdNieGeleert_vormerkungWeg(CapturedOutput log) {
        CustomerCard cc = kunde();
        objekt(cc, true);
        loeschungen.vormerken(List.of(cc.getId()));
        loeschungen.sofort(List.of(cc.getId()));
        assertThat(offen.existsById(cc.getId())).isFalse();

        offen.save(com.example.stemplekarte.model.GoogleLoeschung.von(cc.getId(), Instant.now().minus(Duration.ofHours(3))));
        loeschungen.nachkontrolle(Instant.now());

        assertThat(offen.existsById(cc.getId())).isFalse();
        assertThat(aufrufe).isEmpty();
        assertThat(bei(cc).get("accountName").getAsString()).isEqualTo(NAME);
        assertThat(log).contains("Vormerkung verworfen");
    }

    // ── Einmal-Lauf ─────────────────────────────────────────────────────

    @Test
    void lauf_aus_keinAufruf() {
        CustomerCard cc = altbestand(false);
        lauf(false).lauf();
        assertThat(aufrufe).isEmpty();
        assertThat(bei(cc).toString()).contains(NAME);
    }

    @Test
    void langerLauf_haeltDenSchedulerNichtAuf_undLaeuftNieDoppelt() throws Exception {
        var laeuft = new java.util.concurrent.atomic.AtomicBoolean();
        var starts = new java.util.concurrent.atomic.AtomicInteger();
        var weiter = new java.util.concurrent.CountDownLatch(1);
        Runnable lang = () -> {
            starts.incrementAndGet();
            try { weiter.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        };
        GoogleTakt.imHintergrund("test", laeuft, lang);
        GoogleTakt.imHintergrund("test", laeuft, lang);
        assertThat(laeuft).isTrue();
        weiter.countDown();
        for (int i = 0; i < 200 && laeuft.get(); i++) Thread.sleep(10);
        assertThat(laeuft).isFalse();
        assertThat(starts).hasValue(1);
    }

    @Test
    void schalterKommtAusDerUmgebungAn_auchDurchDenProxy() {
        assertThat(org.springframework.aop.support.AopUtils.isAopProxy(echterDienst)).isTrue();
        assertThat(echterDienst.altkartenStoppen()).isTrue();
    }

    @Test
    void lauf_anAberAltkartenSchalterAus_keinAufruf(CapturedOutput log) {
        CustomerCard cc = altbestand(false);
        google.altkartenStoppen(false);
        lauf(true).lauf();
        lauf(true).starte();
        assertThat(aufrufe).isEmpty();
        assertThat(bei(cc).toString()).contains(NAME);
        assertThat(log).contains("erst GOOGLE_ALTKARTEN_STOPPEN_AKTIV einschalten");
    }

    @Test
    void lauf_leertNurDenNamenUndNurOhneNutzer(CapturedOutput log) {
        CustomerCard ohneNutzer = altbestand(false);
        CustomerCard mitNutzer = altbestand(true);
        CustomerCard ohneAngabe = altbestand(null);
        CustomerCard keinObjekt = kunde();
        sql.update("update customer_cards set google_geholt = null where id = ?", keinObjekt.getId());
        CustomerCard neueKarte = kunde();
        var vorher = new java.util.HashSet<>(bei(ohneNutzer).keySet());
        int bisher = log.getAll().length();

        lauf(true).lauf();

        vorher.remove("accountName");
        assertThat(bei(ohneNutzer).keySet()).isEqualTo(vorher);
        assertThat(bei(mitNutzer).get("accountName").getAsString()).isEqualTo(NAME);
        assertThat(bei(ohneAngabe).get("accountName").getAsString()).isEqualTo(NAME);
        assertThat(bei(keinObjekt)).isNull();
        assertThat(aufrufe).doesNotContain("POST", "PUT").filteredOn("PATCH"::equals).hasSize(1);
        String neu = log.getAll().substring(bisher);
        assertThat(neu).contains("[GOOGLE-NAMEN] Lauf fertig")
                .contains("GELEERT=1", "MIT_NUTZER=1", "OHNE_ANGABE=1", "KEIN_OBJEKT=1")
                .doesNotContain(NAME, "CC-", "CC_", "CUST-");
        assertThat(neueKarte.getGoogleAltlastAm()).isNull();

        // Zweiter Lauf: alles abgehakt.
        aufrufe.clear();
        lauf(true).lauf();
        assertThat(aufrufe).isEmpty();
    }

    @Test
    void lauf_hoechstensFuenfAnfragenJeSekunde() {
        for (int i = 0; i < 3; i++) altbestand(false);
        lauf(true).lauf();
        assertThat(aufrufe).hasSize(6);
        // Zwischen sechs Anfragen liegen mindestens fuenf volle Abstaende.
        assertThat(pausen).hasSizeGreaterThanOrEqualTo(5).allMatch(ms -> ms == 200);
    }

    @Test
    void lauf_nachStoerungGehtEsWeiter() {
        List<CustomerCard> alle = new ArrayList<>();
        for (int i = 0; i < 7; i++) alle.add(altbestand(false));
        stoerung = 500;
        lauf(true).lauf();
        assertThat(aufrufe).hasSize(GoogleLoeschungen.FEHLER_GRENZE);
        assertThat(alle).allMatch(cc -> bei(cc).has("accountName"));

        stoerung = 0;
        lauf(true).lauf();
        assertThat(alle).noneMatch(cc -> bei(cc).has("accountName"));
    }

    @Test
    void lauf_kundeDruecktGenauDazwischen_nameKommtZurueck() {
        CustomerCard cc = altbestand(false);
        vorPatch = () -> {
            vorPatch = () -> { };
            kundenkarten.googleGeholt(cc.getId(), Instant.now());
        };
        lauf(true).lauf();
        assertThat(bei(cc).get("accountName").getAsString()).isEqualTo(NAME);
    }

    @Test
    void nachDemLauf_erneutesSpeichernSchreibtDenNamenWieder() {
        CustomerCard cc = altbestand(false);
        lauf(true).lauf();
        assertThat(bei(cc).has("accountName")).isFalse();
        google.generateSaveUrl(cc);
        assertThat(bei(cc).get("accountName").getAsString()).isEqualTo(NAME);
        assertThat(bei(cc).get("state").getAsString()).isEqualTo("ACTIVE");
    }

    @Test
    void nachDemLauf_ueberAltenLinkGespeichert_naechsterStempelSchreibtDenNamen() {
        CustomerCard cc = altbestand(false);
        lauf(true).lauf();
        bei(cc).addProperty("hasUsers", true);
        google.notifyUpdate(cc.getId(), GoogleWalletService.Meldung.KEINE);
        assertThat(bei(cc).get("accountName").getAsString()).isEqualTo(NAME);
    }
}
