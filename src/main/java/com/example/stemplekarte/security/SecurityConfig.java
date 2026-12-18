package com.example.stemplekarte.security;

import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

@Configuration
public class SecurityConfig {

    private final JwtService jwtService;
    private final ShopRepository shopRepo;
    private final StaffTokenRepository staffTokenRepo;
    private final com.example.stemplekarte.repository.ApiKeyRepository apiKeyRepo;
    private final com.example.stemplekarte.repository.FilialZugangRepository filialZugangRepo;
    private final com.example.stemplekarte.repository.ShopOrtRepository shopOrtRepo;

    // Komma-getrennte Liste von erlaubten Frontend-URLs
    // z.B. FRONTEND_URL=https://stempelkarte-frontend.onrender.com
    @Value("${FRONTEND_URL:https://stempelkarte-frontend.vercel.app}")
    private String frontendUrl;

    // Vorschau-Builds bei Vercel: Komma-Liste von Mustern (CORS_VORSCHAU), z. B.
    // https://stempelkarte-frontend-*-meinteam.vercel.app. Leer = keine.
    @Value("${stempelkarte.cors.vorschau:}")
    private String corsVorschau;

    // Schluessel der Abo-Automatik (Render: ADMIN_API_KEY). Leer = Zugang aus.
    @Value("${stempelkarte.admin-api-key:}")
    private String adminApiKey;

