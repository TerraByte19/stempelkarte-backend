package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.FilialZugang;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopOrt;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.FilialZugangRepository;
import com.example.stemplekarte.repository.ShopOrtRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.security.LoginAttemptService;
import com.example.stemplekarte.service.FilialZugangService;
import com.example.stemplekarte.service.ShopService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Ohne richtiges Passwort sagt der Login nichts ueber das Konto: gleiche
 * Antwort und gleich viel Rechenarbeit, ob es fehlt, abgeschaltet ist oder nur
 * das Passwort nicht stimmt. Mit richtigem Passwort nennt er den Grund als code
 * und zaehlt das nicht als Fehlversuch.
 *
 * Die Rechenarbeit wird an den geprueften Hashes gemessen, nicht mit der
 * Stoppuhr: die schwankt auf einem vollen Rechner zu stark.
 */
class LoginVerraetNichtsTest {

    private static final String RICHTIG = "geheim123";
    private static final int STUFE = 4;

    /** Merkt sich jeden geprueften Hash. */
    private static class Mitschrift extends BCryptPasswordEncoder {
        final List<String> geprueft = new ArrayList<>();

        Mitschrift() { super(STUFE); }

        @Override
        public boolean matches(CharSequence roh, String hash) {
            geprueft.add(hash);
            return super.matches(roh, hash);
        }
    }

    private Mitschrift encoder;
    private MockMvc mvc;

