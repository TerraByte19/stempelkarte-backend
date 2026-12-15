package com.example.stemplekarte.model;

/**
 * Zustand eines Gutscheins. Wechsel nur im GutscheinService, immer unter
 * Zeilensperre:
 *
 * <pre>
 * OFFEN --fuer mich--> EINGELOEST
 * OFFEN --verschenken--> VERSCHENKT --einloesen--> EINGELOEST
 * VERSCHENKT --sperren--> GESPERRT --neuer Link--> VERSCHENKT
 * OFFEN, VERSCHENKT, GESPERRT --neu ausstellen--> OFFEN
 * </pre>
 *
 * Alles ausser EINGELOEST ist noch nicht abgeholtes Geld und zaehlt zum
 * offenen Guthaben des Ladens - auch GESPERRT: da ist nur der Link tot.
 */
public enum GutscheinStatus {
    OFFEN,
    VERSCHENKT,
    EINGELOEST,
    GESPERRT
}
