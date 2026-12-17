package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.EmailService;
import com.example.stemplekarte.service.KundenCookie;
import com.example.stemplekarte.service.SelbstScanCode;
import com.example.stemplekarte.wallet.GoogleWalletService;
import com.example.stemplekarte.wallet.WalletNotifier;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Selbst-Scan mit echter Datenbank und echten Transaktionen: der ganze Weg
 * durch die Filterkette, die Sperrzeit danach, und mehrere gleichzeitige
 * Aufrufe mit demselben Code und Cookie geben genau einen Stempel.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:selbstscanwettlauf;DB_CLOSE_DELAY=-1",
        "stempelkarte.nfc.enabled=true",
        "stempelkarte.nfc.cookie-secret=" + SelbstScanWettlaufTest.SECRET})
@AutoConfigureMockMvc
class SelbstScanWettlaufTest {

    static final String SECRET = "test-geheim-mindestens-32-zeichen-lang-ok";

    @Autowired private MockMvc mvc;
    @Autowired private SelbstScanController controller;
    @Autowired private ShopRepository shops;
    @Autowired private CardRepository cards;
    @Autowired private StaffTokenRepository tokens;
    @Autowired private CustomerService kunden;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private EmailService mail;
    @MockitoBean private GoogleWalletService google;
    @MockitoBean private WalletNotifier notifier;

    private Shop shop;
    private Card card;
    private CustomerCard cc;
    private StaffToken display;

    @BeforeEach
    void aufbau() {
        Shop s = Shop.create(UUID.randomUUID() + "@test.invalid", "hash", "Selbst-Scan-Laden", 5);
        s.setGeoBefreit(true);
        shop = shops.save(s);
        card = cards.save(Card.create(shop, "Karte", "x", 10, "Kaffee"));
        cc = kunden.registerForCardBestaetigt("Ana", UUID.randomUUID() + "@test.invalid", card.getId(),
                false, null, null, null);
        display = tokens.save(StaffToken.create(shop, "Display Tresen", "ANZEIGE"));
    }

    private String code() {
        return SelbstScanCode.erzeugen(new SelbstScanCode.Inhalt(shop.getId(), display.getKennung(), card.getId()),
                SECRET, Instant.now());
    }

    private Cookie cookie() {
        MockHttpServletResponse res = new MockHttpServletResponse();
        KundenCookie.setzen(res, card.getId(), cc.getCustomer().getId(), SECRET, false);
        String h = res.getHeader("Set-Cookie");
        return new Cookie(KundenCookie.name(card.getId()), h.substring(h.indexOf('=') + 1, h.indexOf(';')));
    }

    private long stempelImProtokoll() {
        return jdbc.queryForObject("select count(*) from scan_logs where shop_id = ?", Long.class, shop.getId());
    }

    @Test
    void ganzerWeg_dannSperrzeit() throws Exception {
        String code = code();
        var erste = mvc.perform(get("/s/" + code).cookie(cookie())).andReturn().getResponse();
        assertThat(erste.getStatus()).isEqualTo(200);
        assertThat(erste.getContentAsString(StandardCharsets.UTF_8)).contains("Stempel erhalten");
        assertThat(jdbc.queryForObject("select staff_label from scan_logs where shop_id = ?", String.class,
                shop.getId())).isEqualTo("Scan-Display: Display Tresen");

        var zweite = mvc.perform(get("/s/" + code).cookie(cookie())).andReturn().getResponse();
        assertThat(zweite.getContentAsString(StandardCharsets.UTF_8)).contains("Kein Stempel");
        assertThat(stempelImProtokoll()).isEqualTo(1);
    }

    @Test
    void ohneCookie_keinStempel() throws Exception {
        var r = mvc.perform(get("/s/" + code())).andReturn().getResponse();
        assertThat(r.getStatus()).isEqualTo(200);
        assertThat(r.getContentAsString(StandardCharsets.UTF_8)).contains("Noch keine Karte");
        assertThat(stempelImProtokoll()).isZero();
    }

    @Test
    void zugangGeloescht_codeSofortWertlos() throws Exception {
        String code = code();
        tokens.delete(display);
        var r = mvc.perform(get("/s/" + code).cookie(cookie())).andReturn().getResponse();
        assertThat(r.getContentAsString(StandardCharsets.UTF_8)).contains("Bitte nochmal scannen");
        assertThat(stempelImProtokoll()).isZero();
    }

    @Test
    void gleichzeitigeAufrufe_genauEinStempel() throws Exception {
        String code = code();
        int n = 8;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> ergebnisse = new ArrayList<>();
        try {
            for (int i = 0; i < n; i++) {
                ergebnisse.add(pool.submit(() -> {
                    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/s/" + code);
                    req.setCookies(cookie());
                    start.await();
                    return controller.scannen(code, req, new MockHttpServletResponse()).getBody();
                }));
            }
            start.countDown();
            int erhalten = 0;
            for (Future<String> f : ergebnisse) {
                if (f.get(60, TimeUnit.SECONDS).contains("Stempel erhalten")) erhalten++;
            }
            assertThat(erhalten).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(stempelImProtokoll()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select stamps from customer_cards where id = ?", Integer.class, cc.getId()))
                .isEqualTo(1);
    }

    @Test
    void schalterAn_volleKarte_gleichzeitigeAufrufe_genauEinmalEingeloest() throws Exception {
        display.einloesenErlauben(true);
        display = tokens.save(display);
        jdbc.update("update customer_cards set stamps = 10 where id = ?", cc.getId());
        String code = code();
        int n = 8;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> ergebnisse = new ArrayList<>();
        try {
            for (int i = 0; i < n; i++) {
                ergebnisse.add(pool.submit(() -> {
                    MockHttpServletRequest req = new MockHttpServletRequest("GET", "/s/" + code);
                    req.setCookies(cookie());
                    start.await();
                    return controller.scannen(code, req, new MockHttpServletResponse()).getBody();
                }));
            }
            start.countDown();
            int eingeloest = 0;
            int gestempelt = 0;
            for (Future<String> f : ergebnisse) {
                String body = f.get(60, TimeUnit.SECONDS);
                if (body.contains("Prämie eingelöst")) eingeloest++;
                if (body.contains("Stempel erhalten")) gestempelt++;
            }
            assertThat(eingeloest).isEqualTo(1);
            assertThat(gestempelt).isZero();
        } finally {
            pool.shutdownNow();
        }
        assertThat(stempelImProtokoll()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select stamps from customer_cards where id = ?", Integer.class, cc.getId()))
                .isZero();
    }

    @Test
    void schalterAus_volleKarte_keinEinloesen() throws Exception {
        jdbc.update("update customer_cards set stamps = 10 where id = ?", cc.getId());
        var r = mvc.perform(get("/s/" + code()).cookie(cookie())).andReturn().getResponse();
        assertThat(r.getContentAsString(StandardCharsets.UTF_8)).contains("Kein Stempel");
        assertThat(stempelImProtokoll()).isZero();
        assertThat(jdbc.queryForObject("select stamps from customer_cards where id = ?", Integer.class, cc.getId()))
                .isEqualTo(10);
    }
}
