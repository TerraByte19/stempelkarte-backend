package com.example.stemplekarte.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Zugang der Abo-Automatik: Header X-Admin-Api-Key, Wert aus der
 * Umgebungsvariable ADMIN_API_KEY.
 *
 * <p>Gilt NUR fuer zwei Endpunkte (Abo verlaengern, Abo-Liste lesen) und gibt
 * dort die Rolle ABO - nicht ADMIN. Der Rest des Admin-Bereichs bleibt dem
 * Admin-Login vorbehalten, das Admin-Passwort braucht die Automatik nicht.
 *
 * <p>Ohne gesetzte Variable (oder kuerzer als 32 Zeichen) ist der Zugang aus.
 * Der Schluessel selbst wird nie geloggt.
 */
public class AdminApiKeyFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AdminApiKeyFilter.class);

    public static final String HEADER = "X-Admin-Api-Key";
    public static final String ROLLE = "ROLE_ABO";
    public static final int MIN_LAENGE = 32;

    private static final Pattern EXTEND = Pattern.compile("^/api/admin/shops/[^/]+/extend$");
    private static final String LISTE = "/api/admin/shops/subscriptions";

    /** SHA-256 des erwarteten Schluessels. Null = Zugang aus. */
    private final byte[] erwartet;

    public AdminApiKeyFilter(String schluessel) {
        String s = schluessel == null ? "" : schluessel.trim();
        if (s.isEmpty()) {
            this.erwartet = null;
        } else if (s.length() < MIN_LAENGE) {
            this.erwartet = null;
            log.warn("[ABO] ADMIN_API_KEY ist kürzer als {} Zeichen und wird ignoriert - Zugang der Automatik ist aus",
                    MIN_LAENGE);
        } else {
            this.erwartet = sha256(s);
        }
    }

    /** Kam die Anfrage mit dem API-Schluessel (und nicht ueber das Admin-Login)? */
    public static boolean istAutomatik(Authentication auth) {
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> ROLLE.equals(a.getAuthority()));
    }

    static boolean betrifft(HttpServletRequest req) {
        String pfad = req.getRequestURI();
        if (pfad == null) return false;
        String ctx = req.getContextPath();
        if (ctx != null && !ctx.isEmpty() && pfad.startsWith(ctx)) pfad = pfad.substring(ctx.length());
        if ("GET".equals(req.getMethod())) return LISTE.equals(pfad);
        if ("POST".equals(req.getMethod())) return EXTEND.matcher(pfad).matches();
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse resp, FilterChain chain)
            throws ServletException, IOException {
        if (!betrifft(req)) {
            chain.doFilter(req, resp);
            return;
        }
        // Schon angemeldet (Admin-Panel mit Admin-Login, geprueft vom
        // JwtAuthFilter davor): durchlassen, die Rolle prueft die SecurityConfig.
        Authentication schon = SecurityContextHolder.getContext().getAuthentication();
        if (schon != null && schon.isAuthenticated()
                && !(schon instanceof org.springframework.security.authentication.AnonymousAuthenticationToken)) {
            chain.doFilter(req, resp);
            return;
        }

        String gegeben = req.getHeader(HEADER);
        if (stimmt(gegeben)) {
            var auth = new UsernamePasswordAuthenticationToken(
                    "abo-automatik", null, List.of(new SimpleGrantedAuthority(ROLLE)));
            SecurityContextHolder.getContext().setAuthentication(auth);
            chain.doFilter(req, resp);
            return;
        }

        boolean fehlt = gegeben == null || gegeben.isBlank();
        log.warn("[ABO] Zugriff abgelehnt: API-Schlüssel {} - {} {} ip={}",
                fehlt ? "fehlt" : "falsch", req.getMethod(), sauber(req.getRequestURI()), ip(req));
        resp.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        resp.setContentType("application/json");
        resp.setCharacterEncoding("UTF-8");
        resp.getWriter().write("{\"error\":\"API-Schlüssel fehlt oder ist falsch\"}");
    }

    /** Vergleich in gleichbleibender Zeit, ueber die Hashes: auch die Laenge verraet nichts. */
    private boolean stimmt(String gegeben) {
        if (erwartet == null || gegeben == null || gegeben.isBlank()) return false;
        return MessageDigest.isEqual(erwartet, sha256(gegeben.trim()));
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String ip(HttpServletRequest req) {
        String xff = req.getHeader("X-Forwarded-For");
        String ip = (xff != null && !xff.isBlank()) ? xff.split(",")[0].trim() : req.getRemoteAddr();
        return sauber(ip);
    }

    /** Fuers Log: keine Zeilenumbrueche, nicht endlos lang. */
    private static String sauber(String s) {
        if (s == null) return "";
        String t = s.replaceAll("[\\p{Cntrl}]", "");
        return t.length() <= 120 ? t : t.substring(0, 120);
    }
}
