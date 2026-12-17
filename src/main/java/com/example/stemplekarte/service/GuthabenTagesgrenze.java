package com.example.stemplekarte.service;

import com.example.stemplekarte.model.GuthabenEreignisArt;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.GuthabenBuchungRepository;
import com.example.stemplekarte.repository.GuthabenEreignisRepository;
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
 * Wie viel Guthaben ein Geraet und der ganze Laden am Tag (Berlin) hoechstens
 * ausgeben, Aufladungen und verkaufte Gutscheine zusammen. Ein gestohlenes
 * Handy oder ein Mitarbeiter, der ohne Bezahlung auflaedt, erzeugt sonst in
 * Minuten beliebig viel Geld, das der Laden einloesen muss.
 *
 * Zurueckgenommenes zaehlt nicht mit, aber erst, wenn das Geld wirklich weg
 * ist: eine Aufladung laesst sich nur zuruecknehmen, solange sie auf der Karte
 * liegt, ein Gutschein nur, solange ihn niemand geholt hat. Abbuchen wird nie
 * begrenzt: das ist das Geld der Kunden.
 *
 * Gezaehlt wird je StaffToken.getZaehlNummer, also weiter nach Umbenennen und
 * nach einem neuen Schluessel. Loeschen und neu anlegen darf auch der Login
 * einer Filiale; ein heute angelegtes Geraet erbt deshalb, was heute mit
 * inzwischen geloeschten Geraeten verkauft wurde. Viele Geraete nebeneinander
 * faengt die Grenze des Ladens ab.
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
    /** Der ganze Laden, alle Geraete zusammen. */
    public static final long STANDARD_LADEN_CENTS = 150_000;
    public static final long MAX_LADEN_CENTS = 2_000_000;

    /** Mehr Mails "Grenze erhoeht" gibt es am Tag nicht: hin und her stellen soll das Mail-Kontingent nicht leeren. */
    private static final int MAX_ERHOEHT_MAILS = 5;

    /** 409 (GlobalExceptionHandler), code TAGESGRENZE (Geraet) oder TAGESGRENZE_LADEN. */
    public static class Erreicht extends RuntimeException {
        private final boolean laden;
        private final long restCents;
        Erreicht(boolean laden, long grenze, long restCents) {
            super((laden ? "Der Laden" : "Dieses Gerät") + " darf am Tag höchstens " + Geld.text(grenze)
                    + " Guthaben verkaufen. Heute gehen noch " + Geld.text(restCents)
                    + ". Die Grenze ändert der Inhaber im Dashboard.");
            this.laden = laden;
            this.restCents = restCents;
        }
        public String getCode() { return laden ? "TAGESGRENZE_LADEN" : "TAGESGRENZE"; }
        public long getRestCents() { return restCents; }
    }

    private record Verkauft(long geraet, long laden) {}

    private final GuthabenBuchungRepository buchungen;
    private final GutscheinRepository gutscheine;
    private final StaffTokenRepository geraete;
    private final ShopRepository laeden;
    private final GuthabenEreignisRepository ereignisse;
    private final GuthabenNutzung nutzung;
    private final GuthabenTx tx;

    @Autowired(required = false)
    private EmailService mail;


    public GuthabenTagesgrenze(GuthabenBuchungRepository buchungen, GutscheinRepository gutscheine,
                               StaffTokenRepository geraete, ShopRepository laeden,
                               GuthabenEreignisRepository ereignisse, GuthabenNutzung nutzung, GuthabenTx tx) {
        this.buchungen = buchungen;
        this.gutscheine = gutscheine;
        this.geraete = geraete;
        this.laeden = laeden;
        this.ereignisse = ereignisse;
        this.nutzung = nutzung;
        this.tx = tx;
    }

    void mail(EmailService mail) { this.mail = mail; }

    /** Null = nicht anfassen, beide null = nichts zu tun und ein Fehler des Aufrufers. */
    static void pruefeEinstellung(Long geraetCents, Long ladenCents) {
        if (geraetCents == null && ladenCents == null) throw new IllegalArgumentException("Bitte eine Tagesgrenze eingeben.");
        pruefeEinstellung(geraetCents, MAX_CENTS, "je Gerät");
        pruefeEinstellung(ladenCents, MAX_LADEN_CENTS, "für den Laden");
    }

    private static void pruefeEinstellung(Long cents, long max, String wofuer) {
        if (cents != null && (cents < MIN_CENTS || cents > max)) {
            throw new IllegalArgumentException("Die Tagesgrenze " + wofuer + " geht von " + Geld.text(MIN_CENTS) + " bis "
                    + Geld.text(max) + ".");
        }
    }

    /** Was an diesem Geraet heute noch verkauft werden darf, nie negativ: die kleinere der beiden Grenzen zaehlt. */
    long rest(Shop shop, String geraet, Instant jetzt) {
        Verkauft v = verkauft(shop, geraet, jetzt);
        return Math.min(restGeraet(shop, v), restLaden(shop, v));
    }

    long heuteVerkauft(Shop shop, Instant jetzt) { return verkauft(shop, null, jetzt).laden(); }

    private static long restGeraet(Shop shop, Verkauft v) { return Math.max(0, shop.getGuthabenTagesgrenzeCents() - v.geraet()); }

    private static long restLaden(Shop shop, Verkauft v) { return Math.max(0, shop.getGuthabenLadengrenzeCents() - v.laden()); }

    void pruefe(Shop shop, Kasse kasse, long betragCents, Instant jetzt) {
        Verkauft v = verkauft(shop, kasse.geraet(), jetzt);
        long geraet = restGeraet(shop, v), laden = restLaden(shop, v);
        if (betragCents <= Math.min(geraet, laden)) return;
        throw laden < geraet ? new Erreicht(true, shop.getGuthabenLadengrenzeCents(), laden)
                : new Erreicht(false, shop.getGuthabenTagesgrenzeCents(), geraet);
    }

    private Verkauft verkauft(Shop shop, String geraet, Instant jetzt) {
        Instant ab = GuthabenRegeln.tagesanfang(jetzt);
        Map<String, Long> je = new HashMap<>();
        for (Object[] z : buchungen.aufgeladenJeGeraet(shop.getId(), ab)) zaehle(je, z);
        for (Object[] z : gutscheine.verkauftJeGeraet(shop.getId(), ab)) zaehle(je, z);
        if (je.isEmpty()) return new Verkauft(0, 0);
        long laden = je.values().stream().mapToLong(Long::longValue).sum();

        List<StaffToken> da = geraete.findByShop(shop);
        boolean heuteNeu = da.stream().anyMatch(t -> t.getZaehlNummer().equals(geraet)
                && !t.hatUebernommeneZaehlNummer() && !t.getCreatedAt().isBefore(ab));
        long summe = je.getOrDefault(geraet, 0L);
        if (!heuteNeu) return new Verkauft(summe, laden);
        Set<String> nummern = da.stream().map(StaffToken::getZaehlNummer).collect(Collectors.toSet());
        for (Map.Entry<String, Long> e : je.entrySet()) {
            if (e.getKey() != null && !nummern.contains(e.getKey()) && !e.getKey().equals(geraet)) summe += e.getValue();
        }
        return new Verkauft(summe, laden);
    }

    private static void zaehle(Map<String, Long> je, Object[] zeile) {
        je.merge((String) zeile[0], ((Number) zeile[1]).longValue(), Long::sum);
    }

    /** Nach einem gelungenen Verkauf: war es der letzte, der heute noch ging? Wirft nie, gebucht ist gebucht. */
    void nachVerkauf(Kasse kasse, Instant jetzt) {
        try {
            record Voll(boolean geraet, boolean laden) {}
            Voll voll = tx.lesen(() -> laeden.findById(kasse.shop().getId()).map(s -> {
                Verkauft v = verkauft(s, kasse.geraet(), jetzt);
                return new Voll(restGeraet(s, v) == 0, restLaden(s, v) == 0);
            }).orElse(new Voll(false, false)));
            if (voll.geraet()) meldeGeraet(kasse, jetzt);
            if (voll.laden()) meldeLaden(kasse, jetzt);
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
    void melden(Kasse kasse, Erreicht e, Instant jetzt) {
        if (e.laden) meldeLaden(kasse, jetzt);
        else meldeGeraet(kasse, jetzt);
    }

    private void meldeGeraet(Kasse kasse, Instant jetzt) {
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
                        verkauft(frisch, kasse.geraet(), jetzt).geraet(), frisch.getGuthabenTagesgrenzeCents())));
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

    private void meldeLaden(Kasse kasse, Instant jetzt) {
        try {
            record Post(String an, String laden, long verkauft, long grenze) {}
            String id = kasse.shop().getId();
            Optional<Post> post = tx.schreiben(() -> GuthabenTx.Ergebnis.von(
                    laeden.guthabenGrenzMailAm(id, GuthabenRegeln.tag(jetzt)) == 0 ? Optional.<Post>empty()
                            : laeden.findById(id).map(s -> new Post(s.getEmail(), LadenNameMail.fuer(s),
                                    heuteVerkauft(s, jetzt), s.getGuthabenLadengrenzeCents()))));
            post.ifPresent(p -> {
                log.warn("[GUTHABEN] Tagesgrenze des Ladens erreicht: laden={} verkauft={} grenze={}", id, p.verkauft(),
                        p.grenze());
                if (mail != null) mail.sendLadengrenzeMail(p.an(), p.laden(), p.verkauft(), p.grenze());
            });
        } catch (RuntimeException e) {
            log.warn("[GUTHABEN] Mail zur Ladengrenze nicht verschickt (nicht kritisch): {}", e.getClass().getSimpleName());
        }
    }

    /** Eine Grenze, die sich geaendert hat. */
    record Aenderung(GuthabenEreignisArt art, long vorher, long nachher) {
        boolean erhoeht() { return nachher > vorher; }
    }

    /**
     * Eine Grenze wurde erhoeht: Mail an den Inhaber. Wer sein Login gestohlen
     * hat, loest sonst still die Bremse. Nach dem Commit aufrufen.
     */
    void erhoeht(Shop shop, List<Aenderung> aenderungen, Instant jetzt) {
        if (mail == null || aenderungen.stream().noneMatch(Aenderung::erhoeht)) return;
        // Die Adresse laesst sich auch ohne Guthaben aufrufen, im Dashboard sieht so ein Laden sie nicht.
        if (!tx.lesen(() -> nutzung.nutzt(shop))) return;
        long heute = tx.lesen(() -> ereignisse.grenzeErhoehtSeit(shop.getId(), GuthabenRegeln.tagesanfang(jetzt)));
        // Jede Erhoehung von heute steht schon im Verlauf, auch diese.
        if (heute > MAX_ERHOEHT_MAILS) {
            log.warn("[GUTHABEN] Grenze erhoeht, keine weitere Mail heute: laden={}", shop.getId());
            return;
        }
        for (Aenderung a : aenderungen) {
            if (a.erhoeht()) {
                mail.sendGrenzeErhoehtMail(shop.getEmail(), LadenNameMail.fuer(shop),
                        a.art() == GuthabenEreignisArt.GRENZE_LADEN, a.vorher(), a.nachher());
            }
        }
    }
}
