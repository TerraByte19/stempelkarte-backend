package com.example.stemplekarte.service;

/**
 * Monatspreis im einen Tarif (netto, in Cent). Reine Rechnung, keine
 * Datenbank. Reihenfolge: fester Preis des Admins, dann Kette und ab
 * 3 Filialen "auf Anfrage", dann Filialen, sonst der eine Preis fuer alle.
 *
 * Der Preis haengt nicht an der Zahl der Kundenkarten (User 2026-12-01:
 * 49 Euro fuer alle, keine Stufen).
 *
 * weitereFilialen = Shop.getMaxOrte(): was der Admin freigeschaltet hat,
 * nicht was der Laden angelegt hat.
 */
public final class Preis {

    private Preis() {}

    public static final int GRUND_CENT = 4900;
    public static final int FILIALE_CENT = 2900;
    /** Ab so vielen Filialen (Hauptstandort mitgezaehlt) gibt es keinen Listenpreis. */
    public static final int ANFRAGE_AB_FILIALEN = 3;

    public enum Art { FEST, ANFRAGE, FILIALEN, NORMAL }

    /** cent ist nur bei ANFRAGE null. */
    public record Ergebnis(Art art, Integer cent) {}

    public static Ergebnis monatsPreis(Integer festerPreisCent, boolean kette, int weitereFilialen) {
        if (festerPreisCent != null) return new Ergebnis(Art.FEST, festerPreisCent);
        int weitere = Math.max(0, weitereFilialen);
        if (kette || weitere + 1 >= ANFRAGE_AB_FILIALEN) return new Ergebnis(Art.ANFRAGE, null);
        if (weitere > 0) return new Ergebnis(Art.FILIALEN, GRUND_CENT + weitere * FILIALE_CENT);
        return new Ergebnis(Art.NORMAL, GRUND_CENT);
    }

    public static Ergebnis fuer(com.example.stemplekarte.model.Shop shop) {
        return monatsPreis(shop.getFesterPreisCent(),
                shop.getTarif() == com.example.stemplekarte.model.Tarif.KETTE,
                shop.getMaxOrte());
    }

    /** "49 €" oder "39,50 €" fuer Mails. */
    public static String euro(int cent) {
        if (cent % 100 == 0) return (cent / 100) + " €";
        return (cent / 100) + "," + String.format(java.util.Locale.ROOT, "%02d", cent % 100) + " €";
    }

    // ── Zahlweise ───────────────────────────────────────────────────────

    /**
     * Wie lange im Voraus bezahlt wird. Jaehrlich zahlt der Laden 11 von 12
     * Monaten, bei 2 Jahren 21 von 24. Der Monatsbetrag wird auf ganze Euro
     * abgerundet: 49 EUR werden 44 EUR und 42 EUR, die Filiale mit 29 EUR
     * kostet 26 EUR und 25 EUR. Dieselbe Regel steht auf der Preisseite
     * (Pricing.jsx).
     */
    public enum Zahlweise {
        MONAT(1, 1), JAHR(12, 11), ZWEI_JAHRE(24, 21);

        private final int monate;
        private final int bezahlt;

        Zahlweise(int monate, int bezahlt) {
            this.monate = monate;
            this.bezahlt = bezahlt;
        }

        public int monate() { return monate; }

        /** Null bei unbekanntem oder leerem Text. */
        public static Zahlweise von(String text) {
            if (text == null) return null;
            try {
                return valueOf(text.strip().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    /**
     * Betrag im Monat bei dieser Zahlweise, in Cent. Monatlich gilt der
     * Preis, wie er ist (ein fester Preis von 39,50 EUR bleibt 39,50 EUR);
     * jaehrlich und alle zwei Jahre wird auf ganze Euro abgerundet - ausser
     * das gaebe 0 (fester Preis knapp ueber 1 EUR), dann centgenau.
     */
    public static int monatsCent(int listenCent, Zahlweise z) {
        if (z == Zahlweise.MONAT) return listenCent;
        int genau = listenCent * z.bezahlt / z.monate;
        int rund = genau / 100 * 100;
        return rund > 0 ? rund : genau;
    }

    /** Was fuer den ganzen Zeitraum abgebucht wird, in Cent. */
    public static int zeitraumCent(int listenCent, Zahlweise z) {
        return monatsCent(listenCent, z) * z.monate;
    }
}
