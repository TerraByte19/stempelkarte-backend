package com.example.stemplekarte.controller;

import com.example.stemplekarte.repository.SelbstAnmeldungRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.service.EmailService;
import com.example.stemplekarte.service.Geocoder;
import com.example.stemplekarte.service.SelbstAnmeldungService;
import com.example.stemplekarte.service.SelbstAnmeldungService.AnmeldeFehler;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Schutz der Selbst-Anmeldung (Review 07.12.). Festgenagelt, was vorher
 * kaputt war:
 *
 * <ul>
 *   <li>IP-Drossel: die ERSTE Adresse aus X-Forwarded-For setzt der Aufrufer
 *       selbst - mit einer neuen erfundenen je Anfrage lief er an jeder
 *       Drossel vorbei. Jetzt CF-Connecting-IP, sonst die LETZTE.</li>
 *   <li>Eine IP kam auf 15 Mails je Stunde und haette das Tageskontingent
 *       allein verbraucht. Jetzt hoechstens 25 Anfragen je IP und Tag
 *       (SELBST_ANMELDUNG_PRO_IP_TAG), dann 429 IP_TAG mit ehrlichem Text.</li>
 *   <li>Die Hinweis-Mail "Du hast schon ein Konto" ging bei jeder Anfrage
 *       raus. Jetzt hoechstens eine je Tag, vermerkt am Laden.</li>
 *   <li>Nach 5 Mails sperrte ein Fremder die Adresse fuer Tage ("in ein paar
 *       Minuten noch einmal" stimmte nicht). Jetzt neue Runde, sobald der
 *       letzte Link abgelaufen ist, und vorher eine ehrliche Meldung.</li>
 *   <li>Die Mail ging vor dem Commit raus - bei einem Rollback mit einem
 *       Link, den es nie gab. Und das Formular wartete auf den Mailserver.</li>
 *   <li>Zwei Tabs bestaetigen gleichzeitig: der zweite bekam 500.</li>
 * </ul>
 */
// Gleiche Einstellungen wie SelbstAnmeldungTest: derselbe Spring-Kontext wird wiederverwendet.
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:selbstanmeldung;DB_CLOSE_DELAY=-1",
        "stempelkarte.selbst-anmeldung.aktiv=true",
        "stempelkarte.gratis-monat-schluessel=test-geheimnis",
        "stempelkarte.selbst-anmeldung.mails-pro-tag=1000",
        // Ohne beide Fassungen ist die Anmeldung aus (AgbService.fassungenGesetzt).
        "stempelkarte.agb.version=2026-12-01",
        "stempelkarte.avv.version=2026-12-01-avv",
        "FRONTEND_URL=https://app.test"})
@AutoConfigureMockMvc
class SelbstAnmeldungSchutzTest {

    @Autowired private MockMvc mvc;
    @Autowired private ShopRepository shops;
    @Autowired private SelbstAnmeldungRepository anmeldungen;
    @Autowired private SelbstAnmeldungService service;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager tx;
    @Autowired @Qualifier("applicationTaskExecutor") private ThreadPoolTaskExecutor versand;
    @MockitoBean private EmailService mail;
    @MockitoBean private Geocoder geocoder;
    @MockitoBean private com.example.stemplekarte.wallet.GoogleWalletService googleWallet;

    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void mailGehtRaus() {
        when(mail.sendAnmeldeMail(anyString(), anyString(), any(), anyString(), anyInt())).thenReturn(true);
    }

    @AfterEach
    void versandFertig() throws InterruptedException {
        SelbstAnmeldungTest.warteAufVersand(versand);
    }

    private static String email() {
        return "schutz-" + UUID.randomUUID().toString().substring(0, 8) + "@test.invalid";
    }

