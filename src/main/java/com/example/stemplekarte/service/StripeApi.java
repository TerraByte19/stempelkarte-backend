package com.example.stemplekarte.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

/**
 * Der schmale Zugang zu Stripe: Formular hin, JSON zurueck. Bewusst ohne das
 * Stripe-SDK - so bleibt die API-Version in unserer Hand (StripeHttpApi) und
 * die Tests kommen mit einer Attrappe aus.
 */
public interface StripeApi {

    /** false = kein Schluessel gesetzt, die Zahlung ist aus. */
    boolean bereit();

    /** true = Schluessel fuer echtes Geld, false = Testschluessel (Sandbox). */
    boolean live();

    /** @throws StripeFehler wenn Stripe mit einem Fehler antwortet */
    JsonNode get(String pfad);

    /** Die Reihenfolge der Felder bleibt erhalten (LinkedHashMap uebergeben). */
    JsonNode post(String pfad, Map<String, String> felder);

    /**
     * POST mit Idempotency-Key: Stripe fuehrt denselben Schluessel nur
     * einmal aus und liefert beim zweiten Mal dasselbe Ergebnis (24 Stunden
     * lang). Fuer Aufrufe, die bei einer Wiederholung nichts doppelt anlegen
     * duerfen (Gebuehren). Ohne eigene Umsetzung: einfaches POST.
     */
    default JsonNode post(String pfad, Map<String, String> felder, String idempotenz) {
        return post(pfad, felder);
    }

    JsonNode delete(String pfad);
}