    public SecurityConfig(JwtService jwtService, ShopRepository shopRepo,
                          StaffTokenRepository staffTokenRepo,
                          com.example.stemplekarte.repository.ApiKeyRepository apiKeyRepo,
                          com.example.stemplekarte.repository.FilialZugangRepository filialZugangRepo,
                          com.example.stemplekarte.repository.ShopOrtRepository shopOrtRepo) {
        this.filialZugangRepo = filialZugangRepo;
        this.shopOrtRepo = shopOrtRepo;
        this.jwtService = jwtService;
        this.shopRepo = shopRepo;
        this.staffTokenRepo = staffTokenRepo;
        this.apiKeyRepo = apiKeyRepo;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();

        // Feste, bekannte Origins (Komma-getrennte ENV-Variable + lokale Dev-URLs)
        config.setAllowedOrigins(List.of(
                frontendUrl,
                "http://localhost:5173",
                "http://localhost:5174",
                "http://192.168.178.163:5173",
                "http://192.168.178.163:5174",
                // Laden-App (Capacitor): die Seiten liegen im App-Paket.
                // iOS meldet sich als capacitor://localhost, Android als
                // https://localhost. Anmeldung laeuft ueber den Token im
                // Kopf, nicht ueber Cookies - mehr braucht es nicht.
                "capacitor://localhost",
                "https://localhost",
                // Produktions-Adresse des Frontends bei Vercel (gehoert uns)
                "https://stempelkarte-frontend.vercel.app"
        ));

        // Muster: alle Subdomains von stampit-app.de (www., app., karte. ...).
        // Frueher stand hier auch "https://*.vercel.app" - mit Credentials.
        // Jeder kann sich ein Projekt auf vercel.app anlegen und haette damit
        // aus dem Browser eines angemeldeten Ladens heraus unsere API rufen
        // duerfen (Live-Pruefung 12.12.). Vorschau-Builds nur noch ueber
        // CORS_VORSCHAU, am besten mit dem Team-Namen am Ende des Musters.
        config.setAllowedOriginPatterns(erlaubteMuster(corsVorschau));

        config.addAllowedHeader("*");
        config.addAllowedMethod("*");
        config.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    /** Feste Muster plus die aus CORS_VORSCHAU; leere Eintraege fallen weg. */
    static List<String> erlaubteMuster(String vorschau) {
        List<String> muster = new java.util.ArrayList<>(List.of(
                "https://*.stampit-app.de",
                "https://stampit-app.de"));
        if (vorschau != null) {
            for (String m : vorschau.split(",")) {
                if (!m.isBlank()) muster.add(m.strip());
            }
        }
        return muster;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health").permitAll()
                        // robots.txt (static/): "alles verbieten". Vorher 403 - Suchmaschinen
                        // werten das nicht als Verbot, Kundenseiten duerfen nie in den Index.
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/robots.txt").permitAll()
                        .requestMatchers("/api/auth/login", "/api/auth/register").permitAll()
                        .requestMatchers("/api/shop/card-logos/**").permitAll()
                        .requestMatchers("/api/shop/card-heroes/**").permitAll()
                        .requestMatchers("/api/customer", "/api/customer/**").permitAll()
                        .requestMatchers("/api/scan", "/api/scan/**").permitAll()
                        // Die Punkte-Endpunkte gehoeren zum selben Geraet wie
                        // der Scan: es gilt der X-Staff-Token, und geprueft
                        // wird er im PointsController selbst - genau wie bei
                        // /api/scan. Fehlt diese Zeile, faellt jede Anfrage
                        // durch bis anyRequest().denyAll() und kommt als 403
                        // zurueck, obwohl der Token stimmt.
                        .requestMatchers("/api/points", "/api/points/**").permitAll()
                        // Guthabenkarte am Scanner: wie /api/points, der
                        // X-Staff-Token wird im GuthabenController geprueft.
                        .requestMatchers("/api/guthaben", "/api/guthaben/**").permitAll()
                        .requestMatchers("/api/shop/logos/**").permitAll()
                        .requestMatchers("/api/shop/heroes/**").permitAll()
                        .requestMatchers("/api/shop/stamp-icons/**").permitAll()
                        .requestMatchers("/wallet/**").permitAll()
                        .requestMatchers("/karte/**", "/karte-neu/**", "/logos/**").permitAll()
                        // Kurze Kundenadresse karte.../CARD-XXXXXXXX (config.KundenLink)
                        .requestMatchers("/CARD-*").permitAll()
                        // Bewertungsseite fuer Kunden (Rueckmeldung an den Laden)
                        .requestMatchers("/bewertung/**").permitAll()
                        // NFC-Karte am Tresen: der Kunde weist sich mit seinem
                        // signierten Cookie aus, nicht mit einem Login.
                        .requestMatchers("/t/**").permitAll()
                        // Selbst-Scan: wechselnder QR-Code vom Scan-Display.
                        // Der Kunde weist sich wie bei /t/ mit dem Cookie aus.
                        // /S/ = kurzer Code in Grossbuchstaben-Adresse (KundenLink.selbstScanKurz).
                        .requestMatchers("/s/**", "/S/**").permitAll()
                        // Scan-Display selbst (Rolle ANZEIGE, StaffTokenFilter).
                        .requestMatchers("/api/anzeige/**").hasRole("ANZEIGE")
                        // Gutschein abholen, verschenken, verwalten, einloesen:
                        // der Kunde weist sich mit dem Schluessel im Link aus.
                        .requestMatchers("/g/**", "/geschenk/**").permitAll()
                        .requestMatchers("/mail/**").permitAll()
                        // Kontaktformular der Landing-Page
                        .requestMatchers("/api/public/**").permitAll()
                        // Meldungen von Stripe: ohne Login, dafuer mit Signatur
                        // (ZahlungService.ereignis prueft sie).
                        .requestMatchers(org.springframework.http.HttpMethod.POST,
                                "/api/stripe/webhook").permitAll()
                        // Rueckmeldung von Google Wallet (Speichern/Loeschen einer
                        // Karte): ohne Login, dafuer von Google signiert
                        // (wallet.GoogleRueckmeldung prueft sie).
                        .requestMatchers(org.springframework.http.HttpMethod.POST,
                                com.example.stemplekarte.wallet.GoogleRueckmeldung.PFAD).permitAll()
                        .requestMatchers("/api/admin/login").permitAll()
                        // Abo: die einzigen Admin-Endpunkte, die auch der
                        // API-Schluessel der Automatik oeffnet (AdminApiKeyFilter,
                        // Rolle ABO). Muss VOR der allgemeinen Admin-Regel stehen.
                        .requestMatchers(org.springframework.http.HttpMethod.POST,
                                "/api/admin/shops/*/extend").hasAnyRole("ADMIN", "ABO")
                        .requestMatchers(org.springframework.http.HttpMethod.GET,
                                "/api/admin/shops/subscriptions").hasAnyRole("ADMIN", "ABO")
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        // Unterkonten der Filialen (Tarif Kette). Eigener Bereich:
                        // unter /api/shop/** bleibt ALLES beim Inhaber.
                        .requestMatchers("/api/filiale/**").hasRole("FILIALE")
                        .requestMatchers("/api/shop/**").hasRole("SHOP")
                        // Externe API fuer Kassen, CRM, Zapier: X-Api-Key (ApiKeyFilter).
                        .requestMatchers("/api/v1/**").hasRole("API")
                        .requestMatchers(
                                "/swagger-ui.html", "/swagger-ui/**",
                                "/v3/api-docs", "/v3/api-docs/**"
                        ).permitAll()
                        .anyRequest().denyAll()
                )
                // Ohne Anmeldung: /api/v1/** bekommt 401 mit JSON, alles andere
                // bleibt beim bisherigen 403. Bewusst als ein Einstiegspunkt mit
                // Weiche und NICHT per defaultAuthenticationEntryPointFor: mit nur
                // einer solchen Zuordnung nimmt Spring sie fuer ALLE Pfade.
                // Angemeldet, aber ohne Rolle API (z.B. Laden-Login) bleibt 403.
                .exceptionHandling(e -> e.authenticationEntryPoint(einstiegspunkt()))
                .headers(h -> h.frameOptions(f -> f.disable()))
                .addFilterBefore(new JwtAuthFilter(jwtService, shopRepo, filialZugangRepo, shopOrtRepo),
                        UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(new StaffTokenFilter(staffTokenRepo),
                        JwtAuthFilter.class)
                .addFilterBefore(new ApiKeyFilter(apiKeyRepo),
                        StaffTokenFilter.class)
                // Nach dem JwtAuthFilter: ein gueltiges Admin-Login geht vor.
                .addFilterAfter(new AdminApiKeyFilter(adminApiKey),
                        JwtAuthFilter.class);

        return http.build();
    }

    /**
     * Antwort, wenn eine Anfrage ohne (gueltige) Anmeldung abgewiesen wird.
     * Externe API: 401 im selben Format wie GlobalExceptionHandler, damit
     * Kassen und Zapier "Schluessel fehlt/falsch" von "keine Rechte"
     * unterscheiden koennen. Sonst unveraendert Springs 403 - darauf baut
     * das Frontend (api.js meldet bei 403 ab) und z.B. KurzLinkZugangTest.
     */
    static org.springframework.security.web.AuthenticationEntryPoint einstiegspunkt() {
        var standard = new org.springframework.security.web.authentication.Http403ForbiddenEntryPoint();
        return (request, response, ex) -> {
            if (!istExterneApi(request)) {
                standard.commence(request, response, ex);
                return;
            }
            response.setStatus(jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED);
            response.setHeader("WWW-Authenticate", "ApiKey header=\"" + ApiKeyFilter.HEADER + "\"");
            response.setContentType("application/json");
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write("{\"error\":\"Kein gültiger API-Schlüssel\"}");
        };
    }

    /**
     * Liest die ROHE URI (nicht dekodiert, nicht normalisiert): /api/%761/...
     * faellt hier durch. Deshalb nur fuer die Wahl der Antwort (401-JSON
     * oder 403) bei einer ohnehin abgewiesenen Anfrage verwenden, NIE fuer
     * eine Freigabe oder Sperre - die entscheiden die requestMatchers oben.
     */
    static boolean istExterneApi(jakarta.servlet.http.HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null) return false;
        String ctx = request.getContextPath();
        String pfad = ctx != null && !ctx.isEmpty() && uri.startsWith(ctx) ? uri.substring(ctx.length()) : uri;
        return pfad.equals("/api/v1") || pfad.startsWith("/api/v1/");
    }
}