package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.SelbstAnmeldung;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.SelbstAnmeldungRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.service.EmailService;
import com.example.stemplekarte.service.Geocoder;
import com.example.stemplekarte.service.SelbstAnmeldungService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Selbst-Anmeldung eines Ladens (Baustein 2). Haelt fest, was der Inhaber
 * entschieden hat und welche Fallen es gibt:
 *
 * <ul>
 *   <li>Ohne Klick auf den Link kein Laden - erst die Bestaetigung legt ihn
 *       an, und danach ist er sofort angemeldet (Token wie beim Login).</li>
 *   <li>Das Formular verraet nicht, ob es die E-Mail schon gibt: gleiche
 *       Antwort, der Inhaber bekommt stattdessen eine Hinweis-Mail.</li>
 *   <li>Gratis-Monat nur einmal je E-Mail, auch mit "+zusatz" - derselbe Weg
 *       wie beim Admin (ShopService.anlegenMitHash).</li>
 *   <li>Nie eine Kette: Tarif bleibt der Standard.</li>
 *   <li>Mails gehen erst nach dem Commit raus. Ist das Tageskontingent
 *       leer, sagt das Formular es ehrlich (503, SelbstAnmeldungKontingentTest).</li>
 *   <li>Ohne Haken (AGB und AVV) keine Anmeldung und keine Bestaetigung.
 *       Gespeichert wird der Haken beim Bestaetigen: der neue Laden hat den
 *       aktuellen Fassungen von AGB und AVV zugestimmt.</li>
 *   <li>Beim Bestaetigen zusaetzlich der Haken "als Unternehmer"
 *       (Rechtspruefung Frage 27): ohne ihn 400 UNTERNEHMER, kein Laden.
 *       Nachweis mit Fassungen, Zeitpunkt, E-Mail, Sprache und genauem
 *       Haken-Text (ZustimmungNachweis).</li>
 *   <li>Fehlt AGB_VERSION oder AVV_VERSION, ist die Anmeldung aus (404):
 *       sonst entstuende ein Laden, der einem Entwurf oder nichts zugestimmt
 *       hat. Vorher entstand er dann ohne Zustimmung.</li>
 * </ul>
 */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:selbstanmeldung;DB_CLOSE_DELAY=-1",
        "stempelkarte.selbst-anmeldung.aktiv=true",
        "stempelkarte.gratis-monat-schluessel=test-geheimnis",
        "stempelkarte.selbst-anmeldung.mails-pro-tag=1000",
        "stempelkarte.agb.pflicht=true",
        "stempelkarte.agb.version=2026-12-01",
        "stempelkarte.avv.version=2026-12-01-avv",
        "FRONTEND_URL=https://app.test"})
@AutoConfigureMockMvc
class SelbstAnmeldungTest {

    @Autowired private MockMvc mvc;
    @Autowired private ShopRepository shops;
    @Autowired private StaffTokenRepository staffTokens;
    @Autowired private SelbstAnmeldungRepository anmeldungen;
    @Autowired private SelbstAnmeldungService service;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private EmailService mail;
    @MockitoBean private Geocoder geocoder;
    // Sonst ruft das Aendern einer Karte echt bei Google an (Dienstkonto liegt lokal).
    @MockitoBean private com.example.stemplekarte.wallet.GoogleWalletService googleWallet;

    private final ObjectMapper json = new ObjectMapper();
    // Jede Anfrage von einer eigenen IP: sonst greift die Drossel testuebergreifend.
    private static final AtomicInteger IP = new AtomicInteger(1);

    @Autowired @org.springframework.beans.factory.annotation.Qualifier("applicationTaskExecutor")
    private org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor versand;

    /** Mails laufen auf einem anderen Thread: keine darf beim Mock des naechsten Tests landen. */
    @org.junit.jupiter.api.AfterEach
    void versandFertig() throws InterruptedException {
        warteAufVersand(versand);
    }

    static void warteAufVersand(org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor v)
            throws InterruptedException {
        long bis = System.currentTimeMillis() + 5000;
        while ((v.getActiveCount() > 0 || !v.getThreadPoolExecutor().getQueue().isEmpty())
                && System.currentTimeMillis() < bis) {
            Thread.sleep(20);
        }
    }

