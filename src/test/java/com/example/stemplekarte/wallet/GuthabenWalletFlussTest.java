package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.AppleDeviceRegistration;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.GuthabenTestBasis;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

import static com.example.stemplekarte.wallet.WalletPruefstand.feld;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Der ganze Weg aus Sicht des iPhones: gebucht wird im GuthabenService, dann
 * fragt das Geraet wie das echte - erst "was hat sich seit ... geaendert?",
 * dann den Pass. Mit echter Datenbank, weil genau dort die Falle liegt: der
 * Stand steht im GuthabenKonto, die Aenderungszeit auf der Kundenkarte.
 */
class GuthabenWalletFlussTest extends GuthabenTestBasis {

    private static final String TYP = "pass.test.karte";

    @Autowired private MockMvc mvc;
    @Autowired private ApplePassService apple;
    @Autowired private PassTemplateGenerator vorlagen;
    @Autowired private AppleDeviceRepository geraete;
    @Autowired private CustomerService kunden;
    @Autowired private com.example.stemplekarte.service.GuthabenErsatz ersatz;

    @TempDir Path ordner;
    private Object uploadPath;
    private Shop laden;
    private CustomerCard cc;
    private String geraet;

    @BeforeEach
    void iphone() throws Exception {
        uploadPath = ReflectionTestUtils.getField(vorlagen, "uploadPath");
        ReflectionTestUtils.setField(vorlagen, "uploadPath", ordner.toString());
        apple.signingInfo(WalletPruefstand.zertifikat());
        laden = laden("Café Mokka");
        karte(laden);
        cc = kunde(laden, 2000);
        geraet = "geraet-" + UUID.randomUUID();
        geraete.save(AppleDeviceRegistration.of(geraet, cc.getId(), "token-" + geraet));
    }

    /** Der Spring-Kontext wird mit anderen Testklassen geteilt. */
    @AfterEach
    void zurueck() {
        apple.signingInfo(null);
        ReflectionTestUtils.setField(vorlagen, "uploadPath", uploadPath);
    }

    /** lastUpdated aus der Antwort; null = 204, nichts Neues. */
    private String nachfragen(String seit) throws Exception {
        var anfrage = get("/wallet/v1/devices/" + geraet + "/registrations/" + TYP);
        if (seit != null) anfrage.param("passesUpdatedSince", seit);
        MockHttpServletResponse r = mvc.perform(anfrage).andReturn().getResponse();
        if (r.getStatus() == 204) return null;
        assertThat(r.getStatus()).isEqualTo(200);
        JsonNode j = WalletPruefstand.JSON.readTree(r.getContentAsString());
        assertThat(j.path("serialNumbers").get(0).asText()).isEqualTo(cc.getId());
        return j.path("lastUpdated").asText();
    }

    private MockHttpServletResponse holen() throws Exception {
        MockHttpServletResponse r = mvc.perform(get("/wallet/v1/passes/" + TYP + "/" + cc.getId())
                .header("Authorization", "ApplePass " + cc.getAuthToken())).andReturn().getResponse();
        assertThat(r.getStatus()).isEqualTo(200);
        return r;
    }

