package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.GuthabenBuchungRepository;
import com.example.stemplekarte.repository.GutscheinRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.service.GuthabenService.Kasse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Wie viel Guthaben ein Geraet am Tag (Berlin) hoechstens ausgibt, Aufladungen
 * und verkaufte Gutscheine zusammen. Ein gestohlenes Handy oder ein
 * Mitarbeiter, der ohne Bezahlung auflaedt, erzeugt sonst in Minuten beliebig
 * viel Geld, das der Laden einloesen muss.
 *
 * Zurueckgenommenes zaehlt nicht mit. Abbuchen wird nie begrenzt: das ist das
 * Geld der Kunden.
 *
 * Gezaehlt wird je StaffToken.getZaehlNummer, also weiter nach Umbenennen und
 * nach einem neuen Schluessel. Loeschen und neu anlegen darf auch der Login
 * einer Filiale; ein heute angelegtes Geraet erbt deshalb, was heute mit
 * inzwischen geloeschten Geraeten verkauft wurde. Nicht verhindert wird, dass
 * jemand viele Geraete nebeneinander anlegt: die Grenze gilt je Geraet.
 *
 * rest und pruefe laufen in der Transaktion des Aufrufers. Verlaesslich ist
 * pruefe nur unter der Sperre des Ladens, die jeder Verkauf haelt.
 */
@Component
public class GuthabenTagesgrenze {

    private static final Logger log = LoggerFactory.getLogger(GuthabenTagesgrenze.class);

    public static final long STANDARD_CENTS = 50_000;
    public static final long MIN_CENTS = 5_000;
    public static final long MAX_CENTS = 500_000;

    /** 409 (GlobalExceptionHandler) mit code TAGESGRENZE. */
    public static class Erreicht extends RuntimeException {
        private final long restCents;
        Erreicht(long grenze, long restCents) {
            super("Dieses Gerät darf am Tag höchstens " + Geld.text(grenze) + " Guthaben verkaufen. Heute gehen noch "
                    + Geld.text(restCents) + ". Die Grenze ändert der Inhaber im Dashboard.");
            this.restCents = restCents;
        }
        public long getRestCents() { return restCents; }
    }

    private final GuthabenBuchungRepository buchungen;
    private final GutscheinRepository gutscheine;
    private final StaffTokenRepository geraete;
    private final ShopRepository laeden;
    private final GuthabenTx tx;

    @Autowired(required = false)
    private EmailService mail;


    public GuthabenTagesgrenze(GuthabenBuchungRepository buchungen, GutscheinRepository gutscheine,
                               StaffTokenRepository geraete, ShopRepository laeden, GuthabenTx tx) {
        this.buchungen = buchungen;
        this.gutscheine = gutscheine;
        this.geraete = geraete;
        this.laeden = laeden;
        this.tx = tx;
    }

    void mail(EmailService mail) { this.mail = mail; }

    static long pruefeEinstellung(Long cents) {
        if (cents == null || cents < MIN_CENTS || cents > MAX_CENTS) {
            throw new IllegalArgumentException("Die Tagesgrenze geht von " + Geld.text(MIN_CENTS) + " bis "
                    + Geld.text(MAX_CENTS) + ".");
        }
        return cents;
    }

    /** Was das Geraet heute noch verkaufen darf, nie negativ. */
    long rest(Shop shop, String geraet, Instant jetzt) {
        return Math.max(0, shop.getGuthabenTagesgrenzeCents() - verkauft(shop, geraet, jetzt));
    }

    void pruefe(Shop shop, Kasse kasse, long betragCents, Instant jetzt) {
        long rest = rest(shop, kasse.geraet(), jetzt);
        if (betragCents > rest) throw new Erreicht(shop.getGuthabenTagesgrenzeCents(), rest);
    }

    private long verkauft(Shop shop, String geraet, Instant jetzt) {
        Instant ab = GuthabenRegeln.tagesanfang(jetzt);
        Map<String, Long> je = new HashMap<>();
        for (Object[] z : buchungen.aufgeladenJeGeraet(shop.getId(), ab)) zaehle(je, z);
        for (Object[] z : gutscheine.verkauftJeGeraet(shop.getId(), ab)) zaehle(je, z);
        if (je.isEmpty()) return 0;

        List<StaffToken> da = geraete.findByShop(shop);
        boolean heuteNeu = da.stream().anyMatch(t -> t.getZaehlNummer().equals(geraet)
                && !t.hatUebernommeneZaehlNummer() && !t.getCreatedAt().isBefore(ab));
        long summe = je.getOrDefault(geraet, 0L);
        if (!heuteNeu) return summe;
        Set<String> nummern = da.stream().map(StaffToken::getZaehlNummer).collect(Collectors.toSet());
        for (Map.Entry<String, Long> e : je.entrySet()) {
            if (!nummern.contains(e.getKey()) && !e.getKey().equals(geraet)) summe += e.getValue();
        }
        return summe;
    }

    private static void zaehle(Map<String, Long> je, Object[] zeile) {
        je.merge((String) zeile[0], ((Number) zeile[1]).longValue(), Long::sum);
    }

    /** Nach einem gelungenen Verkauf: war es der letzte, der heute noch ging? Wirft nie, gebucht ist gebucht. */
    void nachVerkauf(Kasse kasse, Instant jetzt) {
        try {
            boolean voll = tx.lesen(() -> laeden.findById(kasse.shop().getId())
                    .map(s -> rest(s, kasse.geraet(), jetzt) == 0).orElse(false));
            if (voll) melden(kasse, jetzt);
        } catch (RuntimeException e) {
            log.warn("[GUTHABEN] Tagesgrenze nicht nachgesehen (nicht kritisch): {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Mail an den Inhaber, hoechstens eine je Geraet und Tag. Laeuft NACH der
     * Transaktion des Verkaufs: ein abgelehnter wird zurueckgerollt, der
     * Vermerk "heute schon gemeldet" muss trotzdem bleiben. Ein Fehler hier
     * aendert am Verkauf nichts.
     */
    void melden(Kasse kasse, Instant jetzt) {
        try {
            record Post(String an, String laden, long verkauft, long grenze) {}
            Optional<Post> post = tx.schreiben(() -> {
                Shop shop = kasse.shop();
                StaffToken t = geraete.findByShop(shop).stream()
                        .filter(g -> g.getZaehlNummer().equals(kasse.geraet())).findFirst().orElse(null);
                if (t == null || geraete.grenzMailAm(t.getToken(), GuthabenRegeln.tag(jetzt)) == 0) {
                    return GuthabenTx.Ergebnis.von(Optional.<Post>empty());
                }
                Shop frisch = t.getShop();
                return GuthabenTx.Ergebnis.von(Optional.of(new Post(frisch.getEmail(), LadenNameMail.fuer(frisch),
                        verkauft(frisch, kasse.geraet(), jetzt), frisch.getGuthabenTagesgrenzeCents())));
            });
            post.ifPresent(p -> {
                log.warn("[GUTHABEN] Tagesgrenze erreicht: laden={} geraet={} verkauft={} grenze={}",
                        kasse.shop().getId(), kasse.geraet(), p.verkauft(), p.grenze());
                if (mail != null) mail.sendTagesgrenzeMail(p.an(), p.laden(), kasse.label(), p.verkauft(), p.grenze());
            });
        } catch (RuntimeException e) {
            log.warn("[GUTHABEN] Mail zur Tagesgrenze nicht verschickt (nicht kritisch): {}", e.getClass().getSimpleName());
        }
    }
}
