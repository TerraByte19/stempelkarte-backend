package com.example.stemplekarte.service;

import com.example.stemplekarte.model.GuthabenArt;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.GuthabenBuchungRepository;
import com.example.stemplekarte.repository.GutscheinRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Tagesgrenze fuer neues Guthaben, die der Laden selbst festlegt (seit
 * 18.12.2026, Entscheidung des Inhabers; die feste Grenze je Geraet und Laden
 * gab es bis 17.12.). Leer = keine Grenze, so stehen alle Laeden bis zur
 * ersten Einstellung.
 *
 * Gezaehlt wird je Laden (Shop), also alle Geraete und Filialen zusammen, je
 * Kalendertag in Berlin: Aufladungen und verkaufte Gutscheine. Das Einloesen
 * eines Gutscheins zaehlt nicht noch einmal, Abbuchen nie: das ist das Geld
 * der Kunden. Zurueckgenommenes zaehlt nicht mit, und zwar erst, wenn das Geld
 * wirklich weg ist: eine Aufladung laesst sich nur zuruecknehmen, solange sie
 * auf der Karte liegt, ein Gutschein nur, solange ihn niemand geholt hat.
 * Deshalb reichen die Summen, die es fuer die Uebersicht schon gibt (beide
 * ohne Storniertes).
 *
 * pruefe laeuft in der Transaktion des Verkaufs und ist nur unter der Sperre
 * des Ladens verlaesslich, die Aufladen und Ausstellen ohnehin halten: zwei
 * Kassen im selben Moment rechnen so nacheinander, die zweite sieht die
 * Buchung der ersten. Dieselbe Sperre haelt das Aendern der Grenze.
 */
@Component
public class GuthabenTagesgrenze {

    /** Eine Grenze unter 1 Euro ist ein Tippfehler, keine Absicht. */
    public static final long MIN_CENTS = 100;
    /** 100.000 Euro am Tag: darueber ist es keine Bremse mehr, sondern ein Tippfehler. */
    public static final long MAX_CENTS = 10_000_000;

    /**
     * 409 (GlobalExceptionHandler) mit code TAGESGRENZE_LADEN und restCents,
     * nicht 403: darauf meldet das Dashboard ab. Derselbe code wie bei der
     * alten Grenze des Ladens: Scanner von vor dem 17.12. uebersetzen ihn noch.
     */
    public static class Erreicht extends RuntimeException {
        public static final String CODE = "TAGESGRENZE_LADEN";
        private final long grenzeCents;
        private final long restCents;

        Erreicht(long grenzeCents, long restCents) {
            super("Der Laden hat für neues Guthaben eine Tagesgrenze von " + Geld.text(grenzeCents)
                    + " festgelegt. Heute gehen noch " + Geld.text(restCents)
                    + ". Die Grenze ändert der Inhaber im Dashboard unter Guthaben.");
            this.grenzeCents = grenzeCents;
            this.restCents = restCents;
        }

        public String getCode() { return CODE; }
        public long getGrenzeCents() { return grenzeCents; }
        public long getRestCents() { return restCents; }
    }

    private final GuthabenBuchungRepository buchungen;
    private final GutscheinRepository gutscheine;

    public GuthabenTagesgrenze(GuthabenBuchungRepository buchungen, GutscheinRepository gutscheine) {
        this.buchungen = buchungen;
        this.gutscheine = gutscheine;
    }

    /** Null = keine Grenze. Sonst ganze Cent von MIN_CENTS bis MAX_CENTS, sonst 400. */
    static void pruefeEinstellung(Long cents) {
        if (cents != null && (cents < MIN_CENTS || cents > MAX_CENTS)) {
            throw new IllegalArgumentException("Die Tagesgrenze geht von " + Geld.text(MIN_CENTS) + " bis "
                    + Geld.text(MAX_CENTS) + ". Leer lassen heißt: keine Grenze.");
        }
    }

    /** Neues Guthaben dieses Ladens am Berliner Tag von jetzt, ohne Zurueckgenommenes. */
    long heuteVerkauft(String shopId, Instant jetzt) {
        Instant ab = GuthabenRegeln.tagesanfang(jetzt);
        return buchungen.summeVonLadenSeit(shopId, GuthabenArt.AUFLADUNG, ab)
                + gutscheine.verkauftVonLadenSeit(shopId, ab);
    }

    /**
     * Wirft Erreicht, wenn betragCents heute nicht mehr geht. shop muss unter
     * der Sperre frisch geladen sein: nur dann stimmt die Grenze, und nur dann
     * kommt keine zweite Kasse dazwischen.
     */
    void pruefe(Shop shop, long betragCents, Instant jetzt) {
        Long grenze = shop.getGuthabenTagesgrenzeLadenCents();
        if (grenze == null) return;
        long rest = Math.max(0, grenze - heuteVerkauft(shop.getId(), jetzt));
        if (betragCents > rest) throw new Erreicht(grenze, rest);
    }
}
