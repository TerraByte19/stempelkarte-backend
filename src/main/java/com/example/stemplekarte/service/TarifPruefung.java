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

    /** Testphase zu Ende, aber noch nichts gesperrt: roter Hinweis in der App. */
    public static boolean inSchonfrist(Shop shop, Instant jetzt) {
        Instant ende = shop.getTestBis();
        return ende != null && !jetzt.isBefore(ende) && !testVorbei(shop, jetzt);
    }

    public static void pruefeTestphase(Shop shop) {
        if (testVorbei(shop, Instant.now())) throw new TestVorbei();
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
                        long karten, int kartenGrenze, Integer preisCent, String preisArt,
                        String preisHoeherAb, int weitereFilialen,
                        boolean inSchonfrist, String schonfristBis) {}

    private static final java.time.ZoneId BERLIN = java.time.ZoneId.of("Europe/Berlin");

    public static Stand stand(Shop shop, long kunden, long karten) {
        Instant jetzt = Instant.now();
        Tarif t = shop.getTarif() != null ? shop.getTarif() : Tarif.STANDARD;
        Map<String, Boolean> funktionen = new LinkedHashMap<>();
        for (Tarif.Funktion f : Tarif.Funktion.values()) {
            funktionen.put(f.name().toLowerCase(Locale.ROOT), true);
        }
        // Kein Tarif-Punkt, sondern der Schalter des Admins: false = alles
        // rund um E-Mail im Dashboard ausblenden (Newsletter, Mail-Hinweise).
        funktionen.put("mails", !shop.isMailsAus());
        Preis.Ergebnis preis = Preis.fuer(shop, java.time.LocalDate.now(BERLIN));
        Instant schon = shop.schonfristBis();
        return new Stand(t.name(), null, kunden, false, funktionen, testVorbei(shop, jetzt),
                karten, Preis.KARTEN_GRENZE, preis.cent(), preis.art().name(),
                shop.getPreisHoeherAb() != null ? shop.getPreisHoeherAb().toString() : null,
                shop.getMaxOrte(), inSchonfrist(shop, jetzt),
                schon != null ? schon.toString() : null);
    }
}