    @BeforeEach
    void aufbau() {
        encoder = new Mitschrift();
        ShopRepository shops = mock(ShopRepository.class);
        FilialZugangRepository zugaenge = mock(FilialZugangRepository.class);
        ShopOrtRepository orte = mock(ShopOrtRepository.class);
        StaffTokenRepository staff = mock(StaffTokenRepository.class);
        JwtService jwt = new JwtService("test-secret-mindestens-32-zeichen-lang-0123456789");
        when(shops.findByEmail(any())).thenReturn(Optional.empty());
        when(zugaenge.findWithShopByBenutzername(any())).thenReturn(Optional.empty());
        when(zugaenge.save(any())).thenAnswer(a -> a.getArgument(0));

        Shop offen = laden(shops, "offen@laden.test");
        Shop aus = laden(shops, "aus@laden.test");
        aus.setActive(false);

        ShopOrt mitte = ShopOrt.create(offen, "Mitte", 52.5, 13.4);
        ShopOrt nord = ShopOrt.create(offen, "Nord", 52.5, 13.4);
        nord.setAktiv(false);
        when(orte.findById(mitte.getId())).thenReturn(Optional.of(mitte));
        when(orte.findById(nord.getId())).thenReturn(Optional.of(nord));

        zugang(zugaenge, offen, "filiale-offen", mitte);
        zugang(zugaenge, offen, "filiale-gesperrt", mitte).sperre(true);
        zugang(zugaenge, offen, "filiale-nord", nord);
        zugang(zugaenge, aus, "filiale-aus", mitte);

        mvc = MockMvcBuilders.standaloneSetup(new AuthController(
                        new ShopService(shops, staff, encoder, jwt),
                        new LoginAttemptService(),
                        new FilialZugangService(zugaenge, orte, staff, encoder, jwt)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private Shop laden(ShopRepository shops, String email) {
        Shop s = Shop.create(email, encoder.encode(RICHTIG), "Laden", 3);
        s.setTarif(Tarif.KETTE);
        when(shops.findByEmail(email)).thenReturn(Optional.of(s));
        return s;
    }

    private FilialZugang zugang(FilialZugangRepository zugaenge, Shop shop, String name, ShopOrt ort) {
        FilialZugang z = FilialZugang.create(shop, name, encoder.encode(RICHTIG), ort.getId());
        when(zugaenge.findWithShopByBenutzername(name)).thenReturn(Optional.of(z));
        return z;
    }

    private MockHttpServletResponse login(String name, String passwort) throws Exception {
        return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + name + "\",\"password\":\"" + passwort + "\"}"))
                .andReturn().getResponse();
    }

    private void sagtNichts(String text, String... namen) throws Exception {
        for (String name : namen) {
            encoder.geprueft.clear();
            MockHttpServletResponse r = login(name, "geraten");
            assertThat(r.getStatus()).as(name).isEqualTo(400);
            assertThat(r.getContentAsString(StandardCharsets.UTF_8)).as(name)
                    .isEqualTo("{\"error\":\"" + text + "\"}");
            // Genau eine Pruefung, mit derselben Stufe wie bei echten Konten.
            assertThat(encoder.geprueft).as(name).hasSize(1);
            assertThat(encoder.geprueft.get(0)).as(name).startsWith("$2a$0" + STUFE + "$").hasSize(60);
        }
    }

    @Test
    void falschesPasswort_ladenAntwortetImmerGleich() throws Exception {
        sagtNichts("E-Mail oder Passwort falsch",
                "offen@laden.test", "aus@laden.test", "gibt-es-nicht@laden.test");
    }

    @Test
    void falschesPasswort_filialeAntwortetImmerGleich() throws Exception {
        // "x!" kann gar kein Benutzername sein, auch das darf man nicht merken.
        sagtNichts(FilialZugangService.LOGIN_FALSCH,
                "filiale-offen", "filiale-gesperrt", "filiale-nord", "filiale-aus", "gibt-es-nicht", "x!");
    }

    /** Der Platzhalter ist kein Passwort: sein Klartext oeffnet kein Konto. */
    @Test
    void klartextDesPlatzhalters_kommtNichtRein() throws Exception {
        assertThat(login("gibt-es-nicht@laden.test", "kein-konto").getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo("{\"error\":\"E-Mail oder Passwort falsch\"}");
        assertThat(login("gibt-es-nicht", "kein-konto").getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo("{\"error\":\"" + FilialZugangService.LOGIN_FALSCH + "\"}");
    }

    private void nenntGrund(String name, String code, String text) throws Exception {
        MockHttpServletResponse r = login(name, RICHTIG);
        assertThat(r.getStatus()).as(name).isEqualTo(400);
        assertThat(r.getContentAsString(StandardCharsets.UTF_8)).as(name)
                .contains("\"code\":\"" + code + "\"", "\"error\":\"" + text + "\"");
    }

    @Test
    void richtigesPasswort_jederGrundHatSeinenCode() throws Exception {
        nenntGrund("aus@laden.test", "KONTO_DEAKTIVIERT", "Account ist deaktiviert");
        nenntGrund("filiale-aus", "KONTO_DEAKTIVIERT", "Account ist deaktiviert");
        nenntGrund("filiale-gesperrt", "LOGIN_GESPERRT", "Dieser Zugang ist gesperrt.");
        nenntGrund("filiale-nord", "FILIALE_AUS", FilialZugangService.FILIALE_AUS);
        assertThat(login("offen@laden.test", RICHTIG).getStatus()).isEqualTo(200);
        assertThat(login("filiale-offen", RICHTIG).getStatus()).isEqualTo(200);
    }

    @Test
    void richtigesPasswort_zaehltNichtAlsFehlversuch() throws Exception {
        for (String name : new String[]{"aus@laden.test", "filiale-gesperrt", "filiale-nord"}) {
            for (int i = 1; i <= 15; i++) {
                assertThat(login(name, RICHTIG).getStatus()).as(name + " " + i).isEqualTo(400);
            }
        }
        // Gegenstueck: geraten wird weiter gebremst, auch am abgeschalteten Konto.
        for (int i = 1; i <= 10; i++) {
            assertThat(login("aus@laden.test", "geraten").getStatus()).as("geraten " + i).isEqualTo(400);
        }
        assertThat(login("aus@laden.test", "geraten").getStatus()).isEqualTo(429);
    }
}
