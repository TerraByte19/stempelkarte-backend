package com.example.stemplekarte.service;

import java.time.LocalDate;

/**
 * Monatspreis im einen Tarif (netto, in Cent). Reine Rechnung, keine
 * Datenbank. Reihenfolge: fester Preis des Admins, dann Kette und ab
 * 3 Filialen "auf Anfrage", dann Filialen, dann die Kartenstufe.
 *
 * weitereFilialen = Shop.getMaxOrte(): was der Admin freigeschaltet hat,
 * nicht was der Laden angelegt hat. hoeherAb setzt der PreisStufenService,
 * sobald ein Laden mehr als KARTEN_GRENZE Kundenkarten hat.
 */
public final class Preis {

    private Preis() {}

    public static final int KLEIN_CENT = 2900;
    public static final int GROSS_CENT = 4900;
    public static final int FILIALE_CENT = 2900;
    public static final int KARTEN_GRENZE = 200;
    /** Ab so vielen Filialen (Hauptstandort mitgezaehlt) gibt es keinen Listenpreis. */
    public static final int ANFRAGE_AB_FILIALEN = 3;

    public enum Art { FEST, ANFRAGE, FILIALEN, GROSS, KLEIN }

    /** cent ist nur bei ANFRAGE null. */
    public record Ergebnis(Art art, Integer cent) {}

    public static Ergebnis monatsPreis(Integer festerPreisCent, boolean kette, int weitereFilialen,
                                       LocalDate hoeherAb, LocalDate heute) {
        if (festerPreisCent != null) return new Ergebnis(Art.FEST, festerPreisCent);
        int weitere = Math.max(0, weitereFilialen);
        if (kette || weitere + 1 >= ANFRAGE_AB_FILIALEN) return new Ergebnis(Art.ANFRAGE, null);
        if (weitere > 0) return new Ergebnis(Art.FILIALEN, GROSS_CENT + weitere * FILIALE_CENT);
        if (hoeherAb != null && !heute.isBefore(hoeherAb)) return new Ergebnis(Art.GROSS, GROSS_CENT);
        return new Ergebnis(Art.KLEIN, KLEIN_CENT);
    }

    public static Ergebnis fuer(com.example.stemplekarte.model.Shop shop, LocalDate heute) {
        return monatsPreis(shop.getFesterPreisCent(),
                shop.getTarif() == com.example.stemplekarte.model.Tarif.KETTE,
                shop.getMaxOrte(), shop.getPreisHoeherAb(), heute);
    }

    public static LocalDate ersterDesFolgemonats(LocalDate heute) {
        return heute.withDayOfMonth(1).plusMonths(1);
    }

    /** "29 €" oder "39,50 €" fuer Mails. */
    public static String euro(int cent) {
        if (cent % 100 == 0) return (cent / 100) + " €";
        return (cent / 100) + "," + String.format(java.util.Locale.ROOT, "%02d", cent % 100) + " €";
    }
}
