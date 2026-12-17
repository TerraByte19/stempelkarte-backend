package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.GuthabenKonto;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.model.AppleDeviceRegistration;
import com.example.stemplekarte.security.ApiKeyFilter;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.ApiKeyService;
import com.example.stemplekarte.service.Drossel;
import com.example.stemplekarte.service.GuthabenErsatz;
import com.example.stemplekarte.service.GuthabenRegeln;
import com.example.stemplekarte.service.GuthabenTestBasis;
import com.example.stemplekarte.service.QrPayload;
import com.example.stemplekarte.wallet.GuthabenWallet;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Zahlcode und Seitencode einer Guthabenkarte. Haelt fest: bezahlt wird nur
 * mit dem Zahlcode aus dem QR-Code; Kartennummer, Kunden-ID und Karten-ID, die
 * in Webhooks, Listen und im Wallet stehen, zahlen nichts, zeigen nichts und
 * oeffnen keine Seite; falsche Codes werden je Geraet gebremst; und keiner der
 * beiden Codes taucht in Logs, Webhooks, Exporten oder Antworten auf. Den
 * Seitencode geben nur die Wege heraus, deren Zweck die Kartenadresse ist.
 */
@ExtendWith(OutputCaptureExtension.class)
class GuthabenCodesTest extends GuthabenTestBasis {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired private MockMvc mvc;
    @Autowired private StaffTokenRepository staff;
    @Autowired private JwtService jwt;
    @Autowired private ApiKeyService apiKeys;
    @Autowired private AppleDeviceRepository geraete;
    @Autowired private GuthabenErsatz ersatz;
    @Autowired private GuthabenWallet wallet;
    @Autowired @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping adressen;

    private String geraet(Shop s) { return staff.save(StaffToken.create(s, "Kasse 1", StaffToken.ROLLE_MITARBEITER)).getToken(); }

    private String inhaber(Shop s) { return "Bearer " + jwt.generateToken(s.getId(), s.getEmail(), s.getTokenVersion()); }

    private String support(Shop s) { return "Bearer " + jwt.generateSupportToken(s.getId(), s.getTokenVersion()); }

    private MockHttpServletResponse ruf(MockHttpServletRequestBuilder r) throws Exception {
        MvcResult e = mvc.perform(r).andReturn();
        if (e.getRequest().isAsyncStarted() && !e.getRequest().getRequestURI().endsWith("/stream")
                && !e.getRequest().getRequestURI().endsWith("/live")) e = mvc.perform(asyncDispatch(e)).andReturn();
        e.getResponse().setCharacterEncoding(StandardCharsets.UTF_8.name());
        return e.getResponse();
    }

