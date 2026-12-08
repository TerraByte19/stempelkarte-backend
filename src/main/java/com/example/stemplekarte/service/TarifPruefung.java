package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.Tarif;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Sperre nach der Gratis-Testphase. Tarif-Sperren gibt es nicht mehr (ein
 * Tarif); pruefe(shop, f) prueft deshalb nur noch die Testphase. Die
 * Ausnahme Gesperrt bleibt fuer den Handler, wird aber nicht mehr geworfen.
 */
public final class TarifPruefung {

    private TarifPruefung() {}

    /** Wird zu 402 mit code TARIF (nicht 403, darauf loggt das Frontend aus). */
    public static class Gesperrt extends RuntimeException {
        private final Tarif.Funktion funktion;

        public Gesperrt(Tarif.Funktion funktion) {
            super("Das gibt es ab dem Tarif Pro. Schreib uns, wenn du wechseln möchtest.");
            this.funktion = funktion;
        }

        public Tarif.Funktion getFunktion() { return funktion; }
    }

    /**
     * Gratis-Testphase abgelaufen: Scannen (Stempel, Punkte sammeln,
     * Aufladen, Willkommensgeschenk) und alle Nachrichten sind gesperrt, bis
     * der Admin verlaengert oder bezahlt markiert. Login, Dashboard und
     * Kundenliste gehen weiter, Praemien einloesen auch (Kunden sollen nicht
     * leer ausgehen). Die Wallet-Karten bleiben, geloescht wird nichts.
     * 402 mit code TEST_VORBEI.
     */
    public static class TestVorbei extends RuntimeException {
        public TestVorbei() { super(TEST_VORBEI_TEXT); }
        public TestVorbei(String text) { super(text); }
    }

    /** Gesperrt nach der Schonfrist, aber der Laden hatte keinen Gratis-Monat (Shop.hatteGratisMonat). */
    public static final String OHNE_GRATIS_SPERR_TEXT =
            "Scanner und Nachrichten sind gesperrt. Richte die Zahlung für Stampit ein oder melde dich bei uns, "
                    + "dann geht es sofort weiter.";

    /** Gesperrt, weil eine Abbuchung offen ist oder das Abo beendet wurde. */
    public static final String ZAHLUNG_OFFEN_TEXT =
            "Die Zahlung für Stampit ist offen. Bitte prüfe sie unter „Dein Preis“, dann geht es sofort weiter.";

    public static final String GRUND_TEST = "TEST";
    public static final String GRUND_ZAHLUNG = "ZAHLUNG";
    public static final String GRUND_LOESCHUNG = "LOESCHUNG";

    /** Der Laden hat sein Konto geloescht; bis zur endgueltigen Loeschung ist alles gesperrt. */
    public static final String LOESCHUNG_TEXT =
            "Dieses Konto wird gelöscht. Bitte wende dich an Stampit, wenn das ein Versehen war.";

    /**
     * Warum die Frist laeuft oder gesperrt ist: TEST (Gratis-Monat vorbei),
     * ZAHLUNG (Abbuchung fehlgeschlagen, Abo beendet) oder LOESCHUNG (Konto
     * geloescht). Null = keine Frist.
     */
    public static String sperrGrund(Shop shop) {
        // Vorrang: sonst hiesse der Grund TEST, wenn die Testphase frueher endete.
        if (shop.getLoeschungBeantragtAm() != null) return GRUND_LOESCHUNG;
        Instant zahlung = shop.getZahlungGesperrtAb();
        Instant gesamt = shop.schonfristBis();
        if (gesamt == null) return null;
        return zahlung != null && zahlung.equals(gesamt) ? GRUND_ZAHLUNG : GRUND_TEST;
    }

    /**
     * Fuer diesen Laden ist der Newsletter aus (Shop.mailsAus, vom Admin).
     * 402 mit code MAILS_AUS - wie oben bewusst nicht 403.
     */
    public static class MailsAus extends RuntimeException {
        public MailsAus() { super(MAILS_AUS_TEXT); }
    }

    public static final String MAILS_AUS_TEXT = "Für diesen Laden ist der Newsletter ausgeschaltet.";

    public static void pruefeMails(Shop shop) {
        if (shop.isMailsAus()) throw new MailsAus();
    }

    public static final String TEST_VORBEI_TEXT =
            "Die Gratis-Testphase ist vorbei. Bitte melde dich bei Stampit, dann geht es sofort weiter.";

    /**
     * Null-sicher: ohne Testphase (bezahlt, Bestandsladen) nie vorbei.
     * Gesperrt wird erst nach der Schonfrist (Shop.SCHONFRIST_TAGE).
     */
    public static boolean testVorbei(Shop shop, Instant jetzt) {
        Instant bis = shop.schonfristBis();
        return bis != null && !jetzt.isBefore(bis);
    }

    /**
     * Testphase zu Ende oder Abbuchung offen, aber noch nichts gesperrt:
     * roter Hinweis in der App.
     */
    public static boolean inSchonfrist(Shop shop, Instant jetzt) {
        if (shop.isKostenlos()) return false;
        if (testVorbei(shop, jetzt)) return false;
        if (shop.getZahlungGesperrtAb() != null) return true;
        Instant ende = shop.getTestBis();
        return ende != null && !jetzt.isBefore(ende);
    }