    @BeforeEach
    void mailGehtRaus() {
        when(mail.sendAnmeldeMail(anyString(), anyString(), any(), anyString(), anyInt())).thenReturn(true);
    }

    static String neueIp() {
        int n = IP.getAndIncrement();
        return "10.1." + (n / 250) + "." + (n % 250 + 1);
    }

    static String email() {
        return "laden-" + UUID.randomUUID().toString().substring(0, 8) + "@test.invalid";
    }

    private ResultActions anmelden(String name, String email, String lang, String ip) throws Exception {
        return mvc.perform(post("/api/public/anmeldung").header("X-Forwarded-For", ip)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(java.util.Map.of(
                        "name", name, "email", email, "language", lang, "zustimmung", true))));
    }

    /** Link aus der letzten Bestaetigungs-Mail an diese Adresse. */
    private String token(String email) {
        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        // Die Mail geht erst nach dem Commit auf einem anderen Thread raus.
        verify(mail, timeout(5000).atLeastOnce()).sendAnmeldeMail(eq(email), anyString(),
                eq(EmailService.AnmeldeMail.BESTAETIGEN), link.capture(), anyInt());
        String l = link.getValue();
        assertThat(l).matches("https://app\\.test/anmeldung/bestaetigen\\?(lang=(en|ar|tr)&)?token=.+");
        return l.substring(l.indexOf("token=") + 6);
    }

    private ResultActions bestaetigen(String token) throws Exception {
        return bestaetigen(token, "geheim123");
    }

    private ResultActions bestaetigen(String token, String passwort) throws Exception {
        return mvc.perform(post("/api/public/anmeldung/bestaetigen").header("X-Forwarded-For", neueIp())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(java.util.Map.of("token", token, "password", passwort,
                        "zustimmung", true, "unternehmer", true, "language", "de"))));
    }

    private ResultActions login(String email, String passwort) throws Exception {
        return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(java.util.Map.of("email", email, "password", passwort))));
    }

    @Test
    void statusSagtAktiv() throws Exception {
        mvc.perform(get("/api/public/anmeldung")).andExpect(status().isOk())
                .andExpect(jsonPath("$.aktiv").value(true))
                .andExpect(jsonPath("$.agbVersion").value("2026-12-01"))
                .andExpect(jsonPath("$.avvVersion").value("2026-12-01-avv"));
    }

    @Test
    void anmeldungLegtErstNachDemKlickEinenLadenAn() throws Exception {
        String e = email();
        anmelden("Café Sonne", e, "tr", neueIp()).andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        assertThat(shops.existsByEmail(e)).isFalse();
        verify(mail, timeout(5000)).sendAnmeldeMail(eq(e), eq("tr"),
                eq(EmailService.AnmeldeMail.BESTAETIGEN), anyString(), eq(48));

        Instant vorher = Instant.now();
        String antwort = bestaetigen(token(e)).andExpect(status().isOk())
                .andExpect(jsonPath("$.rolle").value("SHOP"))
                .andExpect(jsonPath("$.name").value("Café Sonne"))
                .andReturn().getResponse().getContentAsString();
        JsonNode a = json.readTree(antwort);
        assertThat(a.path("token").asText()).isNotBlank();
        assertThat(a.path("gratisMonat").asBoolean()).isTrue();

        Shop s = shops.findById(a.path("shopId").asText()).orElseThrow();
        assertThat(s.getEmail()).isEqualTo(e);
        assertThat(s.getSelbstAngemeldetAm()).isNotNull();
        assertThat(s.isAssistentOffen()).isTrue();
        assertThat(s.getTarif()).isNotEqualTo(Tarif.KETTE);
        assertThat(s.getLanguageOrDefault()).isEqualTo("tr");
        assertThat(s.getTestBis()).isAfter(vorher.plus(Duration.ofDays(29)));
        assertThat(staffTokens.findByShop(s)).hasSize(1);

        // Der Token aus der Antwort oeffnet sofort den Laden-Bereich.
        mvc.perform(get("/api/shop/me").header("Authorization", "Bearer " + a.path("token").asText()))
                .andExpect(status().isOk());
        // Und das Passwort von der Seite hinter dem Link gilt fuer den normalen Login.
        login(e, "geheim123").andExpect(status().isOk());
    }

    @Test
    void zweiterKlickSagtSchonBestaetigt() throws Exception {
        String e = email();
        anmelden("Friseur Kamm", e, "de", neueIp()).andExpect(status().isOk());
        String t = token(e);
        bestaetigen(t).andExpect(status().isOk());
        bestaetigen(t).andExpect(status().isConflict())
                .andExpect(jsonPath("$.fehler").value("SCHON_BESTAETIGT"));
    }

    @Test
    void falscherLinkUndAbgelaufenerLink() throws Exception {
        bestaetigen("gibt-es-nicht").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fehler").value("UNGUELTIG"));

        String e = email();
        anmelden("Döner Eck", e, "de", neueIp()).andExpect(status().isOk());
        jdbc.update("update selbst_anmeldung set gueltig_bis = ? where email = ?",
                java.sql.Timestamp.from(Instant.now().minusSeconds(60)), e);
        bestaetigen(token(e)).andExpect(status().isGone())
                .andExpect(jsonPath("$.fehler").value("ABGELAUFEN"));
        assertThat(shops.existsByEmail(e)).isFalse();
    }

    @Test
    void bestehendeEmailBekommtDieselbeAntwortUndNurEinenHinweis() throws Exception {
        String e = email();
        String neu = anmelden("Neuer Laden", email(), "de", neueIp())
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        mvc.perform(post("/api/admin/shops/create").with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + e + "\",\"password\":\"altes-pw-123\",\"name\":\"Alt\",\"maxTokens\":3}"))
                .andExpect(status().isOk());
        String alt = anmelden("Fremder", e.toUpperCase(), "en", neueIp())
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        assertThat(alt).isEqualTo(neu);
        verify(mail, timeout(5000)).sendAnmeldeMail(eq(e), eq("en"), eq(EmailService.AnmeldeMail.SCHON_KONTO),
                eq("https://app.test/login"), anyInt());
        assertThat(anmeldungen.findByEmail(e)).isEmpty();
        // Name und Passwort des bestehenden Ladens unveraendert.
        Shop s = shops.findByEmail(e).orElseThrow();
        assertThat(s.getName()).isEqualTo("Alt");
        assertThat(s.getSelbstAngemeldetAm()).isNull();
    }

    @Test
    void gratisMonatNurEinmalAuchMitPlusZusatz() throws Exception {
        String basis = "gratis-" + UUID.randomUUID().toString().substring(0, 8);
        String erste = basis + "@test.invalid";
        String id = json.readTree(mvc.perform(post("/api/admin/shops/create").with(user("admin").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + erste + "\",\"password\":\"geheim123\",\"name\":\"Erst\",\"maxTokens\":3}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("id").asText();
        mvc.perform(delete("/api/admin/shops/" + id).with(user("admin").roles("ADMIN"))).andExpect(status().isOk());

        String zweite = basis + "+neu@test.invalid";
        anmelden("Wieder da", zweite, "de", neueIp()).andExpect(status().isOk());
        String antwort = bestaetigen(token(zweite)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode a = json.readTree(antwort);
        assertThat(a.path("gratisMonat").asBoolean()).isFalse();
        Shop s = shops.findById(a.path("shopId").asText()).orElseThrow();
        assertThat(s.testTageUebrig(Instant.now())).isEqualTo(0);
    }

    @Test
    void erneutSchicktNeuenLinkUndDerAlteGiltNichtMehr() throws Exception {
        String e = email();
        anmelden("Eiscafé Venezia", e, "de", neueIp()).andExpect(status().isOk());
        String alt = token(e);
        clearInvocations(mail);

        mvc.perform(post("/api/public/anmeldung/erneut").header("X-Forwarded-For", neueIp())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + e + "\"}"))
                .andExpect(status().isOk());
        String neu = token(e);
        assertThat(neu).isNotEqualTo(alt);
        bestaetigen(alt).andExpect(status().isBadRequest());
        bestaetigen(neu).andExpect(status().isOk());
    }

    /**
     * Die Mail wird oft auf einem anderen Geraet geoeffnet: ohne Sprache im
     * Link sah, wer sich auf Arabisch angemeldet hat, die Seite auf Deutsch.
     */
    @Test
    void linkTraegtDieSpracheDerAnmeldung() throws Exception {
        String e = email();
        anmelden("Laden", e, "ar", neueIp()).andExpect(status().isOk());
        ArgumentCaptor<String> link = ArgumentCaptor.forClass(String.class);
        verify(mail, timeout(5000)).sendAnmeldeMail(eq(e), eq("ar"),
                eq(EmailService.AnmeldeMail.BESTAETIGEN), link.capture(), anyInt());
        assertThat(link.getValue()).startsWith("https://app.test/anmeldung/bestaetigen?lang=ar&token=");
        String token = link.getValue().substring(link.getValue().indexOf("token=") + 6);
        bestaetigen(token).andExpect(status().isOk());
        assertThat(shops.findByEmail(e).orElseThrow().getLanguage()).isEqualTo("ar");
    }

    @Test
    void erneutFuerUnbekannteEmailAntwortetGleichOhneMail() throws Exception {
        mvc.perform(post("/api/public/anmeldung/erneut").header("X-Forwarded-For", neueIp())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + email() + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true));
        verify(mail, after(300).never()).sendAnmeldeMail(anyString(), anyString(), any(), anyString(), anyInt());
    }

    @Test
    void zweiteAnmeldungMitDerselbenEmailUeberschreibtDieErste() throws Exception {
        String e = email();
        anmelden("Erster Name", e, "de", neueIp()).andExpect(status().isOk());
        String alt = token(e);
        clearInvocations(mail);
        anmelden("Zweiter Name", e, "de", neueIp()).andExpect(status().isOk());
        String neu = token(e);

        bestaetigen(alt).andExpect(status().isBadRequest());
        bestaetigen(neu).andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Zweiter Name"));
    }

    /**
     * Angriff "Konto vorab kapern" (Review 07.12.): Fremder schickt die
     * E-Mail des Inhabers mit eigenem Passwort hinterher, der Inhaber klickt
     * den neuesten Link. Vorher lief das Konto dann mit dem Passwort des
     * Fremden. Jetzt gibt es im Formular kein Passwort mehr: festgelegt wird
     * es erst hinter dem Link, also nur von dem, der das Postfach hat.
     */
    @Test
    void fremderKannKeinPasswortUnterschieben() throws Exception {
        String e = email();
        anmelden("Echter Laden", e, "de", neueIp()).andExpect(status().isOk());
        // Der Fremde schickt ein Passwort mit - es wird ignoriert.
        mvc.perform(post("/api/public/anmeldung").header("X-Forwarded-For", neueIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of(
                                "name", "Echter Laden", "email", e, "password", "fremdes-pw-1", "language", "de",
                                "zustimmung", true))))
                .andExpect(status().isOk());
        String neuesterLink = token(e);

        // Der Inhaber klickt den neuesten Link und legt sein Passwort fest.
        bestaetigen(neuesterLink, "inhaber-pw-1").andExpect(status().isOk());
        login(e, "inhaber-pw-1").andExpect(status().isOk());
        login(e, "fremdes-pw-1").andExpect(status().isBadRequest());
    }

    @Test
    void linkPruefenZeigtEmailUndNameOhneEtwasAnzulegen() throws Exception {
        String e = email();
        anmelden("Pruefladen", e, "de", neueIp()).andExpect(status().isOk());
        mvc.perform(post("/api/public/anmeldung/link").header("X-Forwarded-For", neueIp())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"" + token(e) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(e))
                .andExpect(jsonPath("$.name").value("Pruefladen"));
        assertThat(shops.existsByEmail(e)).isFalse();
        mvc.perform(post("/api/public/anmeldung/link").header("X-Forwarded-For", neueIp())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"token\":\"falsch\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fehler").value("UNGUELTIG"));
    }

    /**
     * Die Mail geht erst nach dem Commit raus (Review 07.12.). Scheitert sie
     * dann, bleibt die offene Anmeldung stehen und "Link erneut schicken"
     * hilft - vorher sagte das Formular 503, aber nur, weil es auf den
     * Mailserver wartete (und die Wartezeit verriet bekannte Adressen).
     */
    @Test
    void mailGingNichtRaus_anmeldungBleibtUndErneutHilft() throws Exception {
        when(mail.sendAnmeldeMail(anyString(), anyString(), any(), anyString(), anyInt())).thenReturn(false);
        String e = email();
        anmelden("Ohne Mail", e, "de", neueIp()).andExpect(status().isOk());
        verify(mail, timeout(5000)).sendAnmeldeMail(eq(e), anyString(), any(), anyString(), anyInt());
        assertThat(anmeldungen.findByEmail(e)).isPresent();

        when(mail.sendAnmeldeMail(anyString(), anyString(), any(), anyString(), anyInt())).thenReturn(true);
        clearInvocations(mail);
        mvc.perform(post("/api/public/anmeldung/erneut").header("X-Forwarded-For", neueIp())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + e + "\"}"))
                .andExpect(status().isOk());
        bestaetigen(token(e)).andExpect(status().isOk());
    }

    @Test
    void eingabenWerdenGeprueft() throws Exception {
        anmelden("L", email(), "de", neueIp()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fehler").value("NAME"));
        anmelden("Laden", "keine-mail", "de", neueIp()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fehler").value("EMAIL"));
        anmelden("Laden", "a@b", "de", neueIp()).andExpect(status().isBadRequest());
        verify(mail, after(300).never()).sendAnmeldeMail(anyString(), anyString(), any(), anyString(), anyInt());
    }

    @Test
    void ohneZustimmungKeineAnmeldung() throws Exception {
        for (String body : new String[]{
                "{\"name\":\"Laden\",\"email\":\"%s\",\"language\":\"de\"}",
                "{\"name\":\"Laden\",\"email\":\"%s\",\"language\":\"de\",\"zustimmung\":false}"}) {
            String e = email();
            mvc.perform(post("/api/public/anmeldung").header("X-Forwarded-For", neueIp())
                            .contentType(MediaType.APPLICATION_JSON).content(body.formatted(e)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.fehler").value("ZUSTIMMUNG"));
            assertThat(anmeldungen.findByEmail(e)).isEmpty();
        }
        verify(mail, after(300).never()).sendAnmeldeMail(anyString(), anyString(), any(), anyString(), anyInt());
    }

    /**
     * Gespeichert wird der Haken hinter dem Link, nicht der im Formular: ins
     * Formular kann jeder eine fremde Adresse tippen, erst der Link beweist
     * das Postfach. Ohne Haken dort kein Laden, und der Link gilt weiter.
     */
    @Test
    void bestaetigenOhneZustimmungLegtKeinenLadenAn() throws Exception {
        String e = email();
        anmelden("Ohne Haken", e, "de", neueIp()).andExpect(status().isOk());
        String t = token(e);
        for (String body : new String[]{
                "{\"token\":\"%s\",\"password\":\"geheim123\"}",
                "{\"token\":\"%s\",\"password\":\"geheim123\",\"zustimmung\":false}"}) {
            mvc.perform(post("/api/public/anmeldung/bestaetigen").header("X-Forwarded-For", neueIp())
                            .contentType(MediaType.APPLICATION_JSON).content(body.formatted(t)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.fehler").value("ZUSTIMMUNG"));
        }
        assertThat(shops.existsByEmail(e)).isFalse();
        bestaetigen(t).andExpect(status().isOk());
    }

    /**
     * Der Haken beim Bestaetigen ist dieselbe Zustimmung wie im AGB-Dialog: der
     * neue Laden hat die aktuelle Fassung akzeptiert (Zeitpunkt = Bestaetigung,
     * Login = seine gerade bewiesene E-Mail), der Dialog kommt nicht, und im
     * Admin steht er nicht unter "noch nicht zugestimmt".
     */
    @Test
    void zustimmungBeimBestaetigenGiltAlsAgbZustimmung() throws Exception {
        String e = email();
        anmelden("Haken Laden", e, "de", neueIp()).andExpect(status().isOk());
        String t = token(e);
        Instant vorher = Instant.now();
        Thread.sleep(5);
        String antwort = bestaetigen(t).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Instant nachher = Instant.now();
        JsonNode a = json.readTree(antwort);
        Shop s = shops.findById(a.path("shopId").asText()).orElseThrow();
        assertThat(s.hatAgbAkzeptiert("2026-12-01")).isTrue();
        assertThat(s.hatAvvAkzeptiert("2026-12-01-avv")).isTrue();
        assertThat(s.getAgbAkzeptiertVon()).isEqualTo(e);
        // Zeitpunkt der Bestaetigung, nicht des Formulars.
        assertThat(s.getAgbAkzeptiertAm()).isAfter(vorher).isBeforeOrEqualTo(nachher);

        mvc.perform(get("/api/shop/me").header("Authorization", "Bearer " + a.path("token").asText()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.agb.akzeptiert").value(true))
                .andExpect(jsonPath("$.agb.avvAkzeptiert").value(true))
                // Inhaber und Anschrift fehlen noch, die fragt Schritt 1 des
                // Assistenten - kein Dialog darueber.
                .andExpect(jsonPath("$.agb.angabenFehlen").value(true))
                .andExpect(jsonPath("$.agb.zustimmungNoetig").value(false));
    }

    @Autowired private com.example.stemplekarte.service.AgbService agbDienst;
    @Autowired private com.example.stemplekarte.repository.ZustimmungNachweisRepository nachweise;

    /**
     * Der Unternehmer-Haken hat ein eigenes Pflichtfeld (OLG Hamm: die
     * Bestaetigung darf nicht im AGB-Haken untergehen). Ohne ihn kein Laden,
     * und der Link gilt weiter.
     */
    @Test
    void bestaetigenOhneUnternehmerHakenLegtKeinenLadenAn() throws Exception {
        String e = email();
        anmelden("Ohne Unternehmer", e, "de", neueIp()).andExpect(status().isOk());
        String t = token(e);
        for (String body : new String[]{
                "{\"token\":\"%s\",\"password\":\"geheim123\",\"zustimmung\":true}",
                "{\"token\":\"%s\",\"password\":\"geheim123\",\"zustimmung\":true,\"unternehmer\":false}"}) {
            mvc.perform(post("/api/public/anmeldung/bestaetigen").header("X-Forwarded-For", neueIp())
                            .contentType(MediaType.APPLICATION_JSON).content(body.formatted(t)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.fehler").value("UNTERNEHMER"));
        }
        assertThat(shops.existsByEmail(e)).isFalse();
        bestaetigen(t).andExpect(status().isOk());
    }

    /**
     * Nachweis nach Frage 3: beide Fassungen, Zeitpunkt, Laden, E-Mail,
     * Sprache der Oberflaeche beim Klick (hier Arabisch, angemeldet auf
     * Deutsch) und der genaue Text beider Haken in dieser Sprache.
     */
    @Test
    void nachweisHaeltFassungenSpracheUndHakenText() throws Exception {
        String e = email();
        anmelden("Nachweis Laden", e, "de", neueIp()).andExpect(status().isOk());
        String antwort = mvc.perform(post("/api/public/anmeldung/bestaetigen").header("X-Forwarded-For", neueIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("token", token(e), "password", "geheim123",
                                "zustimmung", true, "unternehmer", true, "language", "ar"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String shopId = json.readTree(antwort).path("shopId").asText();
        Shop s = shops.findById(shopId).orElseThrow();
        assertThat(s.hatAvvAkzeptiert("2026-12-01-avv")).isTrue();
        assertThat(s.getAvvAkzeptiertAm()).isEqualTo(s.getAgbAkzeptiertAm());

        var liste = nachweise.findByShopIdOrderByZeitpunktAsc(shopId);
        assertThat(liste).hasSize(1);
        var n = liste.get(0);
        assertThat(n.getArt()).isEqualTo("ANMELDUNG");
        assertThat(n.getAgbVersion()).isEqualTo("2026-12-01");
        assertThat(n.getAvvVersion()).isEqualTo("2026-12-01-avv");
        assertThat(n.getEmail()).isEqualTo(e);
        assertThat(n.getSprache()).isEqualTo("ar");
        assertThat(n.getUnternehmer()).isTrue();
        assertThat(n.getZeitpunkt()).isEqualTo(s.getAgbAkzeptiertAm());
        assertThat(n.getHakenText()).isEqualTo(
                com.example.stemplekarte.service.ZustimmungTexte.anmeldung("ar"));
        assertThat(n.getHakenText()).contains("(AVV)").contains("\n");
    }

    /**
     * AVV_VERSION leer (Fassung noch nicht gesetzt): die Anmeldung ist aus,
     * auch mit Schalter. Vorher entstand der Laden dann ohne Zustimmung - er
     * haette einem Entwurf zugestimmt, der spaeter als Vertrag gaelte.
     */
    @Test
    void ohneFassungIstDieAnmeldungAus() throws Exception {
        Object ziel = org.springframework.test.util.AopTestUtils.getTargetObject(service);
        String e = email();
        anmelden("Vorher", e, "de", neueIp()).andExpect(status().isOk());
        String t = token(e);
        org.springframework.test.util.ReflectionTestUtils.setField(ziel, "agb",
                new com.example.stemplekarte.service.AgbService(true, "2026-12-01", "", shops, nachweise));
        try {
            mvc.perform(get("/api/public/anmeldung")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.aktiv").value(false))
                    .andExpect(jsonPath("$.agbVersion").doesNotExist());
            anmelden("Ohne Fassung", email(), "de", neueIp()).andExpect(status().isNotFound());
            bestaetigen(t).andExpect(status().isNotFound());
            assertThat(shops.existsByEmail(e)).isFalse();
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(ziel, "agb", agbDienst);
        }
    }

    @Test
    void passwortWirdBeimBestaetigenGeprueft() throws Exception {
        String e = email();
        anmelden("Laden", e, "de", neueIp()).andExpect(status().isOk());
        String t = token(e);
        bestaetigen(t, "kurz").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fehler").value("PASSWORT"));
        // 37 x "ä" sind 74 Bytes: BCrypt wuerde still abschneiden.
        bestaetigen(t, "ä".repeat(37)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fehler").value("PASSWORT"));
        assertThat(shops.existsByEmail(e)).isFalse();
        // Der Link gilt danach weiter.
        bestaetigen(t).andExpect(status().isOk());
    }

    @Test
    void drosselJeIpUndJeEmail() throws Exception {
        String ip = neueIp();
        for (int i = 0; i < 5; i++) {
            anmelden("Laden " + i, email(), "de", ip).andExpect(status().isOk());
        }
        anmelden("Laden 6", email(), "de", ip).andExpect(status().isTooManyRequests());

        // Je E-Mail zaehlt die normierte Adresse: "+1", "+2" ... sind dieselbe.
        String basis = "drossel-" + UUID.randomUUID().toString().substring(0, 8);
        for (int i = 0; i < 3; i++) {
            anmelden("Laden", basis + "+" + i + "@test.invalid", "de", neueIp())
                    .andExpect(status().isOk());
        }
        anmelden("Laden", basis + "@test.invalid", "de", neueIp())
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void honigtopfSchicktKeineMail() throws Exception {
        mvc.perform(post("/api/public/anmeldung").header("X-Forwarded-For", neueIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bot\",\"email\":\"" + email() + "\",\"password\":\"geheim123\","
                                + "\"website\":\"http://spam.test\"}"))
                .andExpect(status().isOk());
        verify(mail, after(300).never()).sendAnmeldeMail(anyString(), anyString(), any(), anyString(), anyInt());
    }

    @Test
    void aufraeumenLoeschtAlteAnmeldungen() throws Exception {
        String alt = email();
        String frisch = email();
        anmelden("Alt", alt, "de", neueIp()).andExpect(status().isOk());
        anmelden("Frisch", frisch, "de", neueIp()).andExpect(status().isOk());
        jdbc.update("update selbst_anmeldung set gueltig_bis = ? where email = ?",
                java.sql.Timestamp.from(Instant.now().minus(Duration.ofDays(6))), alt);

        assertThat(service.aufraeumen(Instant.now())).isGreaterThanOrEqualTo(1);
        assertThat(anmeldungen.findByEmail(alt)).isEmpty();
        assertThat(anmeldungen.findByEmail(frisch)).isPresent();
    }

    @Test
    void adminListeZeigtSelbstAngemeldet() throws Exception {
        String e = email();
        anmelden("Liste", e, "de", neueIp()).andExpect(status().isOk());
        String id = json.readTree(bestaetigen(token(e)).andReturn().getResponse().getContentAsString())
                .path("shopId").asText();
        JsonNode liste = json.readTree(mvc.perform(get("/api/admin/shops").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        JsonNode zeile = null;
        for (JsonNode z : liste) if (z.path("id").asText().equals(id)) zeile = z;
        assertThat(zeile).isNotNull();
        assertThat(zeile.path("selbstAngemeldetAm").asText()).isNotBlank();
        assertThat(SelbstAnmeldung.GUELTIG).isEqualTo(Duration.ofHours(48));
    }
}