    /** Alles, was ein Scanner mit einem QR-Inhalt schicken kann. */
    private MockHttpServletResponse scanner(String pfad, String geraet, String qr) throws Exception {
        String body = "{\"qrPayload\":" + JSON.writeValueAsString(qr) + ",\"amountCents\":100,\"idempotencyKey\":\"" + key()
                + "\",\"bookingId\":\"GB-X\",\"count\":1,\"rewardId\":\"RW-X\",\"reason\":\"x\"}";
        return ruf(post(pfad).header("X-Staff-Token", geraet).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static final List<String> GUTHABEN_WEGE = List.of("/api/guthaben/stand", "/api/guthaben/verlauf",
            "/api/guthaben/aufladen", "/api/guthaben/abbuchen", "/api/guthaben/storno", "/api/guthaben/kartenlink");

    // ── Bezahlen ────────────────────────────────────────────────────────

    @Test
    void kartennummerUndKennungen_zahlenNicht_undVerratenNichts() throws Exception {
        Shop s = laden("Nur Zahlcode");
        karte(s);
        CustomerCard cc = kunde(s, 1234);
        jdbc.update("update customers set name = 'Geheimname' where id = ?", cc.getCustomer().getId());
        String g = geraet(s);
        for (String alt : alteFormen(cc)) {
            for (String pfad : GUTHABEN_WEGE) {
                MockHttpServletResponse a = scanner(pfad, g, alt);
                assertThat(a.getStatus()).as(pfad).isEqualTo(400);
                assertThat(JSON.readTree(a.getContentAsString()).size()).as(pfad).isEqualTo(1);
                assertThat(a.getContentAsString()).as(pfad).doesNotContain("Geheimname", "1234", "12,34", cc.getId());
            }
        }
        stimmt(cc, 1234);
        assertThat(scanner("/api/guthaben/stand", g, qr(cc)).getContentAsString()).contains("\"standCents\":1234");
    }

    @Test
    void zahlcode_aufAllenAnderenScanwegen_klareAbsageOhneCode() throws Exception {
        Shop s = laden("Andere Wege");
        karte(s);
        CustomerCard cc = kunde(s, 1234);
        String g = geraet(s), code = konten.findById(cc.getId()).orElseThrow().getZahlCode();
        for (String pfad : List.of("/api/scan", "/api/scan/state", "/api/scan/aufladen", "/api/scan/willkommen",
                "/api/points/earn", "/api/points/redeem")) {
            MockHttpServletResponse a = scanner(pfad, g, qr(cc));
            assertThat(a.getStatus()).as(pfad).isEqualTo(400);
            assertThat(a.getContentAsString()).as(pfad).contains(GuthabenRegeln.NICHT_STEMPELN).doesNotContain(code);
        }
        stimmt(cc, 1234);
    }

    /**
     * Der Zahlcode ohne "SG:" (abgetippt, oder die Scanner-App schneidet den
     * Vorsatz ab). Bis 12/2026 lief er in den JSON-Leser, und dessen Meldung
     * ("Unrecognized token '<Code>': was expecting ...") ging samt Code als
     * 400 zurueck. Jetzt: fester Text, im Log nur "***".
     */
    @Test
    void nackterZahlcode_festeMeldung_ohneCodeUndParsertext(CapturedOutput log) throws Exception {
        Shop s = laden("Nackter Code");
        karte(s);
        CustomerCard cc = kunde(s, 1234);
        String g = geraet(s), code = konten.findById(cc.getId()).orElseThrow().getZahlCode();
        for (String inhalt : List.of(code, " " + code + "\n", code + "x", "x" + code, "\t" + code + " ")) {
            for (String pfad : GUTHABEN_WEGE) {
                MockHttpServletResponse a = scanner(pfad, g, inhalt);
                assertThat(a.getStatus()).as(pfad).isEqualTo(400);
                assertThat(JSON.readTree(a.getContentAsString()).get("error").asText()).as(pfad).isEqualTo(QrPayload.UNGUELTIG);
            }
            for (String pfad : List.of("/api/scan", "/api/scan/state", "/api/scan/aufladen", "/api/scan/willkommen",
                    "/api/scan/reset", "/api/points/earn", "/api/points/redeem", "/api/points/correct", "/api/points/undo",
                    "/api/filiale/korrektur/karte")) {
                MockHttpServletResponse a = scanner(pfad, g, inhalt);
                assertThat(a.getStatus()).as(pfad).isBetween(400, 499);
                assertThat(a.getContentAsString()).as(pfad).doesNotContain(code.substring(1, code.length() - 1))
                        .doesNotContain("Unrecognized", "expecting", "Source", "token '");
            }
        }
        assertThat(log.getAll()).contains("[SCAN] eingang").contains("payload=***");
        assertThat(log.getAll()).doesNotContain(code.substring(1, code.length() - 1)).doesNotContain("Unrecognized", "was expecting");
        stimmt(cc, 1234);
    }

    @Test
    void falscheCodes_bremsenDasGeraet_nichtDieAnderen() throws Exception {
        Shop s = laden("Raten");
        karte(s);
        CustomerCard cc = kunde(s, 1000);
        String g = geraet(s), anderes = geraet(s);
        // Kaputte Scans zaehlen nicht: nur ein vollstaendiger Code kann geraten sein.
        for (int i = 0; i < 25; i++) assertThat(scanner("/api/guthaben/stand", g, "SG:kaputt").getStatus()).isEqualTo(400);
        for (int i = 0; i < 20; i++) {
            String geraten = "SG:" + (UUID.randomUUID() + "" + UUID.randomUUID()).substring(0, 43);
            MockHttpServletResponse a = scanner("/api/guthaben/stand", g, geraten);
            assertThat(a.getStatus()).isEqualTo(404);
            assertThat(a.getContentAsString()).doesNotContain(geraten.substring(3));
        }
        MockHttpServletResponse zu = scanner("/api/guthaben/stand", g, qr(cc));
        assertThat(zu.getStatus()).isEqualTo(429);
        assertThat(zu.getContentAsString()).contains(Drossel.TEXT);
        assertThat(scanner("/api/guthaben/stand", anderes, qr(cc)).getStatus()).isEqualTo(200);
    }

    // ── Seite ───────────────────────────────────────────────────────────

    /**
     * Jede Adresse mit Kunden- und Karten-ID, so wie der Server sie kennt:
     * dieselbe Antwort wie bei einer Karte, die es nie gab.
     */
    @Test
    void kundenUndKartenId_alsGaebeEsDieKarteNicht() throws Exception {
        Shop s = laden("Kennungen");
        Card karte = karte(s);
        CustomerCard cc = kunde(s, 1234);
        TreeSet<String> pfade = new TreeSet<>();
        adressen.getHandlerMethods().keySet().stream()
                .filter(i -> i.getMethodsCondition().getMethods().contains(RequestMethod.GET))
                .forEach(i -> i.getPatternValues().stream()
                        .filter(p -> p.contains("{customerId}") && p.contains("{cardId}")).forEach(pfade::add));
        assertThat(pfade).contains("/karte/{customerId}/{cardId}", "/api/customer/{customerId}/card/{cardId}",
                "/api/customer/{customerId}/card/{cardId}/apple-pass", "/api/customer/{customerId}/card/{cardId}/google-wallet",
                "/api/customer/{customerId}/card/{cardId}/stream", "/api/customer/{customerId}/card/{cardId}/qr");
        String erfunden = "CARD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        for (String pfad : pfade) {
            MockHttpServletResponse echt = mitKennungen(pfad, cc, karte.getId()), nie = mitKennungen(pfad, cc, erfunden);
            assertThat(echt.getStatus()).as(pfad).isEqualTo(nie.getStatus());
            assertThat(ohneZufall(echt).replace(karte.getId(), "X")).as(pfad).isEqualTo(ohneZufall(nie).replace(erfunden, "X"));
            assertThat(echt.getHeaders("Set-Cookie")).as(pfad).isEqualTo(nie.getHeaders("Set-Cookie"));
        }
    }

    private MockHttpServletResponse mitKennungen(String pfad, CustomerCard cc, String cardId) throws Exception {
        return ruf(get(pfad.replace("{customerId}", cc.getCustomer().getId()).replace("{cardId}", cardId))
                .header("CF-Connecting-IP", UUID.randomUUID().toString()));
    }

    private static String ohneZufall(MockHttpServletResponse a) throws Exception {
        return a.getContentAsString().replaceAll("nonce=\"[^\"]*\"", "nonce");
    }

    /**
     * Neuer Zahlcode (Base32, 26 Zeichen) auch klein geschrieben, alter
     * (base64url, 43) weiter, aber nur Zeichen fuer Zeichen. Im Log keiner von beiden.
     */
    @Test
    void neuerUndAlterZahlcode_bezahlen_imLogNurSterne(CapturedOutput log) throws Exception {
        Shop s = laden("Zwei Formen");
        karte(s);
        CustomerCard neu = kunde(s, 3000), alt = kunde(s, 3000);
        String g = geraet(s), code = konten.findById(neu.getId()).orElseThrow().getZahlCode();
        assertThat(code).matches("[A-Z2-7]{26}");
        String alterCode = "aB-_" + "x9Yz".repeat(9) + "Q-_";
        assertThat(alterCode).hasSize(43);
        jdbc.update("update guthaben_konten set zahl_code = ? where customer_card_id = ?", alterCode, alt.getId());

        for (String inhalt : List.of("SG:" + code, "sg:" + code.toLowerCase(), " SG: " + code.toLowerCase() + "\n")) {
            MockHttpServletResponse a = scanner("/api/guthaben/abbuchen", g, inhalt);
            assertThat(a.getStatus()).as(inhalt.length() + " Zeichen").isEqualTo(200);
            assertThat(a.getContentAsString()).contains("\"customerCardId\":\"" + neu.getId() + "\"");
        }
        stimmt(neu, 2700);
        assertThat(scanner("/api/guthaben/abbuchen", g, "SG:" + alterCode).getStatus()).isEqualTo(200);
        stimmt(alt, 2900);
        // Der alte bleibt base64url: gross geschrieben ist es ein anderer (unbekannter) Code.
        assertThat(scanner("/api/guthaben/abbuchen", g, "SG:" + alterCode.toUpperCase()).getStatus()).isEqualTo(404);
        stimmt(alt, 2900);
        // Nackt, ohne "SG:": feste Absage, im Log nur Sterne.
        for (String nackt : List.of(code, code.toLowerCase(), alterCode)) {
            assertThat(scanner("/api/scan", g, nackt).getStatus()).isBetween(400, 499);
        }
        assertThat(log.getAll()).contains("payload=***")
                .doesNotContain(code.substring(2, 24), code.toLowerCase().substring(2, 24), alterCode.substring(4, 40));
    }

    @Test
    void zahlcodeOeffnetKeineSeite_undSeitencodeZahltNicht() throws Exception {
        Shop s = laden("Getrennt");
        karte(s);
        CustomerCard cc = kunde(s, 1000);
        GuthabenKonto k = konten.findById(cc.getId()).orElseThrow();
        assertThat(k.getZahlCode()).matches("[A-Z2-7]{26}").isNotEqualTo(k.getSeitenCode());
        assertThat(k.getSeitenCode()).matches("[A-Za-z0-9_-]{43}");
        for (String rest : List.of("", "/stand", "/live", "/apple", "/google")) {
            assertThat(ruf(get("/g/karte/" + k.getZahlCode() + rest)).getStatus()).as(rest).isEqualTo(404);
        }
        assertThat(scanner("/api/guthaben/stand", geraet(s), "SG:" + k.getSeitenCode()).getStatus()).isEqualTo(404);
        assertThat(ruf(get("/g/karte/" + k.getSeitenCode())).getStatus()).isEqualTo(200);
    }

    /** Wallet-Wege der Karte: hier ohne Zertifikat und Google-Konto, deshalb eine Fehlerseite und kein 500 als JSON. */
    @Test
    void antwortenDerKartenadresse_nieGespeichert_nieAlsHerkunftWeitergegeben() throws Exception {
        Shop s = laden("Kopfzeilen");
        karte(s);
        String seite = kartenseite(kunde(s, 1000));
        for (String pfad : List.of(seite, seite + "/stand", seite + "/live", seite + "/apple", seite + "/google",
                "/g/karte/" + "A".repeat(43), "/g/karte/" + "A".repeat(43) + "/stand", "/g/karte/x/live")) {
            for (HttpMethod art : List.of(HttpMethod.GET, HttpMethod.HEAD)) {
                MockHttpServletResponse a = ruf(MockMvcRequestBuilders.request(art, pfad)
                        .header("CF-Connecting-IP", UUID.randomUUID().toString()));
                assertThat(a.getHeader("Cache-Control")).as(art + pfad).contains("no-store");
                assertThat(a.getHeader("Referrer-Policy")).as(art + pfad).isEqualTo("no-referrer");
                assertThat(a.getHeaders("Set-Cookie")).as(art + pfad).isEmpty();
            }
        }
    }

    @Test
    void kartenseite_drosselJeAdresse_standGetrennt() throws Exception {
        Shop s = laden("Drossel");
        karte(s);
        String seite = kartenseite(kunde(s, 1000)), ip = UUID.randomUUID().toString();
        for (int i = 0; i < 300; i++) {
            assertThat(ruf(get("/g/karte/" + "B".repeat(43)).header("CF-Connecting-IP", ip)).getStatus()).isEqualTo(404);
        }
        for (String pfad : List.of(seite, seite + "/apple", seite + "/google")) {
            assertThat(ruf(get(pfad).header("CF-Connecting-IP", ip)).getStatus()).as(pfad).isEqualTo(429);
        }
        assertThat(ruf(get(seite + "/stand").header("CF-Connecting-IP", ip)).getStatus()).isEqualTo(200);
        assertThat(ruf(get(seite)).getStatus()).isEqualTo(200);
    }

    // ── Nirgends zu lesen ───────────────────────────────────────────────

    private record Antwort(String pfad, String text) {}

    private final List<Antwort> antworten = new ArrayList<>();

    private MockHttpServletResponse merke(MockHttpServletRequestBuilder r, String pfad) throws Exception {
        MockHttpServletResponse a = ruf(r);
        byte[] b = a.getContentAsByteArray();
        StringBuilder text = new StringBuilder(new String(b, StandardCharsets.ISO_8859_1));
        for (String kopf : a.getHeaderNames()) text.append('\n').append(a.getHeaders(kopf));
        if (b.length > 1 && b[0] == 'P' && b[1] == 'K') {
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(b))) {
                for (java.util.zip.ZipEntry e; (e = zip.getNextEntry()) != null; ) {
                    text.append(e.getName()).append('\n').append(new String(zip.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
        antworten.add(new Antwort(pfad, text.toString()));
        return a;
    }

    private void alleLesenden(String anfang, String cardId, Shop s, CustomerCard cc, String kopf, String... wer) throws Exception {
        TreeSet<String> pfade = new TreeSet<>();
        adressen.getHandlerMethods().keySet().stream()
                .filter(i -> i.getMethodsCondition().getMethods().contains(RequestMethod.GET))
                .forEach(i -> i.getPatternValues().stream().filter(p -> p.startsWith(anfang)).forEach(pfade::add));
        assertThat(pfade).as(anfang).isNotEmpty();
        for (String muster : pfade) {
            String pfad = muster.replace("{cardId}", cardId).replace("{shopId}", s.getId())
                    .replace("{customerId}", cc.getCustomer().getId());
            if (pfad.contains("{")) continue;
            for (String w : wer) {
                merke(get(pfad).header(kopf, w).param("date", LocalDate.now().toString()).param("shop", s.getName()), pfad);
            }
        }
    }

    @Test
    void codesStehenNirgends_logsWebhooksExporteAntworten(CapturedOutput log) throws Exception {
        Shop s = laden("Leck " + key());
        s.setTarif(Tarif.KETTE);
        s.setApiFreigeschaltet(true);
        s = shops.save(s);
        jdbc.update("update shops set webhook_url = 'https://hooks.test.invalid/x' where id = ?", s.getId());
        s = shops.findById(s.getId()).orElseThrow();
        Card karte = karte(s);
        String g = geraet(s);

        // Der ganze Weg ueber HTTP: verkaufen, verschenken, einloesen, buchen, zuruecknehmen.
        String url = JSON.readTree(merke(post("/api/guthaben/gutscheine").header("X-Staff-Token", g)
                .contentType(MediaType.APPLICATION_JSON).content("{\"amountCents\":5000,\"name\":\"Kim Muster\",\"idempotencyKey\":\"" + key() + "\"}"),
                "verkauf").getContentAsString()).get("url").asText();
        String eingeloest = ruf(post("/g/" + token(url) + "/fuer-mich").contentType(MediaType.APPLICATION_JSON)
                .content("{\"language\":\"de\"}")).getContentAsString();
        String seite = JSON.readTree(eingeloest).get("url").asText();
        CustomerCard cc = customerCards.findAll().stream().filter(c -> c.getCard().getId().equals(karte.getId()))
                .findFirst().orElseThrow();
        geraete.save(AppleDeviceRegistration.of("geraet-" + key(), cc.getId(), "token-" + key()));
        GuthabenKonto erstes = konten.findById(cc.getId()).orElseThrow();
        assertThat(seite).isEqualTo("/g/karte/" + erstes.getSeitenCode());
        String qr = qr(cc);

        for (String pfad : GUTHABEN_WEGE) {
            if (!pfad.endsWith("/kartenlink")) merkeScan(pfad, g, qr);
        }
        String ab = JSON.readTree(scanner("/api/guthaben/abbuchen", g, qr).getContentAsString()).at("/letzteBuchung/id").asText();
        merke(post("/api/guthaben/storno").header("X-Staff-Token", g).contentType(MediaType.APPLICATION_JSON).content(
                "{\"qrPayload\":\"" + qr + "\",\"bookingId\":\"" + ab + "\",\"idempotencyKey\":\"" + key() + "\"}"), "storno");
        // Der Zahlcode dort, wo er nicht hingehoert, heil und beschaedigt, mit und ohne gueltiges Geraet.
        for (String inhalt : List.of(qr, "  " + qr.toLowerCase().substring(0, 3) + erstes.getZahlCode(), qr + "x", "x " + qr,
                "{\"cid\":\"" + qr + "\"}", "{" + qr, "SG: " + erstes.getZahlCode(), "SK:" + qr,
                erstes.getZahlCode(), erstes.getZahlCode() + "x", "{\"cid\":\"" + erstes.getZahlCode() + "\"}")) {
            for (String pfad : List.of("/api/scan", "/api/scan/state", "/api/scan/aufladen", "/api/scan/willkommen",
                    "/api/scan/reset", "/api/points/earn", "/api/points/redeem", "/api/points/correct", "/api/points/undo",
                    "/api/guthaben/stand", "/api/guthaben/abbuchen", "/api/filiale/korrektur/karte")) {
                merkeScan(pfad, g, inhalt);
                merkeScan(pfad, "falsch", inhalt);
            }
        }
        // Die Seite und was sie abruft. Ihren eigenen Pfad nennt nur die Seite selbst.
        MockHttpServletResponse html = ruf(get(seite));
        assertThat(html.getStatus()).isEqualTo(200);
        assertThat(html.getContentAsString()).doesNotContain(erstes.getZahlCode());
        merke(get(seite + "/stand"), "stand");
        merke(get(seite + "/live"), "live");
        merke(get(seite + "/apple"), "apple");
        merke(get(seite + "/google"), "google");

        // Alles, was Laden, Support, Admin und Schnittstelle lesen koennen.
        alleLesenden("/api/shop/", karte.getId(), s, cc, "Authorization", inhaber(s), support(s));
        alleLesenden("/api/admin/", karte.getId(), s, cc, "Authorization", "Bearer " + jwt.generateAdminToken());
        alleLesenden("/api/v1/", karte.getId(), s, cc, ApiKeyFilter.HEADER, apiKeys.anlegen(s.getId(), "Kasse").key());
        alleLesenden("/api/customer/", karte.getId(), s, cc, "X-Nichts", "x");

        // Ersetzen, danach die alten Wege und die Kunden-Loeschung.
        var neu = ersatz.ersetzen(s, cc.getId(), key());
        GuthabenKonto zweites = konten.findById(neu.customerCardId()).orElseThrow();
        for (String rest : List.of("", "/stand", "/live", "/apple", "/google")) merke(get(seite + rest), "alt" + rest);
        merkeScan("/api/guthaben/stand", g, qr);
        merke(post("/api/shop/guthaben/karten/" + cc.getId() + "/ersetzen").header("Authorization", inhaber(s))
                .contentType(MediaType.APPLICATION_JSON).content("{\"idempotencyKey\":\"" + key() + "\"}"), "nochmal ersetzen");

        // Sonst waere der Export nur deshalb sauber, weil er abgelehnt hat.
        assertThat(antworten.stream().anyMatch(a -> a.pfad().equals("/api/shop/daten/export")
                && a.text().contains("guthaben_konten.csv"))).isTrue();
        String webhooks = jdbc.queryForList("select * from webhook_ereignisse where shop_id = ?", s.getId()).toString();
        assertThat(webhooks).contains("voucher.redeemed", "balance.topup", "balance.debited", "balance.card_replaced");
        // Auch was jemand versehentlich ins Log schreiben koennte.
        CustomerCard frisch = customerCards.findById(neu.customerCardId()).orElseThrow();
        String texte = erstes + " " + zweites + " " + neu + " " + wallet.stand(frisch) + " "
                + guthaben.ansicht(frisch.getId(), 5) + JSON.findAndRegisterModules().writeValueAsString(guthaben.ansicht(frisch.getId(), 5))
                + JSON.writeValueAsString(zweites);
        assertThat(log.getAll()).contains("[SCAN]").contains("SG:***");
        for (GuthabenKonto k : List.of(erstes, zweites)) {
            for (String code : List.of(k.getZahlCode(), k.getSeitenCode())) {
                assertThat(log.getAll().contains(code)).as("Log").isFalse();
                assertThat(webhooks.contains(code)).as("Webhooks").isFalse();
                assertThat(texte.contains(code)).as("toString und JSON").isFalse();
                for (Antwort a : antworten) assertThat(a.text().contains(code)).as(a.pfad()).isFalse();
            }
        }
    }

    private void merkeScan(String pfad, String geraet, String qr) throws Exception {
        merke(post(pfad).header("X-Staff-Token", geraet).contentType(MediaType.APPLICATION_JSON)
                .content("{\"qrPayload\":" + JSON.writeValueAsString(qr) + ",\"amountCents\":100,\"idempotencyKey\":\"" + key()
                        + "\",\"bookingId\":\"GB-X\",\"count\":1,\"rewardId\":\"RW-X\",\"reason\":\"x\"}"), pfad);
    }

    /** Die Kunden-ID zeigt auch in der Kartenliste des Kunden keine Guthabenkarte. */
    @Test
    void kartenDesKunden_ohneGuthabenkarte() {
        Shop s = laden("Liste");
        karte(s);
        Customer k = kunde(s, 900).getCustomer();
        Card kaffee = cards.save(Card.create(s, "Kaffee", "x", 10, "Kaffee"));
        CustomerCard stempel = customerCards.save(CustomerCard.create(customers.findById(k.getId()).orElseThrow(), kaffee));
        assertThat(kundenDienst.getAllCardsOfCustomer(k.getId())).extracting(CustomerCard::getId).containsExactly(stempel.getId());
    }

    @Autowired private com.example.stemplekarte.service.CustomerService kundenDienst;
}