    public static void pruefeTestphase(Shop shop) {
        if (!testVorbei(shop, Instant.now())) return;
        throw new TestVorbei(sperrText(shop));
    }

    /** Text zur Sperre passend zum Grund (Loeschung, Zahlung offen oder Testphase vorbei). */
    public static String sperrText(Shop shop) {
        String grund = sperrGrund(shop);
        if (GRUND_LOESCHUNG.equals(grund)) return LOESCHUNG_TEXT;
        if (GRUND_ZAHLUNG.equals(grund)) return ZAHLUNG_OFFEN_TEXT;
        return shop.hatteGratisMonat() ? TEST_VORBEI_TEXT : OHNE_GRATIS_SPERR_TEXT;
    }

    /** Nach der Schonfrist ist nichts erlaubt (die Laeufer ueberspringen den Laden). */
    public static boolean darf(Shop shop, Tarif.Funktion f) {
        return !testVorbei(shop, Instant.now());
    }

    public static void pruefe(Shop shop, Tarif.Funktion f) {
        pruefeTestphase(shop);
    }

    /**
     * Fuer Dashboard und Profil. Die ersten sechs Felder sind fuer das alte
     * Frontend geblieben (kundenGrenze immer null, grenzeErreicht immer
     * false, funktionen alle true ausser dem Admin-Schalter mails).
     * preisCent ist bei preisArt ANFRAGE null. testVorbei = gesperrt.
     */
    public record Stand(String tarif, Integer kundenGrenze, long kunden, boolean grenzeErreicht,
                        Map<String, Boolean> funktionen, boolean testVorbei,
                        long karten, Integer preisCent, String preisArt, int weitereFilialen,
                        boolean inSchonfrist, String schonfristBis,
                        boolean zahlungMoeglich, String zahlungStatus, String zahlweise,
                        String naechsteAbbuchung, boolean zahlungGekuendigt, String sperrGrund,
                        java.util.List<ZahlweisePreis> zahlweisen) {}

    /**
     * Was der Laden bei einer Zahlweise zahlt: monatCent ist der Betrag im
     * Monat, zeitraumCent das, was auf einmal abgebucht wird. Netto.
     */
    public record ZahlweisePreis(String id, int monate, int monatCent, int zeitraumCent) {}

    public static Stand stand(Shop shop, long kunden, long karten) {
        return stand(shop, kunden, karten, false);
    }

    /** zahlungMoeglich = ZahlungService.moeglich(shop): der Laden darf die Zahlung selbst einrichten. */
    public static Stand stand(Shop shop, long kunden, long karten, boolean zahlungMoeglich) {
        Instant jetzt = Instant.now();
        Tarif t = shop.getTarif() != null ? shop.getTarif() : Tarif.STANDARD;
        Map<String, Boolean> funktionen = new LinkedHashMap<>();
        for (Tarif.Funktion f : Tarif.Funktion.values()) {
            funktionen.put(f.name().toLowerCase(Locale.ROOT), true);
        }
        // Kein Tarif-Punkt, sondern der Schalter des Admins: false = alles
        // rund um E-Mail im Dashboard ausblenden (Newsletter, Mail-Hinweise).
        funktionen.put("mails", !shop.isMailsAus());
        Preis.Ergebnis preis = Preis.fuer(shop);
        Instant schon = shop.schonfristBis();
        return new Stand(t.name(), null, kunden, false, funktionen, testVorbei(shop, jetzt),
                karten, preis.cent(), preis.art().name(),
                shop.getMaxOrte(), inSchonfrist(shop, jetzt),
                schon != null ? schon.toString() : null,
                zahlungMoeglich, shop.zahlungStatus(), shop.getZahlweise(),
                shop.hatLaufendesAbo() && !shop.isStripeKuendigung() && shop.getStripePeriodeBis() != null
                        ? shop.getStripePeriodeBis().toString() : null,
                shop.isStripeKuendigung(), sperrGrund(shop), zahlweisen(preis, shop));
    }

    /**
     * Leer, wenn es nichts zu zahlen gibt (auf Anfrage, fester Preis 0 Euro).
     * Beim festen Preis wird er wie der Listenpreis abgerundet, ohne Filialen
     * (er deckt alles ab) - genau wie auf der Bezahlseite (ZahlungService).
     */
    static java.util.List<ZahlweisePreis> zahlweisen(Preis.Ergebnis preis, Shop shop) {
        if (preis.art() == Preis.Art.ANFRAGE) return java.util.List.of();
        if (preis.art() == Preis.Art.FEST && (preis.cent() == null || preis.cent() <= 0)) return java.util.List.of();
        int grund = ZahlungService.grundCent(shop);
        int weitere = ZahlungService.weitereFilialen(shop);
        java.util.List<ZahlweisePreis> out = new java.util.ArrayList<>();
        for (Preis.Zahlweise z : Preis.Zahlweise.values()) {
            int monat = Preis.monatsCent(grund, z) + weitere * Preis.monatsCent(Preis.FILIALE_CENT, z);
            out.add(new ZahlweisePreis(z.name(), z.monate(), monat, monat * z.monate()));
        }
        return out;
    }
}
