package com.example.stemplekarte.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.util.Date;

@Service
public class JwtService {

    private final SecretKey key;
    private static final long EXPIRATION_MS = 7 * 24 * 60 * 60 * 1000L; // 7 Tage
    private static final long ADMIN_EXPIRATION_MS = 4 * 60 * 60 * 1000L; // 4 Stunden
    public static final long SUPPORT_EXPIRATION_MS = 60 * 60 * 1000L; // 1 Stunde

    public JwtService(@Value("${stempelkarte.jwt-secret}") String secret) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes());
    }

    /** Login fuer einen Laden, dessen Passwort nie geaendert wurde (Version 0). */
    public String generateToken(String shopId, String email) { return generateToken(shopId, email, 0); }

    /** version = Shop.getTokenVersion: nach einem neuen Passwort gelten aeltere Logins nicht mehr. */
    public String generateToken(String shopId, String email, int version) {
        return Jwts.builder()
                .subject(shopId)
                .claim("email", email)
                .claim("role", "SHOP")
                .claim("ver", version)
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + EXPIRATION_MS))
                .signWith(key)
                .compact();
    }

    public String generateAdminToken() {
        return Jwts.builder()
                .subject("admin")
                .claim("role", "ADMIN")
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + ADMIN_EXPIRATION_MS))
                .signWith(key)
                .compact();
    }

    /**
     * Support-Zugang: der Betreiber oeffnet das Dashboard eines Ladens aus dem
     * Admin-Panel, ohne dessen Passwort zu kennen oder zu aendern.
     *
     * <p>Rolle SHOP, damit der Token genau das darf, was der Laden darf - und
     * nichts im Admin-Bereich. "support" markiert ihn fuer den Hinweisbalken
     * im Dashboard. Laeuft nach einer Stunde ab statt nach sieben Tagen.
     */
    public String generateSupportToken(String shopId) { return generateSupportToken(shopId, 0); }

    public String generateSupportToken(String shopId, int version) {
        return Jwts.builder()
                .subject(shopId)
                .claim("role", "SHOP")
                .claim("ver", version)
                .claim("support", true)
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + SUPPORT_EXPIRATION_MS))
                .signWith(key)
                .compact();
    }

    /**
     * Unterkonto einer Filiale (Tarif Kette). Subject ist die ID des
     * FilialZugangs, nicht die des Ladens: so kann dieser Token nie mit einem
     * Inhaber-Token verwechselt werden. "ver" ist die Token-Version des
     * Zugangs - nach Passwortwechsel oder Sperre zaehlt sie hoch, und alle
     * aelteren Tokens sind sofort ungueltig.
     */
    public String generateFilialToken(String zugangId, String shopId, int version) {
        return Jwts.builder()
                .subject(zugangId)
                .claim("role", "FILIALE")
                .claim("shop", shopId)
                .claim("ver", version)
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + EXPIRATION_MS))
                .signWith(key)
                .compact();
    }

    /** Null, wenn der Token keine Version traegt. */
    public Integer extractVersion(String token) {
        return parseClaims(token).get("ver", Integer.class);
    }

    public boolean isSupport(String token) {
        try {
            return Boolean.TRUE.equals(parseClaims(token).get("support", Boolean.class));
        } catch (Exception e) {
            return false;
        }
    }


    public String extractShopId(String token) {
        return parseClaims(token).getSubject();
    }

    public String extractRole(String token) {
        return parseClaims(token).get("role", String.class);
    }

    public boolean isValid(String token) {
        try {
            parseClaims(token);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean isAdmin(String token) {
        try {
            Claims claims = parseClaims(token);
            return "ADMIN".equals(claims.get("role", String.class));
        } catch (Exception e) {
            return false;
        }
    }

    private Claims parseClaims(String token) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}