    private static Instant datum(MockHttpServletResponse r) {
        return ZonedDateTime.parse(r.getHeader("Last-Modified"), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
    }

    private static String stand(MockHttpServletResponse r) throws Exception {
        return feld(WalletPruefstand.passJson(r.getContentAsByteArray()), "headerFields", "balance-header")
                .path("value").asText();
    }

    @Test
    void jedeBuchung_kommtBeimIphoneAn() throws Exception {
        String seit = nachfragen(null);
        assertThat(nachfragen(seit)).isNull();
        assertThat(stand(holen())).isEqualTo("20,00 €");

        abbuchen(laden, cc, 650);
        String nach1 = nachfragen(seit);
        assertThat(nach1).isNotNull();
        assertThat(stand(holen())).isEqualTo("13,50 €");
        assertThat(nachfragen(nach1)).isNull();

        aufladen(laden, cc, 1000);
        assertThat(nachfragen(nach1)).isNotNull();
        assertThat(stand(holen())).isEqualTo("23,50 €");
    }

    /**
     * Ein Nachtjob hat die Kundenkarte vor der Buchung geladen und speichert
     * sie danach: updatedAt springt zurueck. Ohne die Buchungszeit hiesse das
     * fuer das iPhone "nichts Neues", und es behielte den falschen Stand.
     */
    @Test
    void alteKundenkarteZurueckgespeichert_derNeueStandKommtTrotzdem() throws Exception {
        CustomerCard veraltet = customerCards.findById(cc.getId()).orElseThrow();
        String seit = nachfragen(null);
        Instant vorher = datum(holen());
        Thread.sleep(1100); // Last-Modified kennt nur Sekunden

        abbuchen(laden, cc, 650);
        customerCards.save(veraltet);
        assertThat(customerCards.findById(cc.getId()).orElseThrow().getUpdatedAt())
                .as("die Falle: updatedAt steht wieder auf dem alten Wert").isEqualTo(veraltet.getUpdatedAt());

        String nach = nachfragen(seit);
        assertThat(nach).isNotNull();
        MockHttpServletResponse r = holen();
        assertThat(stand(r)).isEqualTo("13,50 €");
        assertThat(datum(r)).isAfter(vorher);
        assertThat(nachfragen(nach)).isNull();
    }

    @Test
    void storno_kommtBeimIphoneAn() throws Exception {
        abbuchen(laden, cc, 650);
        String seit = nachfragen(null);
        String buchung = buchungenVon(cc).stream().filter(b -> b.getDeltaCents() == -650)
                .findFirst().orElseThrow().getId();
        guthaben.storno(qr(cc), buchung, key(), kasse(laden));
        assertThat(nachfragen(seit)).isNotNull();
        assertThat(stand(holen())).isEqualTo("20,00 €");
    }

    /** Am Ablauftag bucht niemand. Fragt das Geraet trotzdem, muss es den neuen Pass bekommen. */
    @Test
    void abgelaufen_wirdGenauEinmalGemeldet_undStehtAufDerKarte() throws Exception {
        String seit = nachfragen(null);
        assertThat(nachfragen(seit)).isNull();

        zeit((java.time.LocalDate.now().getYear() + 4) + "-01-05T10:00:00Z");
        String nach = nachfragen(seit);
        assertThat(nach).isNotNull();
        assertThat(nachfragen(nach)).isNull();

        JsonNode p = WalletPruefstand.passJson(holen().getContentAsByteArray());
        assertThat(feld(p, "secondaryFields", "balance-valid").path("label").asText()).isEqualTo("ABGELAUFEN AM");
        assertThat(feld(p, "headerFields", "balance-header").path("value").asText()).isEqualTo("20,00 €");
    }

    @Test
    void kundeLoeschtSeineDaten_passWirdUngueltigOhneGeldUndNachricht() throws Exception {
        var g = gutscheine.ausstellen(3000, "Kim Muster", key(), kasse(laden));
        var links = gutscheine.verschenken(token(g.url()), "Anna", "Geheime Glückwünsche");
        gutscheine.einloesen(token(links.geschenkUrl()), "de");
        cc = karteVon(g.id());
        geraete.save(AppleDeviceRegistration.of(geraet, cc.getId(), "token2-" + geraet));
        assertThat(WalletPruefstand.passJson(holen().getContentAsByteArray()).toString())
                .contains("Geheime Glückwünsche").contains("Anna");

        kunden.deleteCustomerData(cc.getCustomer().getId());

        JsonNode p = WalletPruefstand.passJson(holen().getContentAsByteArray());
        assertThat(p.path("voided").asBoolean()).isTrue();
        assertThat(p.path("barcodes")).isEmpty();
        assertThat(p.toString()).doesNotContain("Geheime").doesNotContain("Anna").doesNotContain("€");
    }

    /**
     * Karte ersetzt: das iPhone mit der alten bekommt eine ungueltige, ohne
     * Stand und Code. Von neuen Buchungen hoert es nichts, und mit seinem
     * Schluessel kommt man an die neue Karte nicht heran.
     */
    @Test
    void karteErsetzt_altesIphoneBekommtUngueltigeKarte_undDanachNichtsMehr() throws Exception {
        String pass = WalletPruefstand.passJson(holen().getContentAsByteArray()).toString();
        assertThat(pass).contains(qr(cc)).contains(kartenseite(cc)).doesNotContain("/karte/" + cc.getCustomer().getId());
        long meldungen = mitschrift.fuer(cc.getId()).size();

        String neu = ersatz.ersetzen(laden, cc.getId(), key()).customerCardId();
        String seit = nachfragen(null);
        guthaben.aufladen(qr(neu), 700, key(), kasse(laden));

        JsonNode p = WalletPruefstand.passJson(holen().getContentAsByteArray());
        assertThat(p.path("voided").asBoolean()).isTrue();
        assertThat(p.path("barcodes")).isEmpty();
        assertThat(p.toString()).doesNotContain("\u20ac").doesNotContain(neu).doesNotContain("SG:").doesNotContain("/g/karte/");
        assertThat(nachfragen(seit)).isNull();
        assertThat(mitschrift.fuer(cc.getId())).hasSize((int) meldungen);
        assertThat(mvc.perform(get("/wallet/v1/passes/" + TYP + "/" + neu)
                .header("Authorization", "ApplePass " + cc.getAuthToken())).andReturn().getResponse().getStatus()).isEqualTo(401);

        // Die neue Karte kommt ueber die neue Adresse, mit neuem Code.
        CustomerCard frisch = customerCards.findById(neu).orElseThrow();
        MockHttpServletResponse r = mvc.perform(get(kartenseite(frisch) + "/apple")).andReturn().getResponse();
        assertThat(r.getStatus()).isEqualTo(200);
        assertThat(r.getContentType()).isEqualTo("application/vnd.apple.pkpass");
        assertThat(r.getHeader("Cache-Control")).contains("no-store");
        JsonNode n = WalletPruefstand.passJson(r.getContentAsByteArray());
        assertThat(n.path("barcodes").get(0).path("message").asText()).isEqualTo(qr(frisch));
        assertThat(n.path("serialNumber").asText()).isEqualTo(neu);
    }
}
