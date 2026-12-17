package com.example.stemplekarte.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Die eine Pruefung fuer den Support-Zugang des Betreibers: Methoden mit
 * {@link NichtImSupport} antworten ihm mit 409. Bewusst 409 und nicht 403:
 * auf 403 meldet das Frontend ab, der Text waere nie zu sehen. Laeuft vor
 * dem Lesen der Anfrage, also steht fuer den Support auch bei falschen
 * Eingaben immer derselbe Grund da.
 */
@Configuration
public class SupportSperre implements HandlerInterceptor, WebMvcConfigurer {

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod weg) {
            NichtImSupport zu = weg.getMethodAnnotation(NichtImSupport.class);
            if (zu != null && istSupport(SecurityContextHolder.getContext().getAuthentication())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, zu.value());
            }
        }
        return true;
    }

    /** Fuer Antworten, die im Support-Zugang Felder weglassen. */
    public static boolean istSupport(Authentication auth) {
        return auth != null && auth.getPrincipal() instanceof JwtAuthFilter.ShopPrincipal p && p.support();
    }
}
