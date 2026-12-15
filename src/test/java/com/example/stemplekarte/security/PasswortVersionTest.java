package com.example.stemplekarte.security;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.GuthabenTestBasis;
import com.example.stemplekarte.service.ShopService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Neues Passwort = alle bisherigen Laden-Logins sind abgemeldet. Haelt fest:
 * ein Token ohne Versionszahl (vor dem Deploy ausgestellt) gilt weiter, bis
 * sich das Passwort zum ersten Mal aendert, und ein Speichern mit einer frueher
 * geladenen Zeile dreht weder Passwort noch Version zurueck.
 */
class PasswortVersionTest extends GuthabenTestBasis {

    @Autowired private MockMvc mvc;
    @Autowired private JwtService jwt;
    @Autowired private ShopService dienst;
    @Autowired private PasswordEncoder passwoerter;
    @Value("${stempelkarte.jwt-secret}") private String geheim;

    private int ich(String token) throws Exception {
        return mvc.perform(get("/api/shop/me").header("Authorization", "Bearer " + token)).andReturn().getResponse().getStatus();
    }

    private void neuesPasswort(Shop s, String passwort) throws Exception {
        assertThat(mvc.perform(post("/api/admin/shops/password").header("Authorization", "Bearer " + jwt.generateAdminToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"shopId\":\"" + s.getId() + "\",\"newPassword\":\"" + passwort + "\"}"))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
    }

    /** So sahen die Tokens vor der Umstellung aus. */
    private String ohneVersion(Shop s) {
        Map<String, Object> inhalt = new java.util.HashMap<>(Jwts.parser()
                .verifyWith(Keys.hmacShaKeyFor(geheim.getBytes(StandardCharsets.UTF_8))).build()
                .parseSignedClaims(jwt.generateToken(s.getId(), s.getEmail(), 0)).getPayload());
        assertThat(inhalt).containsKey("ver");
        inhalt.remove("ver");
        inhalt.remove("exp");
        inhalt.remove("iat");
        return Jwts.builder().claims(inhalt).expiration(new Date(System.currentTimeMillis() + 600_000))
                .signWith(Keys.hmacShaKeyFor(geheim.getBytes(StandardCharsets.UTF_8))).compact();
    }

    @Test
    void neuesPasswort_meldetAlleAb_auchTokensVonVorDemDeploy() throws Exception {
        Shop s = laden("Passwort"), anderer = laden("Anderer");
        String alt = ohneVersion(s), neu0 = jwt.generateToken(s.getId(), s.getEmail(), 0);
        String support = jwt.generateSupportToken(s.getId(), 0), fremd = ohneVersion(anderer);
        for (String t : new String[]{alt, neu0, support, fremd}) assertThat(ich(t)).isEqualTo(200);

        neuesPasswort(s, "Neues-Passwort-1");
        for (String t : new String[]{alt, neu0, support}) assertThat(ich(t)).isIn(401, 403);
        assertThat(ich(fremd)).isEqualTo(200);

        String frisch = dienst.login(s.getEmail(), "Neues-Passwort-1");
        assertThat(ich(frisch)).isEqualTo(200);
        neuesPasswort(s, "Neues-Passwort-2");
        assertThat(ich(frisch)).isIn(401, 403);
        assertThat(ich(jwt.generateToken(s.getId(), s.getEmail(), 2))).isEqualTo(200);
        assertThat(ich(jwt.generateToken(s.getId(), s.getEmail(), 3))).isIn(401, 403);
    }

    @Test
    void alteZeileZurueckgespeichert_aendertWederPasswortNochVersion() throws Exception {
        Shop veraltet = laden("Veraltet");
        String alt = jwt.generateToken(veraltet.getId(), veraltet.getEmail(), 0);
        neuesPasswort(veraltet, "Neues-Passwort-1");
        veraltet.setGeoBefreit(false);
        shops.save(veraltet);
        Shop jetzt = shops.findById(veraltet.getId()).orElseThrow();
        assertThat(jetzt.getTokenVersion()).isEqualTo(1);
        assertThat(passwoerter.matches("Neues-Passwort-1", jetzt.getPasswordHash())).isTrue();
        assertThat(ich(alt)).isIn(401, 403);
    }
}
