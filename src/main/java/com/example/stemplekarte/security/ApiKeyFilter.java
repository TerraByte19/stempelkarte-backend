package com.example.stemplekarte.security;

import com.example.stemplekarte.model.ApiKey;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ApiKeyRepository;
import com.example.stemplekarte.service.ApiKeyService;
import com.example.stemplekarte.service.TarifPruefung;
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

/**
 * Externe API: Header X-Api-Key. Der Schluessel wird gehasht nachgeschlagen,
 * der Laden muss aktiv und vom Admin fuer die API freigeschaltet sein.
 * Ergebnis: ROLE_API mit ApiPrincipal(shop, label).
 *
 * Gesperrter Laden (TarifPruefung.testVorbei, dieselbe Pruefung wie am
 * Scanner): schreibende Aufrufe mit Schluessel bekommen 402 mit JSON, lesende
 * gehen weiter - wie in der App, wo Dashboard und Kundenliste offen bleiben.
 * Frueher lief die Sperre hier vorbei: Kassen stempelten und buchten weiter.
 */
public class ApiKeyFilter extends OncePerRequestFilter {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ApiKeyFilter.class);
    public static final String HEADER = "X-Api-Key";
    static final Duration BENUTZT_ABSTAND = Duration.ofMinutes(10);

    private final ApiKeyRepository repo;

    public ApiKeyFilter(ApiKeyRepository repo) {
        this.repo = repo;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse resp, FilterChain chain)
            throws ServletException, IOException {
        String header = req.getHeader(HEADER);
        ApiKey key = header == null || header.isBlank() ? null
                : repo.findAktivByHash(ApiKeyService.hash(header.trim())).orElse(null);
        Shop shop = key != null ? key.getShop() : null;
        if (shop != null && shop.isActive() && shop.isApiAktiv()) {
            // Bewusst OHNE Pfadbedingung: die rohe URI (getRequestURI) ist
            // weder dekodiert noch normalisiert - /api/%761/stamps oder
            // /api//v1/stamps landen trotzdem im Controller. Ein API-Schluessel
            // schreibt ohnehin nur unter /api/v1, also gilt die Sperre fuer
            // jede schreibende Anfrage mit Schluessel. Zweite Schicht:
            // ApiV1Controller prueft selbst noch einmal.
            if (schreibend(req) && TarifPruefung.testVorbei(shop, Instant.now())) {
                // Gleich hier antworten: ohne Anmeldung wuerde der Einstiegspunkt
                // daraus ein 401 machen, und die Kasse hielte den Schluessel fuer falsch.
                log.warn("[API] GESPERRT laden={} grund={} {} {}", shop.getId(),
                        TarifPruefung.sperrGrund(shop), req.getMethod(), req.getRequestURI());
                sperrAntwort(resp, shop);
                return;
            }
            var auth = new UsernamePasswordAuthenticationToken(
                    new ApiPrincipal(shop, key.getLabel()), null,
                    List.of(new SimpleGrantedAuthority("ROLE_API")));
            SecurityContextHolder.getContext().setAuthentication(auth);
            merkeBenutzt(key);
        }
        chain.doFilter(req, resp);
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * 402 Payment Required statt 403: der Schluessel stimmt, es fehlt nur die
     * Zahlung - 403 liest eine Kasse als "keine Rechte" und tauscht womoeglich
     * den Schluessel. Genau dieselbe Antwort wie TestVorbei in der App und im
     * ApiV1Controller (GlobalExceptionHandler): code TEST_VORBEI, Text passend
     * zum Grund (Testphase vorbei oder Zahlung offen).
     */
    static void sperrAntwort(HttpServletResponse resp, Shop shop) throws IOException {
        resp.setStatus(HttpServletResponse.SC_PAYMENT_REQUIRED);
        resp.setContentType("application/json");
        resp.setCharacterEncoding("UTF-8");
        resp.getWriter().write(JSON.writeValueAsString(java.util.Map.of(
                "error", TarifPruefung.sperrText(shop),
                "code", "TEST_VORBEI")));
    }

    /** Lesen (GET, HEAD, OPTIONS) bleibt bei gesperrtem Laden erlaubt, alles andere schreibt. */
    static boolean schreibend(HttpServletRequest req) {
        String m = req.getMethod();
        return !("GET".equalsIgnoreCase(m) || "HEAD".equalsIgnoreCase(m) || "OPTIONS".equalsIgnoreCase(m));
    }

    /** Gedrosselt und nie blockierend - ein Datenbankfehler haelt keine Anfrage auf. */
    private void merkeBenutzt(ApiKey key) {
        try {
            Instant jetzt = Instant.now();
            Instant zuletzt = key.getLastUsedAt();
            if (zuletzt == null || zuletzt.isBefore(jetzt.minus(BENUTZT_ABSTAND))) {
                key.benutzt(jetzt);
                repo.save(key);
            }
        } catch (Exception e) {
            log.debug("[API] zuletzt benutzt nicht gespeichert: {}", e.getMessage());
        }
    }

    public record ApiPrincipal(Shop shop, String label) {}
}
