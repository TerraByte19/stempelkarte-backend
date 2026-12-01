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
                "https://localhost"
        ));

        // Pattern-basierte Origins: deckt automatisch alle Subdomains von
        // stampit-app.de (z.B. www., app., zukünftige Subdomains) sowie
        // alle Vercel-Deployments (Produktion + Preview-Builds) ab,
        // ohne dass bei neuen Domains/Deployments der Code geändert werden muss.
        config.setAllowedOriginPatterns(List.of(
                "https://*.stampit-app.de",
                "https://stampit-app.de",
                "https://*.vercel.app"
        ));

        config.addAllowedHeader("*");
        config.addAllowedMethod("*");
        config.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health").permitAll()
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
                        .requestMatchers("/mail/**").permitAll()
                        // Kontaktformular der Landing-Page
                        .requestMatchers("/api/public/**").permitAll()
                        // Meldungen von Stripe: ohne Login, dafuer mit Signatur
                        // (ZahlungService.ereignis prueft sie).
                        .requestMatchers(org.springframework.http.HttpMethod.POST,
                                "/api/stripe/webhook").permitAll()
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
}