    private ResultActions anmelden(String email, String... header) throws Exception {
        var r = post("/api/public/anmeldung").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("name", "Schutzladen", "email", email, "language", "de", "zustimmung", true)));
        for (int i = 0; i < header.length; i += 2) r.header(header[i], header[i + 1]);
        return mvc.perform(r);
    }

    private ResultActions erneut(String email, String ip) throws Exception {
        return mvc.perform(post("/api/public/anmeldung/erneut").header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + email + "\"}"));
    }

    private String bestehenderLaden() throws Exception {
        String e = email();
        mvc.perform(post("/api/admin/shops/create").with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + e + "\",\"password\":\"altes-pw-123\",\"name\":\"Alt\",\"maxTokens\":3}"))
                .andExpect(status().isOk());
        return e;
    }

    private String token(String e) throws InterruptedException {
        // Erst den Versand abwarten: sonst kann der Link aus einer frueheren Mail
        // kommen, waehrend die neue noch unterwegs ist (Wettlauf).
        SelbstAnmeldungTest.warteAufVersand(versand);
        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(mail, timeout(5000).atLeastOnce()).sendAnmeldeMail(eq(e), anyString(),
                eq(EmailService.AnmeldeMail.BESTAETIGEN), link.capture(), anyInt());
        return link.getValue().substring(link.getValue().indexOf("token=") + 6);
    }

    // ── IP ──────────────────────────────────────────────────────────────

    @Test
    void ersteAdresseImForwardedForUmgehtDieDrosselNicht() throws Exception {
        String echt = "10.77.0." + (int) (Math.random() * 200 + 1);
        for (int i = 0; i < 5; i++) {
            anmelden(email(), "X-Forwarded-For", "203.0.113." + i + ", " + echt).andExpect(status().isOk());
        }
        anmelden(email(), "X-Forwarded-For", "198.51.100.99, " + echt)
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void cloudflareIpGewinntUeberForwardedFor() throws Exception {
        String cf = "2001:db8::" + Integer.toHexString((int) (Math.random() * 60000) + 1);
        for (int i = 0; i < 5; i++) {
            anmelden(email(), "CF-Connecting-IP", cf, "X-Forwarded-For", "10.88.0." + (i + 1))
                    .andExpect(status().isOk());
        }
        anmelden(email(), "CF-Connecting-IP", cf, "X-Forwarded-For", "10.88.1.1")
                .andExpect(status().isTooManyRequests());
    }

    /**
     * 25 Anfragen je IP und Tag (vorher 10 - zu knapp hinter einem Netz).
     * Ueber den Tag verteilt, sonst greift vorher die Stunden-Drossel. Die 26.
     * kommt mit eigener Kennung IP_TAG und ehrlichem Text, nicht "in ein paar
     * Minuten" - das stimmte nicht.
     */
    @Test
    void eineIpHoechstens25AnfragenAmTag_mitEigenerKennung() {
        String ip = SelbstAnmeldungTest.neueIp();
        Instant start = Instant.now();
        for (int i = 0; i < SelbstAnmeldungService.JE_IP_UND_TAG; i++) {
            Instant t = start.plus(Duration.ofMinutes(13L * i));
            if (i % 2 == 0) service.anmelden("Netzladen", email(), "de", true, ip, t);
            else service.erneut(email(), ip, t);
        }
        Instant spaeter = start.plus(Duration.ofHours(8));
        assertThatThrownBy(() -> service.anmelden("Netzladen", email(), "de", true, ip, spaeter))
                .isInstanceOfSatisfying(AnmeldeFehler.class, f -> {
                    assertThat(f.status()).isEqualTo(429);
                    assertThat(f.code()).isEqualTo("IP_TAG");
                    assertThat(f.getMessage()).contains("Morgen wieder").contains("info@stampit-app.de")
                            .doesNotContain("Minuten");
                });
        // Einen Tag nach der ersten Anfrage geht es wieder.
        service.anmelden("Netzladen", email(), "de", true, ip, start.plus(Duration.ofHours(25)));
    }

    @Test
    void ipTag_kommtAlsFehlerkennungImJson() throws Exception {
        String ip = SelbstAnmeldungTest.neueIp();
        Instant start = Instant.now().minus(Duration.ofHours(20));
        for (int i = 0; i < SelbstAnmeldungService.JE_IP_UND_TAG; i++) {
            service.erneut(email(), ip, start.plus(Duration.ofMinutes(7L * i)));
        }
        erneut(email(), ip).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.fehler").value("IP_TAG"));
    }

    // ── Hinweis-Mail ────────────────────────────────────────────────────

    @Test
    void hinweisMailHoechstensEinmalAmTag() throws Exception {
        String e = bestehenderLaden();
        anmelden(e, "X-Forwarded-For", SelbstAnmeldungTest.neueIp()).andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        anmelden(e, "X-Forwarded-For", SelbstAnmeldungTest.neueIp()).andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        verify(mail, after(500).times(1)).sendAnmeldeMail(eq(e), anyString(),
                eq(EmailService.AnmeldeMail.SCHON_KONTO), anyString(), anyInt());
        assertThat(shops.findByEmail(e).orElseThrow().getAnmeldeHinweisAm()).isNotNull();

        // Einen Tag spaeter darf wieder eine raus.
        jdbc.update("update shops set anmelde_hinweis_am = ? where email = ?",
                java.sql.Timestamp.from(Instant.now().minus(Duration.ofHours(25))), e);
        anmelden(e, "X-Forwarded-For", SelbstAnmeldungTest.neueIp()).andExpect(status().isOk());
        verify(mail, timeout(5000).times(2)).sendAnmeldeMail(eq(e), anyString(),
                eq(EmailService.AnmeldeMail.SCHON_KONTO), anyString(), anyInt());
    }

    // ── Deckel je Anmeldung ─────────────────────────────────────────────

    @Test
    void deckelSagtEhrlichBisWannUndGiltNurBisDerLinkAblaeuft() throws Exception {
        String e = email();
        anmelden(e, "X-Forwarded-For", SelbstAnmeldungTest.neueIp()).andExpect(status().isOk());
        jdbc.update("update selbst_anmeldung set mails = ? where email = ?", SelbstAnmeldungService.MAX_MAILS, e);

        String text = anmelden(e, "X-Forwarded-For", SelbstAnmeldungTest.neueIp())
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.fehler").value("MAIL_DECKEL"))
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(text).path("error").asText())
                .contains("info@stampit-app.de").contains("Uhr").doesNotContain("ein paar Minuten");

        // Letzter Link abgelaufen: der Inhaber kommt wieder hinein, mit neuem Zaehler.
        jdbc.update("update selbst_anmeldung set gueltig_bis = ? where email = ?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(60)), e);
        anmelden(e, "X-Forwarded-For", SelbstAnmeldungTest.neueIp()).andExpect(status().isOk());
        assertThat(anmeldungen.findByEmail(e).orElseThrow().getMails()).isEqualTo(1);
        String t = token(e);
        mvc.perform(post("/api/public/anmeldung/bestaetigen").header("X-Forwarded-For", SelbstAnmeldungTest.neueIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("token", t, "password", "geheim123", "zustimmung", true,
                                "unternehmer", true))))
                .andExpect(status().isOk());
    }

    @Test
    void erneutNachAbgelaufenemLinkSetztDenDeckelZurueck() throws Exception {
        String e = email();
        anmelden(e, "X-Forwarded-For", SelbstAnmeldungTest.neueIp()).andExpect(status().isOk());
        token(e);
        jdbc.update("update selbst_anmeldung set mails = ?, gueltig_bis = ? where email = ?",
                SelbstAnmeldungService.MAX_MAILS, java.sql.Timestamp.from(Instant.now().minusSeconds(60)), e);
        erneut(e, SelbstAnmeldungTest.neueIp()).andExpect(status().isOk());
        verify(mail, timeout(5000).times(2)).sendAnmeldeMail(eq(e), anyString(),
                eq(EmailService.AnmeldeMail.BESTAETIGEN), anyString(), anyInt());
        assertThat(anmeldungen.findByEmail(e).orElseThrow().getMails()).isEqualTo(1);
    }

    // ── Mail nach dem Commit ────────────────────────────────────────────

    @Test
    void keineMailWennDieTransaktionZurueckrollt() throws Exception {
        String e = email();
        new TransactionTemplate(tx).executeWithoutResult(s -> {
            service.anmelden("Rollback", e, "de", true, SelbstAnmeldungTest.neueIp(), Instant.now());
            s.setRollbackOnly();
        });
        verify(mail, after(500).never()).sendAnmeldeMail(eq(e), anyString(), any(), anyString(), anyInt());
        assertThat(anmeldungen.findByEmail(e)).isEmpty();
    }

    /**
     * Beide Wege antworten, ohne auf den Mailserver zu warten: der Versand
     * haengt hier absichtlich, die Antwort kommt trotzdem - gleich fuer eine
     * neue und eine schon bekannte Adresse.
     */
    @Test
    void antwortWartetNichtAufDenMailserver() throws Exception {
        String bekannt = bestehenderLaden();
        CountDownLatch los = new CountDownLatch(1);
        when(mail.sendAnmeldeMail(anyString(), anyString(), any(), anyString(), anyInt())).thenAnswer(inv -> {
            los.await(10, TimeUnit.SECONDS);
            return true;
        });
        try {
            String neu = anmelden(email(), "X-Forwarded-For", SelbstAnmeldungTest.neueIp())
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            String alt = anmelden(bekannt, "X-Forwarded-For", SelbstAnmeldungTest.neueIp())
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(alt).isEqualTo(neu);
            assertThat(los.getCount()).isEqualTo(1);
        } finally {
            los.countDown();
        }
        verify(mail, timeout(5000).times(2)).sendAnmeldeMail(anyString(), anyString(), any(), anyString(), anyInt());
    }

    // ── Doppelt bestaetigen ─────────────────────────────────────────────

    @Test
    void zweiTabsGleichzeitig_einerGewinntDerAndereBekommt409() throws Exception {
        String e = email();
        anmelden(e, "X-Forwarded-For", SelbstAnmeldungTest.neueIp()).andExpect(status().isOk());
        String t = token(e);

        CyclicBarrier start = new CyclicBarrier(2);
        List<Object> ergebnisse = java.util.Collections.synchronizedList(new ArrayList<>());
        Runnable tab = () -> {
            try {
                start.await(5, TimeUnit.SECONDS);
                ergebnisse.add(service.bestaetigen(t, "geheim123", true, true, "de", SelbstAnmeldungTest.neueIp(), Instant.now()));
            } catch (Throwable ex) {
                ergebnisse.add(ex);
            }
        };
        Thread a = new Thread(tab);
        Thread b = new Thread(tab);
        a.start();
        b.start();
        a.join(20_000);
        b.join(20_000);

        assertThat(ergebnisse).hasSize(2);
        assertThat(ergebnisse).filteredOn(o -> o instanceof SelbstAnmeldungService.Bestaetigt).hasSize(1);
        Object verlierer = ergebnisse.stream().filter(o -> !(o instanceof SelbstAnmeldungService.Bestaetigt))
                .findFirst().orElseThrow();
        assertThat(verlierer).isInstanceOf(AnmeldeFehler.class);
        assertThat(((AnmeldeFehler) verlierer).status()).isEqualTo(409);
        assertThat(((AnmeldeFehler) verlierer).code()).isIn("SCHON_BESTAETIGT", "KONTO_GIBT_ES");
        assertThat(shops.existsByEmail(e)).isTrue();
    }
}
