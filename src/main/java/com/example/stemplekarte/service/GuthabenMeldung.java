package com.example.stemplekarte.service;

import com.example.stemplekarte.model.GuthabenArt;

/**
 * Wer nach einer Guthaben-Buchung Bescheid bekommt: Kartenseite und
 * Wallet-Paesse (WalletNotifier). Wird erst NACH dem Commit gerufen - holt
 * das Handy den Pass vorher ab, bekaeme es den alten Stand.
 *
 * Als Schnittstelle, damit der Geldkern das Wallet nicht kennt und Tests
 * mitschreiben koennen, was gemeldet wurde. Eine Ausnahme hier bricht nie
 * eine Buchung ab (GuthabenTx faengt sie).
 */
public interface GuthabenMeldung {

    /** art = STORNO: deltaCents hat das umgekehrte Vorzeichen der zurueckgenommenen Buchung. */
    record Aenderung(String customerCardId, GuthabenArt art, long deltaCents, long standCents) {}

    void nachGuthabenAenderung(Aenderung a);
}
