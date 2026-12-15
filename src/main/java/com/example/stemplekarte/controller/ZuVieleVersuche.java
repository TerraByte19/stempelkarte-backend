package com.example.stemplekarte.controller;

import com.example.stemplekarte.security.LoginAttemptService;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 429 am Login mit der Wartezeit: als Retry-After und im JSON als
 * wartenSekunden. Beides, weil der Browser Retry-After von einer anderen
 * Domain nicht lesen darf (CORS).
 */
public class ZuVieleVersuche extends ResponseStatusException {

    private final long wartenSekunden;

    public ZuVieleVersuche(long wartenSekunden) {
        super(HttpStatus.TOO_MANY_REQUESTS, "Zu viele fehlgeschlagene Login-Versuche. Bitte in "
                + LoginAttemptService.dauerText(wartenSekunden) + " erneut versuchen.");
        this.wartenSekunden = wartenSekunden;
    }

    public long getWartenSekunden() { return wartenSekunden; }
}
