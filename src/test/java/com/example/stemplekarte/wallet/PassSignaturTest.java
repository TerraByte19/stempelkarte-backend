package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.WalletGrabstein;
import com.example.stemplekarte.service.RewardService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.brendamour.jpasskit.signing.PKSigningInformation;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedData;
import org.bouncycastle.cms.SignerInformation;
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Der ungueltige Pass einmal ECHT gebaut und signiert: echte Vorlage
 * (PassTemplateGenerator#entwertetTemplate mit Plattform-Icon), echte
 * Signatur, echtes Zip. EntwertetPassTest prueft nur das PKPass-Objekt -
 * ob daraus ein Pass wird, den iOS annimmt (pass.json, manifest.json mit
 * passenden Hashes, CMS-Signatur, icon.png), lief bisher nirgends.
 *
 * <p>Das Apple-Zertifikat liegt nur auf Render (/etc/secrets). Hier ein
 * selbst erzeugtes: fuer die Pruefung der Bauteile reicht das, iOS selbst
 * wuerde es natuerlich ablehnen.
 *
 * <p>Dazu die Inhaber-Entscheidung vom 07.12.: sharingProhibited steht im
 * fertigen pass.json - lebend wie ungueltig.
 */
class PassSignaturTest {

    private static final String TOKEN = "0123456789abcdef0123456789abcdef";

    @TempDir Path ordner;

    private ApplePassService pass;
    private X509Certificate zertifikat;
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void aufbau() throws Exception {
        AppProperties props = mock(AppProperties.class);
        when(props.baseUrl()).thenReturn("https://api.test");
        when(props.apple()).thenReturn(
                new AppProperties.Apple("pass.test.karte", "TEAM", "Org", null, null, null, null, null));
        PassTemplateGenerator vorlagen = new PassTemplateGenerator(mock(RewardService.class));
        ReflectionTestUtils.setField(vorlagen, "uploadPath", ordner.toString());
        pass = new ApplePassService(props, vorlagen, mock(RewardService.class));

        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair schluessel = gen.generateKeyPair();
        X500Name name = new X500Name("CN=Stampit Test");
        Instant jetzt = Instant.now();
        X509CertificateHolder holder = new JcaX509v3CertificateBuilder(name, BigInteger.ONE,
                Date.from(jetzt.minus(1, ChronoUnit.DAYS)), Date.from(jetzt.plus(1, ChronoUnit.DAYS)),
                name, schluessel.getPublic())
                .build(new JcaContentSignerBuilder("SHA256withRSA").build(schluessel.getPrivate()));
        zertifikat = new JcaX509CertificateConverter().getCertificate(holder);
        pass.signingInfo(new PKSigningInformation(zertifikat, schluessel.getPrivate(), zertifikat));
    }

    private static Map<String, byte[]> entpacke(byte[] zip) throws Exception {
        Map<String, byte[]> dateien = new HashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) dateien.put(e.getName(), in.readAllBytes());
        }
        return dateien;
    }

    /** Manifest passt zu den Dateien und die Signatur gehoert zum Manifest. */
    private void pruefeSignatur(Map<String, byte[]> dateien) throws Exception {
        JsonNode manifest = json.readTree(dateien.get("manifest.json"));
        manifest.fieldNames().forEachRemaining(datei -> {
            try {
                String sha1 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(dateien.get(datei)));
                assertThat(manifest.get(datei).asText()).as(datei).isEqualTo(sha1);
            } catch (java.security.NoSuchAlgorithmException ex) {
                throw new IllegalStateException(ex);
            }
        });
        CMSSignedData cms = new CMSSignedData(new CMSProcessableByteArray(dateien.get("manifest.json")),
                dateien.get("signature"));
        SignerInformation signer = cms.getSignerInfos().getSigners().iterator().next();
        assertThat(signer.verify(new JcaSimpleSignerInfoVerifierBuilder().build(zertifikat))).isTrue();
    }

    @Test
    void geloeschteKarte_grabstein_wirdEchtSigniert() throws Exception {
        WalletGrabstein g = WalletGrabstein.create("CC-SIG-1", TOKEN, "de", "Café Mokka", "Kaffeekarte", Instant.now());
        Map<String, byte[]> dateien = entpacke(pass.generateEntwertetPass(g, TOKEN));

        assertThat(dateien).containsKeys("pass.json", "manifest.json", "signature", "icon.png");
        JsonNode p = json.readTree(dateien.get("pass.json"));
        assertThat(p.path("voided").asBoolean()).isTrue();
        assertThat(p.path("sharingProhibited").asBoolean()).isTrue();
        assertThat(p.path("serialNumber").asText()).isEqualTo("CC-SIG-1");
        assertThat(p.path("authenticationToken").asText()).isEqualTo(TOKEN);
        assertThat(p.path("webServiceURL").asText()).isEqualTo("https://api.test/wallet/");
        assertThat(p.path("barcodes").isEmpty()).isTrue();
        pruefeSignatur(dateien);
    }

    @Test
    void deaktivierteKarte_ueberGeneratePass_wirdEchtSigniert() throws Exception {
        Card card = Card.create(Shop.create("sig@test.de", "hash", "Laden Sig", 3), "Karte", "x", 10, "Kaffee");
        card.setActive(false);
        CustomerCard cc = CustomerCard.create(Customer.create("A", "a@test.de"), card);

        Map<String, byte[]> dateien = entpacke(pass.generatePass(cc));
        JsonNode p = json.readTree(dateien.get("pass.json"));
        assertThat(p.path("voided").asBoolean()).isTrue();
        assertThat(p.path("sharingProhibited").asBoolean()).isTrue();
        assertThat(p.path("serialNumber").asText()).isEqualTo(cc.getId());
        pruefeSignatur(dateien);
    }

    @Test
    void deaktivierteKarte_zeigtWalletNamenDerKarte_sonstLadenname() throws Exception {
        // Derselbe Name wie im lebenden Pass (Card#walletNameOderLaden), sonst
        // wechselt die Karte beim Ungueltigwerden ploetzlich den Namen.
        Card mitName = Card.create(Shop.create("wn@test.de", "hash", "Laden Lang GmbH", 3), "Karte", "x", 10, "Kaffee");
        mitName.updateWalletName("Mokka Bar");
        mitName.setActive(false);
        JsonNode p = json.readTree(entpacke(pass.generatePass(
                CustomerCard.create(Customer.create("C", "c@test.de"), mitName))).get("pass.json"));
        assertThat(p.path("voided").asBoolean()).isTrue();
        assertThat(p.path("logoText").asText()).isEqualTo("Mokka Bar");

        Card ohneName = Card.create(Shop.create("on@test.de", "hash", "Laden Ohne", 3), "Karte", "x", 10, "Kaffee");
        ohneName.setActive(false);
        JsonNode q = json.readTree(entpacke(pass.generatePass(
                CustomerCard.create(Customer.create("D", "d@test.de"), ohneName))).get("pass.json"));
        assertThat(q.path("logoText").asText()).isEqualTo("Laden Ohne");
    }

    @Test
    void lebendeKarte_teilenVerboten_qrBleibt() throws Exception {
        Card card = Card.create(Shop.create("live@test.de", "hash", "Laden Live", 3), "Karte", "x", 10, "Kaffee");
        CustomerCard cc = CustomerCard.create(Customer.create("B", "b@test.de"), card);

        Map<String, byte[]> dateien = entpacke(pass.generatePass(cc));
        JsonNode p = json.readTree(dateien.get("pass.json"));
        assertThat(p.path("voided").asBoolean()).isFalse();
        assertThat(p.path("sharingProhibited").asBoolean()).isTrue();
        assertThat(p.path("barcodes")).hasSize(1);
        pruefeSignatur(dateien);
    }
}
