package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.GoogleRueckmeldungNonce;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.CustomerRepository;
import com.example.stemplekarte.repository.GoogleRueckmeldungNonceRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Rueckmeldung von Google Wallet (Speichern/Loeschen): Signatur wie bei Google
 * (ECv2SigningOnly) mit eigenen Test-Schluesseln gebaut, Ende-zu-Ende ueber
 * den Endpunkt bis in die Datenbank.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:googlerueckmeldung;DB_CLOSE_DELAY=-1",
        "stempelkarte.google.issuer-id=" + GoogleRueckmeldungTest.ISSUER
})
@AutoConfigureMockMvc
class GoogleRueckmeldungTest {

    static final String ISSUER = "3388000000099";
    private static final String PFAD = "/api/google-wallet/rueckmeldung";
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final KeyPair WURZEL = ec();
    private static final KeyPair ZWISCHEN = ec();

    @Autowired private MockMvc mvc;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private CustomerRepository customers;
    @Autowired private CustomerCardRepository customerCards;
    @Autowired private GoogleRueckmeldungNonceRepository nonces;
    @Autowired private GoogleRueckmeldung rueckmeldung;
    @MockitoBean private GoogleRueckmeldungSchluessel schluessel;

    private Shop shop;
    private CustomerCard cc;

    @BeforeEach
    void aufbau() {
        when(schluessel.aktuelle()).thenReturn(List.of(wurzel(WURZEL, Duration.ofDays(30))));
        shop = shops.save(Shop.create("gr-" + UUID.randomUUID() + "@test.invalid", "hash", "Laden", 3));
        Card karte = cards.save(Card.create(shop, "Kaffeekarte", "x", 10, "Kaffee"));
        Customer k = customers.save(Customer.create("Kunde", UUID.randomUUID() + "@test.invalid"));
        cc = customerCards.save(CustomerCard.create(k, karte));
    }

    // ── Bausteine wie bei Google ─────────────────────────────────────────

    private static KeyPair ec() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
            g.initialize(new ECGenParameterSpec("secp256r1"));
            return g.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static GoogleRueckmeldungSignatur.Schluessel wurzel(KeyPair kp, Duration gueltig) {
        return new GoogleRueckmeldungSignatur.Schluessel(kp.getPublic(), System.currentTimeMillis() + gueltig.toMillis());
    }

