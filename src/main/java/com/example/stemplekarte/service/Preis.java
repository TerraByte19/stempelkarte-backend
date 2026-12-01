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
}
