package com.example.stemplekarte.service;

import com.example.stemplekarte.model.LadenMitteilung;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.LadenMitteilungRepository;
import com.example.stemplekarte.repository.ShopRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;

/**
 * Mitteilungen des Betreibers an die Laeden (LadenMitteilung): anlegen,
 * auflisten und loeschen im Admin-Panel, lesen im Dashboard des Ladens.
 *
 * <p>Lesen geht auch fuer einen gesperrten Laden (Testphase vorbei, Zahlung
 * offen) - gerade der soll eine Wartung mitbekommen.
 */
@Service
public class LadenMitteilungService {

    private final LadenMitteilungRepository mitteilungen;
    private final ShopRepository shops;

    public LadenMitteilungService(LadenMitteilungRepository mitteilungen, ShopRepository shops) {
        this.mitteilungen = mitteilungen;
        this.shops = shops;
    }

    /**
     * @param art    WARTUNG oder INFO, leer = INFO
     * @param von    null = sofort
     * @param bis    Pflicht, nach von (falls angegeben) und nicht schon vorbei
     * @param shopId leer = an alle Laeden
     */
    @Transactional
    public LadenMitteilung anlegen(String text, String art, Instant von, Instant bis, String shopId) {
        String t = saeubern(text);
        if (t.isEmpty()) throw new IllegalArgumentException("Bitte einen Text eingeben.");
        if (t.length() > LadenMitteilung.TEXT_MAX) {
            throw new IllegalArgumentException("Der Text ist zu lang (höchstens " + LadenMitteilung.TEXT_MAX + " Zeichen).");
        }
        LadenMitteilung.Art a = art(art);
        Instant jetzt = Instant.now();
        Instant beginn = von != null ? von : jetzt;
        if (bis == null) throw new IllegalArgumentException("Bitte angeben, bis wann die Mitteilung sichtbar ist.");
        // Reihenfolge nur pruefen, wenn "von" wirklich eingegeben wurde - bei
        // leerem "von" (= sofort) waere die Meldung unverstaendlich; dann
        // greift unten die Vergangenheits-Pruefung.
        if (von != null && !bis.isAfter(von)) throw new IllegalArgumentException("„Sichtbar bis“ muss nach „sichtbar von“ liegen.");
        if (!bis.isAfter(jetzt)) throw new IllegalArgumentException("„Sichtbar bis“ liegt schon in der Vergangenheit.");

        String id = shopId == null || shopId.isBlank() ? null : shopId.strip();
        String name = null;
        if (id != null) {
            Shop shop = shops.findById(id).orElseThrow(() -> new NoSuchElementException("Laden nicht gefunden"));
            name = shop.getName();
        }
        return mitteilungen.save(LadenMitteilung.create(a, t, beginn, bis, id, name));
    }

    @Transactional(readOnly = true)
    public List<LadenMitteilung> liste() {
        return mitteilungen.findTop200ByOrderBySichtbarVonDescIdDesc();
    }

    @Transactional
    public void loeschen(String id) {
        if (!mitteilungen.existsById(id)) throw new NoSuchElementException("Mitteilung nicht gefunden");
        mitteilungen.deleteById(id);
    }

    /** Was der Laden jetzt sieht: an alle oder an ihn, im Zeitraum. Neueste zuerst. */
    @Transactional(readOnly = true)
    public List<LadenMitteilung> sichtbar(Shop shop, Instant jetzt) {
        return mitteilungen.findSichtbar(shop.getId(), jetzt);
    }

    private static LadenMitteilung.Art art(String art) {
        if (art == null || art.isBlank()) return LadenMitteilung.Art.INFO;
        try {
            return LadenMitteilung.Art.valueOf(art.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unbekannte Art: WARTUNG oder INFO.");
        }
    }

    /**
     * Zeilenumbrueche bleiben (der Balken zeigt sie), andere Steuerzeichen
     * fliegen raus - sie sind unsichtbar und haben im Balken nichts verloren.
     */
    static String saeubern(String text) {
        if (text == null) return "";
        String t = text.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder sb = new StringBuilder(t.length());
        t.codePoints().forEach(c -> {
            if (c == '\n' || !Character.isISOControl(c)) sb.appendCodePoint(c);
        });
        return sb.toString().strip();
    }
}
