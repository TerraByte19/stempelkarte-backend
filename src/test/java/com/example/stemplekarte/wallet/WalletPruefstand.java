package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.service.RewardService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.http.LowLevelHttpResponse;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import com.google.api.services.walletobjects.Walletobjects;
import com.google.auth.oauth2.ServiceAccountCredentials;
import de.brendamour.jpasskit.signing.PKSigningInformation;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Beide Wallets ohne Netz: der Apple-Pass wird echt gebaut und mit einem
 * selbst erzeugten Zertifikat signiert, Google laeuft mit dem echten Client
 * auf einer nachgestellten Leitung, die jede Anfrage mitschreibt.
 */
class WalletPruefstand {

    static final ObjectMapper JSON = new ObjectMapper();
    static final AppProperties PROPS = new AppProperties(10, "https://server.test",
            new AppProperties.Apple("pass.test.karte", "TEAM", "Org", null, null, null, null, null),
            new AppProperties.Google("338", "klasse", ""), null, null);

    private static final KeyPair SCHLUESSEL = schluessel();

    private WalletPruefstand() {}

    private static KeyPair schluessel() {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            return gen.generateKeyPair();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ── Apple ───────────────────────────────────────────────────────────

    static PKSigningInformation zertifikat() throws Exception {
        X500Name name = new X500Name("CN=Stampit Test");
        Instant jetzt = Instant.now();
        X509Certificate z = new JcaX509CertificateConverter().getCertificate(
                new JcaX509v3CertificateBuilder(name, BigInteger.ONE, Date.from(jetzt.minus(1, ChronoUnit.DAYS)),
                        Date.from(jetzt.plus(1, ChronoUnit.DAYS)), name, SCHLUESSEL.getPublic())
                        .build(new JcaContentSignerBuilder("SHA256withRSA").build(SCHLUESSEL.getPrivate())));
        return new PKSigningInformation(z, SCHLUESSEL.getPrivate(), z);
    }

    static ApplePassService apple(Path ordner, RewardService rewards) throws Exception {
        PassTemplateGenerator vorlagen = new PassTemplateGenerator(rewards);
        ReflectionTestUtils.setField(vorlagen, "uploadPath", ordner.toString());
        ApplePassService a = new ApplePassService(PROPS, vorlagen, rewards);
        a.signingInfo(zertifikat());
        return a;
    }

    /** Dateien im fertigen Pass, nach Namen sortiert. */
    static Map<String, byte[]> entpacke(byte[] zip) throws IOException {
        Map<String, byte[]> dateien = new TreeMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) dateien.put(e.getName(), in.readAllBytes());
        }
        return dateien;
    }

    static JsonNode passJson(byte[] zip) throws IOException {
        return JSON.readTree(entpacke(zip).get("pass.json"));
    }

    /** Feld einer Pass-Seite (headerFields, primaryFields, ...) oder null. */
    static JsonNode feld(JsonNode pass, String seite, String key) {
        for (JsonNode f : pass.path("storeCard").path(seite)) {
            if (key.equals(f.path("key").asText())) return f;
        }
        return null;
    }

    // ── Google ──────────────────────────────────────────────────────────

    /** was = "objekt:patch", "klasse:get", ... ; inhalt null = ohne Inhalt. */
    record Anfrage(String was, String url, JsonNode inhalt) {}

    static class Leitung extends MockHttpTransport {
        final List<Anfrage> anfragen = new CopyOnWriteArrayList<>();
        /** Antwort auf GET loyaltyObject (404 = noch nicht bei Google). */
        volatile int objektGet = 200;
        volatile int objektPatch = 200;
        /** Antwort auf GET loyaltyClass (404 = Klasse neu, dann insert). */
        volatile int klasseGet = 200;
        volatile int klasseInsert = 200;
        volatile String fehlerText = "{}";
        /** Laeuft vor der Antwort auf jede Anfrage. */
        volatile java.util.function.Consumer<Anfrage> vorher = a -> {};

        @Override
        public LowLevelHttpRequest buildRequest(String method, String url) {
            return new MockLowLevelHttpRequest(url) {
                @Override
                public LowLevelHttpResponse execute() throws IOException {
                    String body = getContentAsString();
                    boolean objekt = url.contains("/loyaltyObject");
                    String was = url.contains("/addMessage") ? "addMessage"
                            : method.equals("PATCH") ? "patch" : method.equals("PUT") ? "update"
                            : method.equals("GET") ? "get" : "insert";
                    Anfrage a = new Anfrage((objekt ? "objekt:" : "klasse:") + was, url,
                            body.isEmpty() ? null : JSON.readTree(body));
                    anfragen.add(a);
                    vorher.accept(a);
                    int status = switch (a.was()) {
                        case "objekt:get" -> objektGet;
                        case "objekt:patch" -> objektPatch;
                        case "klasse:get" -> klasseGet;
                        case "klasse:insert" -> klasseInsert;
                        default -> 200;
                    };
                    return new MockLowLevelHttpResponse().setStatusCode(status).setContentType("application/json")
                            .setContent(status == 200 ? "{}" : fehlerText);
                }
            };
        }

        List<String> was() { return anfragen.stream().map(Anfrage::was).toList(); }

        JsonNode letzte(String was) {
            return anfragen.stream().filter(a -> a.was().equals(was)).reduce((a, b) -> b).map(Anfrage::inhalt).orElse(null);
        }
    }

    static GoogleWalletService google(Leitung leitung, CustomerCardRepository repo, RewardService rewards) {
        var creds = ServiceAccountCredentials.newBuilder()
                .setClientEmail("test@test.invalid").setPrivateKey(SCHLUESSEL.getPrivate()).build();
        return new GoogleWalletService(PROPS, repo, rewards, creds,
                new Walletobjects.Builder(leitung, GsonFactory.getDefaultInstance(), null)
                        .setApplicationName("Test").build());
    }

    /** Wie oben, aber ob ein Bild "erreichbar" ist, entscheidet der Test (kein Netz). */
    static GoogleWalletService google(Leitung leitung, CustomerCardRepository repo, RewardService rewards,
                                      java.util.function.Predicate<String> bildErreichbar) {
        var creds = ServiceAccountCredentials.newBuilder()
                .setClientEmail("test@test.invalid").setPrivateKey(SCHLUESSEL.getPrivate()).build();
        return new GoogleWalletService(PROPS, repo, rewards, creds,
                new Walletobjects.Builder(leitung, GsonFactory.getDefaultInstance(), null)
                        .setApplicationName("Test").build()) {
            @Override
            boolean isImageReachable(String url) {
                return url != null && bildErreichbar.test(url);
            }
        };
    }

    /** Textbaustein eines Google-Objekts oder null. */
    static JsonNode baustein(JsonNode objekt, String id) {
        for (JsonNode m : objekt.path("textModulesData")) if (id.equals(m.path("id").asText())) return m;
        return null;
    }
}
