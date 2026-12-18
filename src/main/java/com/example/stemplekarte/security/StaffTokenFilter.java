package com.example.stemplekarte.security;

import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.StaffTokenRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

public class StaffTokenFilter extends OncePerRequestFilter {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(StaffTokenFilter.class);
    /** "Zuletzt benutzt" hoechstens so oft schreiben - ein Scan pro Minute soll keinen Schreibzugriff pro Scan kosten. */
    static final Duration BENUTZT_ABSTAND = Duration.ofMinutes(10);

    private final StaffTokenRepository repo;

    public StaffTokenFilter(StaffTokenRepository repo) {
        this.repo = repo;
    }

    /**
     * "Zuletzt benutzt" fuer die Team-Uebersicht. Bei POST (stempeln,
     * buchen) und bei jedem erlaubten Abruf des Scan-Displays, gedrosselt
     * (BENUTZT_ABSTAND, verglichen mit dem frisch geladenen Wert: ein Display,
     * das jede Minute den Code holt, schreibt hoechstens alle 10 Minuten),
     * und nie so, dass ein Datenbankfehler den Scan aufhaelt - deshalb alles im catch.
     */
    private void merkeBenutzt(StaffToken staff) {
        try {
            Instant jetzt = Instant.now();
            Instant zuletzt = staff.getLastUsedAt();
            if (zuletzt == null || zuletzt.isBefore(jetzt.minus(BENUTZT_ABSTAND))) {
                repo.benutzt(staff.getToken(), jetzt);
            }
        } catch (Exception e) {
            log.debug("[TEAM] zuletzt benutzt nicht gespeichert: {}", e.getMessage());
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req,
                                    HttpServletResponse resp,
                                    FilterChain chain) throws ServletException, IOException {
        String header = req.getHeader("X-Staff-Token");

        if (header != null && !header.isBlank()) {
            // MIT Laden laden: gleich danach ist die Sitzung zu, und was
            // hier in den SecurityContext geht, wird spaeter ohne
            // Transaktion gelesen (Standort-Pflicht, Geo-Pruefung).
            repo.findWithShopByToken(header.trim()).ifPresent(staff -> {
                // Scan-Display: ausserhalb der Erlaubnisliste NICHT anmelden.
                // Die Anfrage laeuft ohne Anmeldung weiter, und jeder
                // Controller lehnt sie ab wie eine ohne Token.
                boolean anzeige = staff.istAnzeige();
                if (anzeige && !anzeigeDarf(req)) {
                    log.warn("[ANZEIGE] gesperrt: {} {}", req.getMethod(), req.getRequestURI());
                    return;
                }
                var auth = new UsernamePasswordAuthenticationToken(
                        new StaffPrincipal(staff),
                        null,
                        List.of(new SimpleGrantedAuthority(anzeige ? "ROLE_ANZEIGE" : "ROLE_STAFF"))
                );
                SecurityContextHolder.getContext().setAuthentication(auth);
                // Das Scan-Display macht nur GETs (Code holen jede Minute).
                // Nur bei POST zu merken hiess: ein gestohlener Display-Zugang,
                // von zu Hause benutzt, tauchte in der Team-Uebersicht nie auf.
                // Hier ist die Anfrage schon durch die Erlaubnisliste.
                if (anzeige || "POST".equalsIgnoreCase(req.getMethod())) merkeBenutzt(staff);
            });
        }

        chain.doFilter(req, resp);
    }

    /**
     * Erlaubnisliste fuer das offen stehende Scan-Display (Rolle ANZEIGE).
     * Bewusst die ROHE URI, exakt verglichen: alles Ungewoehnliche (kodiert,
     * Schraegstrich am Ende, ;Parameter, ..) faellt durch und bleibt gesperrt.
     */
    static boolean anzeigeDarf(HttpServletRequest req) {
        if (!"GET".equalsIgnoreCase(req.getMethod())) return false;
        String uri = req.getRequestURI();
        if (uri == null) return false;
        String ctx = req.getContextPath();
        String p = ctx != null && !ctx.isEmpty() && uri.startsWith(ctx) ? uri.substring(ctx.length()) : uri;
        return p.equals("/api/anzeige/code") || p.equals("/api/anzeige/karten")
                || p.equals("/api/anzeige/stempel") || p.equals("/api/scan/einstellungen");
    }

    public record StaffPrincipal(StaffToken staff) {}
}