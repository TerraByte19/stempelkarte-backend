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
 * OFFEN --stornieren--> STORNIERT
 * </pre>
 *
 * Alles ausser EINGELOEST und STORNIERT ist noch nicht abgeholtes Geld und
 * zaehlt zum offenen Guthaben des Ladens - auch GESPERRT: da ist nur der Link
 * tot. STORNIERT ist das Ende: der Laden hat sich vertippt oder das Geld
 * zurueckgegeben.
 */
public enum GutscheinStatus {
    OFFEN,
    VERSCHENKT,
    EINGELOEST,
    GESPERRT,
    STORNIERT
}
