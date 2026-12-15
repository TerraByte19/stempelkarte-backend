package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.service.GuthabenRegeln;
import com.example.stemplekarte.service.GuthabenService;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;

/**
 * Was Apple und Google Wallet ueber eine Guthabenkarte wissen muessen: den
 * Stand, frisch aus dem Konto, und seit wann er gilt.
 *
 * Seit wann: CustomerCard.updatedAt allein reicht hier nicht. Der Stand liegt
 * im GuthabenKonto, und ein Nachtjob, der eine frueher geladene Kundenkarte
 * speichert, schreibt den alten updatedAt zurueck (CustomerCard hat kein
 * @Version). Bei "passesUpdatedSince" hiesse die Antwort dann "nichts Neues"
 * und das iPhone zeigte bis zur naechsten Buchung falsches Geld. Deshalb
 * zaehlt die letzte Buchung mit - und der Ablauf: an dem Tag aendert sich der
 * Pass, ohne dass jemand bucht.
 */
@Component
public class GuthabenWallet {

    /** Stand der Testkarte aus dem Karten-Editor. */
    static final long BEISPIEL_CENTS = 2_500;

    /** nachricht ist privat: nur auf die Karte des Inhabers, nie ins Log - deshalb fehlt sie in toString. */
    public record Stand(long cents, LocalDate gueltigBis, boolean abgelaufen,
                        String nachricht, String nachrichtVon, Instant geaendertAm) {
        public Stand {
            nachricht = leerZuNull(nachricht);
            nachrichtVon = leerZuNull(nachrichtVon);
        }

        private static String leerZuNull(String s) { return s == null || s.isBlank() ? null : s; }

        String datum() { return GuthabenRegeln.DATUM.format(gueltigBis); }

        @Override
        public String toString() {
            return "Stand[cents=" + cents + ", gueltigBis=" + gueltigBis + ", geaendertAm=" + geaendertAm + "]";
        }
    }

    private final GuthabenService guthaben;

    public GuthabenWallet(GuthabenService guthaben) {
        this.guthaben = guthaben;
    }

    /**
     * Ohne Konto eine Ausnahme statt "0,00 €": dann behaelt das Handy den
     * letzten Stand, statt dem Kunden sein Geld wegzuzeigen.
     */
    public Stand stand(CustomerCard cc) {
        GuthabenService.KartenAnsicht a = guthaben.ansicht(cc.getId(), 1)
                .orElseThrow(() -> new IllegalStateException("Kein Guthabenkonto zu Karte " + cc.getId()));
        return new Stand(a.standCents(), a.gueltigBis(), a.abgelaufen(), a.nachricht(), a.nachrichtVon(),
                geaendertAm(cc, a));
    }

    /** Wann sich der Pass zuletzt geaendert hat. Fehlt das Konto, gilt die Kundenkarte. */
    public Instant geaendertAm(CustomerCard cc) {
        return guthaben.ansicht(cc.getId(), 1).map(a -> geaendertAm(cc, a)).orElse(cc.getUpdatedAt());
    }

    private static Instant geaendertAm(CustomerCard cc, GuthabenService.KartenAnsicht a) {
        Instant t = cc.getUpdatedAt() != null ? cc.getUpdatedAt() : Instant.EPOCH;
        if (!a.buchungen().isEmpty()) t = spaeter(t, a.buchungen().get(0).createdAt());
        if (a.abgelaufen()) {
            t = spaeter(t, a.gueltigBis().plusDays(1).atStartOfDay(GuthabenRegeln.ZONE).toInstant());
        }
        return t;
    }

    private static Instant spaeter(Instant a, Instant b) { return b.isAfter(a) ? b : a; }

    /**
     * Testkarte aus dem Karten-Editor oder Kundenkarte. wallet ist nur in
     * Tests null, die ohne Datenbank laufen - fuer die Testkarte reicht das.
     */
    static Stand von(CustomerCard cc, GuthabenWallet wallet) {
        if (cc.istVorschau()) {
            return new Stand(BEISPIEL_CENTS, GuthabenRegeln.gueltigBis(Instant.now()), false, null, null,
                    cc.getUpdatedAt());
        }
        if (wallet == null) throw new IllegalStateException("Guthaben nicht verfuegbar");
        return wallet.stand(cc);
    }
}