    /** Laenge als 4 Byte little-endian, dann UTF-8 - von Hand, nicht ueber den Code unter Test. */
    private static byte[] teile(String... s) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String t : s) {
            byte[] b = t.getBytes(StandardCharsets.UTF_8);
            int n = b.length;
            out.write(n & 0xff);
            out.write((n >> 8) & 0xff);
            out.write((n >> 16) & 0xff);
            out.write((n >> 24) & 0xff);
            out.writeBytes(b);
        }
        return out.toByteArray();
    }

    private static String sig(PrivateKey key, byte[] daten) throws Exception {
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(key);
        s.update(daten);
        return Base64.getEncoder().encodeToString(s.sign());
    }

    private record Bau(KeyPair wurzel, long zwischenAblauf, String empfaenger, String protokoll) {
        static Bau normal() {
            return new Bau(WURZEL, System.currentTimeMillis() + Duration.ofDays(1).toMillis(), ISSUER, "ECv2SigningOnly");
        }
    }

    private static String token(Bau b, String nachricht) throws Exception {
        String signedKey = JSON.writeValueAsString(JSON.createObjectNode()
                .put("keyValue", Base64.getEncoder().encodeToString(ZWISCHEN.getPublic().getEncoded()))
                .put("keyExpiration", String.valueOf(b.zwischenAblauf())));
        ObjectNode t = JSON.createObjectNode();
        t.put("protocolVersion", b.protokoll());
        t.put("signature", sig(ZWISCHEN.getPrivate(), teile("GooglePayPasses", b.empfaenger(), b.protokoll(), nachricht)));
        ObjectNode zw = t.putObject("intermediateSigningKey");
        zw.put("signedKey", signedKey);
        zw.putArray("signatures").add(sig(b.wurzel().getPrivate(), teile("GooglePayPasses", b.protokoll(), signedKey)));
        t.put("signedMessage", nachricht);
        return JSON.writeValueAsString(t);
    }

    private String klasse() {
        return ISSUER + ".shop_" + shop.getId().replace("-", "_");
    }

    private String objekt() {
        return ISSUER + "." + cc.getId().replace("-", "_");
    }

    private static String nachricht(String classId, String objectId, String typ, long ablauf, String nonce) throws Exception {
        return JSON.writeValueAsString(JSON.createObjectNode()
                .put("classId", classId).put("objectId", objectId).put("expTimeMillis", ablauf)
                .put("eventType", typ).put("nonce", nonce));
    }

    private static long inEinerStunde() {
        return System.currentTimeMillis() + Duration.ofHours(1).toMillis();
    }

    private String nachricht(String typ) throws Exception {
        return nachricht(klasse(), objekt(), typ, inEinerStunde(), UUID.randomUUID().toString());
    }

    private void senden(String body, ResultMatcher erwartet) throws Exception {
        mvc.perform(post(PFAD).contentType(MediaType.APPLICATION_JSON).content(body)
                        .header("User-Agent", "Googlebot"))
                .andExpect(erwartet);
    }

    private CustomerCard frisch() {
        return customerCards.findById(cc.getId()).orElseThrow();
    }

    // ── Gueltig ──────────────────────────────────────────────────────────

    @Test
    void save_ohneLogin_setztMerker() throws Exception {
        assertThat(frisch().getGoogleGespeichert()).isNull();

        senden(token(Bau.normal(), nachricht("save")), status().isOk());

        assertThat(frisch().getGoogleGespeichert()).isTrue();
        assertThat(frisch().getGoogleGespeichertAm()).isNotNull();
        // googleGeholt bleibt, wie er war: nur der Knopf setzt ihn
        assertThat(frisch().getGoogleGeholt()).isFalse();
    }

    @Test
    void del_nachSave_setztMerkerAufFalse() throws Exception {
        senden(token(Bau.normal(), nachricht("save")), status().isOk());
        senden(token(Bau.normal(), nachricht(klasse(), objekt(), "del", inEinerStunde() + 1000, "n-del")), status().isOk());

        assertThat(frisch().getGoogleGespeichert()).isFalse();
    }

    @Test
    void guthabenKarte_eigeneKlasse() throws Exception {
        Card g = cards.save(Card.createBalance(shop, "Guthaben", "x"));
        cc = customerCards.save(CustomerCard.create(customers.save(Customer.createOhneMail()), g));
        String klasse = ISSUER + ".guthaben_" + g.getId().replace("-", "_");

        senden(token(Bau.normal(), nachricht(klasse, objekt(), "save", inEinerStunde(), "n-g")), status().isOk());

        assertThat(frisch().getGoogleGespeichert()).isTrue();
    }

    @Test
    void expTimeMillisAlsText_wirdGelesen() throws Exception {
        String n = JSON.writeValueAsString(JSON.createObjectNode()
                .put("classId", klasse()).put("objectId", objekt()).put("expTimeMillis", String.valueOf(inEinerStunde()))
                .put("eventType", "save").put("nonce", "n-text"));
        senden(token(Bau.normal(), n), status().isOk());
        assertThat(frisch().getGoogleGespeichert()).isTrue();
    }

    // ── Doppelt / Reihenfolge ────────────────────────────────────────────

    @Test
    void doppelteNonce_wirdVerworfen() throws Exception {
        long t = inEinerStunde();
        String save = token(Bau.normal(), nachricht(klasse(), objekt(), "save", t, "n-1"));
        senden(save, status().isOk());
        senden(token(Bau.normal(), nachricht(klasse(), objekt(), "del", t + 5000, "n-2")), status().isOk());
        assertThat(frisch().getGoogleGespeichert()).isFalse();

        // Google stellt das alte save noch einmal zu: 200, aber keine Wirkung
        senden(save, status().isOk());

        assertThat(frisch().getGoogleGespeichert()).isFalse();
        assertThat(rueckmeldung.verarbeiten(save)).isEqualTo(GoogleRueckmeldung.Ergebnis.DOPPELT);
    }

    @Test
    void aeltereMeldung_ueberschreibtNeuereNicht() throws Exception {
        long t = inEinerStunde();
        senden(token(Bau.normal(), nachricht(klasse(), objekt(), "del", t + 5000, "n-neu")), status().isOk());
        // spaet zugestelltes, frueheres save (andere nonce)
        String alt = token(Bau.normal(), nachricht(klasse(), objekt(), "save", t, "n-alt"));
        assertThat(rueckmeldung.verarbeiten(alt)).isEqualTo(GoogleRueckmeldung.Ergebnis.VERALTET);

        assertThat(frisch().getGoogleGespeichert()).isFalse();
    }

    // ── Ungueltig: 400, nichts geaendert ─────────────────────────────────

    private void abgelehnt(String body) throws Exception {
        senden(body, status().isBadRequest());
        assertThat(frisch().getGoogleGespeichert()).isNull();
    }

    @Test
    void falscheSignatur_nachrichtVeraendert() throws Exception {
        String echt = nachricht("del");
        String token = token(Bau.normal(), echt).replace("\\\"del\\\"", "\\\"save\\\"");
        assertThat(token).contains("save");
        abgelehnt(token);
    }

    @Test
    void falscheSignatur_fremderWurzelschluessel() throws Exception {
        when(schluessel.neuLaden()).thenReturn(false);
        abgelehnt(token(new Bau(ec(), System.currentTimeMillis() + 60_000, ISSUER, "ECv2SigningOnly"), nachricht("save")));
    }

    @Test
    void keineSchluesselVonGoogle_503_googleSchicktSpaeterNochmal() throws Exception {
        when(schluessel.aktuelle()).thenReturn(List.of());
        when(schluessel.neuLaden()).thenReturn(false);
        senden(token(Bau.normal(), nachricht("save")), status().isServiceUnavailable());
    }

    @Test
    void wurzelschluesselAbgelaufen() throws Exception {
        when(schluessel.aktuelle()).thenReturn(List.of(wurzel(WURZEL, Duration.ofSeconds(-1))));
        abgelehnt(token(Bau.normal(), nachricht("save")));
    }

    @Test
    void zwischenschluesselAbgelaufen() throws Exception {
        abgelehnt(token(new Bau(WURZEL, System.currentTimeMillis() - 1000, ISSUER, "ECv2SigningOnly"), nachricht("save")));
    }

    @Test
    void falscherEmpfaenger() throws Exception {
        abgelehnt(token(new Bau(WURZEL, System.currentTimeMillis() + 60_000, "999999", "ECv2SigningOnly"), nachricht("save")));
    }

    @Test
    void falschesProtokoll() throws Exception {
        abgelehnt(token(new Bau(WURZEL, System.currentTimeMillis() + 60_000, ISSUER, "ECv2"), nachricht("save")));
    }

    @Test
    void abgelaufeneNachricht() throws Exception {
        abgelehnt(token(Bau.normal(), nachricht(klasse(), objekt(), "save", System.currentTimeMillis() - 1000, "n-alt")));
    }

    @Test
    void fremdeKlasse() throws Exception {
        String fremd = "1111." + "shop_x";
        abgelehnt(token(Bau.normal(), nachricht(fremd, objekt(), "save", inEinerStunde(), "n-f")));
    }

    @Test
    void fremdesObjekt() throws Exception {
        abgelehnt(token(Bau.normal(), nachricht(klasse(), "1111." + cc.getId().replace("-", "_"), "save",
                inEinerStunde(), "n-o")));
    }

    @Test
    void unbekannterEventType() throws Exception {
        abgelehnt(token(Bau.normal(), nachricht(klasse(), objekt(), "update", inEinerStunde(), "n-u")));
    }

    @Test
    void keinJson_leer_zuGross() throws Exception {
        abgelehnt("kein json");
        mvc.perform(post(PFAD)).andExpect(status().isBadRequest());
        abgelehnt("{\"a\":\"" + "x".repeat(20_000) + "\"}");
    }

    @Test
    void schluesselGewechselt_einmalNeuGeholt() throws Exception {
        KeyPair neueWurzel = ec();
        when(schluessel.neuLaden()).thenReturn(true);
        // erst die alte Liste, nach dem Neuladen die neue
        when(schluessel.aktuelle()).thenReturn(List.of(wurzel(WURZEL, Duration.ofDays(1))),
                List.of(wurzel(neueWurzel, Duration.ofDays(1))));

        senden(token(new Bau(neueWurzel, System.currentTimeMillis() + 60_000, ISSUER, "ECv2SigningOnly"),
                nachricht("save")), status().isOk());

        assertThat(frisch().getGoogleGespeichert()).isTrue();
    }

    // ── Angenommen ohne Wirkung ──────────────────────────────────────────

    @Test
    void unbekannteKarte_200_nichtsPassiert() throws Exception {
        String unbekannt = ISSUER + ".CC_00000000";
        senden(token(Bau.normal(), nachricht(klasse(), unbekannt, "save", inEinerStunde(), "n-x")), status().isOk());
        assertThat(frisch().getGoogleGespeichert()).isNull();
    }

    @Test
    void klassePasstNichtZurKarte_200_nichtsPassiert() throws Exception {
        String andere = ISSUER + ".shop_anderer_laden";
        senden(token(Bau.normal(), nachricht(andere, objekt(), "save", inEinerStunde(), "n-k")), status().isOk());
        assertThat(frisch().getGoogleGespeichert()).isNull();
    }

    // ── Aufraeumen ───────────────────────────────────────────────────────

    @Test
    void aufraeumen_loeschtNurAbgelaufeneNonces() {
        nonces.save(new GoogleRueckmeldungNonce("a".repeat(64), Instant.now().minus(Duration.ofDays(3))));
        nonces.save(new GoogleRueckmeldungNonce("b".repeat(64), Instant.now().plus(Duration.ofHours(1))));

        rueckmeldung.aufraeumen();

        assertThat(nonces.existsById("a".repeat(64))).isFalse();
        assertThat(nonces.existsById("b".repeat(64))).isTrue();
    }

    // ── Zugang ───────────────────────────────────────────────────────────

    @Test
    void nurPostIstOffen_restBleibtZu() throws Exception {
        mvc.perform(get(PFAD)).andExpect(status().isForbidden());
        mvc.perform(post("/api/google-wallet/anderes")).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/google-wallet/rueckmeldung-nachziehen")).andExpect(status().isForbidden());
    }

    @Test
    void robotsTxt_gibtNurDieseAdresseFuerGooglebotFrei() throws Exception {
        String robots = mvc.perform(get("/robots.txt")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString().replace("\r\n", "\n");
        assertThat(robots).contains("User-agent: Googlebot\nAllow: " + PFAD + "\nDisallow: /")
                .contains("User-agent: *\nDisallow: /");
    }

    // ── Baustein der Signatur ────────────────────────────────────────────

    @Test
    void verketten_laengeLittleEndian() {
        assertThat(GoogleRueckmeldungSignatur.verketten("ab", "")).containsExactly(2, 0, 0, 0, 'a', 'b', 0, 0, 0, 0);
    }

    @Test
    void wurzelnAusJson_nurPassendesProtokollMitAblauf() throws Exception {
        String key = Base64.getEncoder().encodeToString(WURZEL.getPublic().getEncoded());
        String json = "{\"keys\":[{\"keyValue\":\"" + key + "\",\"protocolVersion\":\"ECv2SigningOnly\",\"keyExpiration\":\"1798230033599\"},"
                + "{\"keyValue\":\"" + key + "\",\"protocolVersion\":\"ECv2\",\"keyExpiration\":\"1798230033599\"},"
                + "{\"keyValue\":\"" + key + "\",\"protocolVersion\":\"ECv2SigningOnly\"},"
                + "{\"keyValue\":\"kaputt\",\"protocolVersion\":\"ECv2SigningOnly\",\"keyExpiration\":\"1\"}]}";
        var w = GoogleRueckmeldungSignatur.wurzelnAusJson(json, JSON);
        assertThat(w).hasSize(1);
        assertThat(w.get(0).ablaufMillis()).isEqualTo(1798230033599L);
    }
}
