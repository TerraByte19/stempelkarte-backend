package com.example.stemplekarte.service;

import com.example.stemplekarte.model.GuthabenEreignisArt;
import com.example.stemplekarte.repository.GuthabenBuchungRepository;
import com.example.stemplekarte.repository.GuthabenEreignisRepository;
import com.example.stemplekarte.repository.GuthabenKontoRepository;
import com.example.stemplekarte.repository.GutscheinRepository;
import com.example.stemplekarte.repository.ShopRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Vorgaenge, mit denen sich ein Mitarbeiter bereichern koennte: Ruecknahmen
 * (Bargeld behalten oder Ware ohne Abbuchung), neue Gutschein-Codes, gezeigte
 * Kartenlinks und ersetzte Karten, je Geraet. Meist ist alles in Ordnung -
 * sehen soll es der Inhaber trotzdem, in der Uebersicht und einmal am Tag per
 * Mail. Karten ersetzen und alle Geraete abmelden kann nur sein eigenes Login:
 * war er es nicht selbst, hat jemand anderes den Zugang.
 */
@Component
public class GuthabenAuffaellig {

    private static final Logger log = LoggerFactory.getLogger(GuthabenAuffaellig.class);

    public static final String RUECKNAHME = "RUECKNAHME";
    public static final String NEUER_CODE = "NEUER_CODE";

    /** So viele Tage zeigt die Uebersicht, und so weit zurueck holt die Mail Versaeumtes nach. */
    static final int TAGE = 7;

    private final GuthabenBuchungRepository buchungen;
    private final GutscheinRepository gutscheine;
    private final GuthabenEreignisRepository ereignisse;
    private final ShopRepository laeden;
    private final GuthabenKontoRepository konten;
    private final GuthabenSchalter schalter;
    private final GuthabenTx tx;

    @Autowired(required = false)
    private EmailService mail;

    public GuthabenAuffaellig(GuthabenBuchungRepository buchungen, GutscheinRepository gutscheine,
                              GuthabenEreignisRepository ereignisse, ShopRepository laeden,
                              GuthabenKontoRepository konten, GuthabenSchalter schalter, GuthabenTx tx) {
        this.buchungen = buchungen;
        this.gutscheine = gutscheine;
        this.ereignisse = ereignisse;
        this.laeden = laeden;
        this.konten = konten;
        this.schalter = schalter;
        this.tx = tx;
    }

    /** geraet = Name des Zugangs zu der Zeit oder "Dashboard". Betraege ohne Vorzeichen. */
    public record Geraet(String geraet, long ruecknahmen, long ruecknahmenCents, long neueCodes, long neueCodesCents,
                         long kartenlinks, long ersetzteKarten, long ersetzteKartenCents, long abmeldungen) {
        private Geraet plus(Geraet g) {
            return new Geraet(geraet, ruecknahmen + g.ruecknahmen, ruecknahmenCents + g.ruecknahmenCents,
                    neueCodes + g.neueCodes, neueCodesCents + g.neueCodesCents, kartenlinks + g.kartenlinks,
                    ersetzteKarten + g.ersetzteKarten, ersetzteKartenCents + g.ersetzteKartenCents,
                    abmeldungen + g.abmeldungen);
        }

        private long anzahl() { return ruecknahmen + neueCodes + kartenlinks + ersetzteKarten + abmeldungen; }
    }

    /** Von ab (einschliesslich) bis bis (ausschliesslich), das Geraet mit den meisten Vorgaengen zuerst. */
    List<Geraet> jeGeraet(String shopId, Instant ab, Instant bis) {
        Map<String, Geraet> je = new HashMap<>();
        for (Object[] z : buchungen.ruecknahmenJeGeraet(shopId, ab, bis)) {
            dazu(je, new Geraet(name(z[0]), zahl(z[1]), zahl(z[2]), 0, 0, 0, 0, 0, 0));
        }
        for (Object[] z : gutscheine.storniertJeGeraet(shopId, ab, bis)) {
            dazu(je, new Geraet(name(z[0]), zahl(z[1]), zahl(z[2]), 0, 0, 0, 0, 0, 0));
        }
        for (Object[] z : ereignisse.jeGeraet(shopId, GuthabenEreignisArt.NEUER_CODE, ab, bis)) {
            dazu(je, new Geraet(name(z[0]), 0, 0, zahl(z[1]), zahl(z[2]), 0, 0, 0, 0));
        }
        for (Object[] z : ereignisse.jeGeraet(shopId, GuthabenEreignisArt.KARTENLINK, ab, bis)) {
            dazu(je, new Geraet(name(z[0]), 0, 0, 0, 0, zahl(z[1]), 0, 0, 0));
        }
        for (Object[] z : ereignisse.jeGeraet(shopId, GuthabenEreignisArt.KARTE_ERSETZT, ab, bis)) {
            dazu(je, new Geraet(name(z[0]), 0, 0, 0, 0, 0, zahl(z[1]), zahl(z[2]), 0));
        }
        for (Object[] z : ereignisse.jeGeraet(shopId, GuthabenEreignisArt.GERAETE_ABGEMELDET, ab, bis)) {
            dazu(je, new Geraet(name(z[0]), 0, 0, 0, 0, 0, 0, 0, zahl(z[1])));
        }
        return je.values().stream().sorted(java.util.Comparator.comparingLong(Geraet::anzahl).reversed()
                .thenComparing(Geraet::geraet)).toList();
    }

    private static void dazu(Map<String, Geraet> je, Geraet g) { je.merge(g.geraet(), g, Geraet::plus); }

    private static String name(Object label) { return label == null ? "Unbekannt" : (String) label; }

    private static long zahl(Object o) { return ((Number) o).longValue(); }

    // ── Mail am Morgen ──────────────────────────────────────────────────

    /**
     * Einmal am Tag, fuer gestern. Nimmt der Mailserver die Mail nicht an oder
     * ist das Tageskontingent leer, kommt alles am naechsten Morgen mit: ein
     * Versuch am Tag, damit eine kaputte Adresse das Kontingent nicht leert.
     */
    @Scheduled(cron = "0 10 7 * * *", zone = "Europe/Berlin")
    public void lauf() {
        try {
            lauf(Instant.now());
        } catch (RuntimeException e) {
            log.error("[GUTHABEN] Tagesmail abgebrochen: {}", e.toString());
        }
    }

    /** Gibt die Zahl der verschickten Mails zurueck. */
    int lauf(Instant jetzt) {
        if (mail == null) return 0;
        LocalDate gestern = GuthabenRegeln.tag(jetzt).minusDays(1), zuerst = gestern.minusDays(TAGE - 1);
        TreeSet<String> ids = new TreeSet<>();
        tx.lesen(() -> {
            Instant ab = anfang(zuerst), bis = anfang(gestern.plusDays(1));
            ids.addAll(buchungen.ladenMitRuecknahmen(ab, bis));
            ids.addAll(gutscheine.ladenMitStorno(ab, bis));
            ids.addAll(ereignisse.laden(List.of(GuthabenEreignisArt.NEUER_CODE, GuthabenEreignisArt.KARTENLINK,
                    GuthabenEreignisArt.KARTE_ERSETZT, GuthabenEreignisArt.GERAETE_ABGEMELDET), ab, bis));
            return ids;
        });
        int geschickt = 0;
        for (String id : ids) {
            try {
                if (schicke(id, zuerst, gestern)) geschickt++;
            } catch (RuntimeException e) {
                log.warn("[GUTHABEN] Tagesmail nicht verschickt laden={}: {}", id, e.getClass().getSimpleName());
            }
        }
        if (!ids.isEmpty()) log.info("[GUTHABEN] Tagesmail: {} verschickt, {} Laeden geprueft", geschickt, ids.size());
        return geschickt;
    }

    private static boolean nurAbmeldungen(List<Geraet> geraete) {
        return geraete.stream().allMatch(g -> g.anzahl() == g.abmeldungen());
    }

    /**
     * "Alle Geraete abmelden" hat jeder Laden, auch einer nur mit Stempelkarten.
     * Der soll keine Mail ueber Guthaben bekommen. Dieselbe Regel, nach der das
     * Dashboard den Bereich "Guthaben" zeigt.
     */
    private boolean nutztGuthaben(String shopId) {
        return konten.countByShopId(shopId) > 0 || gutscheine.anzahlOffenVonLaden(shopId) > 0
                || laeden.findById(shopId).filter(schalter::aktiv).isPresent();
    }

    private boolean schicke(String shopId, LocalDate zuerst, LocalDate gestern) {
        record Post(String an, String laden, LocalDate von, LocalDate vorher, List<Geraet> geraete) {}
        // Erst vormerken, dann schicken: laeuft der Job zweimal, geht trotzdem nur eine Mail raus.
        Optional<Post> post = tx.schreiben(() -> {
            LocalDate vorher = laeden.guthabenMailBis(shopId).orElse(null);
            LocalDate von = vorher == null || vorher.isBefore(zuerst) ? zuerst : vorher.plusDays(1);
            if (von.isAfter(gestern)) return GuthabenTx.Ergebnis.von(Optional.<Post>empty());
            List<Geraet> geraete = jeGeraet(shopId, anfang(von), anfang(gestern.plusDays(1)));
            if (geraete.isEmpty() || (nurAbmeldungen(geraete) && !nutztGuthaben(shopId))
                    || laeden.guthabenMailVormerken(shopId, gestern) == 0) {
                return GuthabenTx.Ergebnis.von(Optional.<Post>empty());
            }
            // Die Mail nennt den ersten Tag, an dem wirklich etwas war, nicht den Anfang des Suchfensters.
            LocalDate erster = von;
            while (erster.isBefore(gestern) && jeGeraet(shopId, anfang(erster), anfang(erster.plusDays(1))).isEmpty()) {
                erster = erster.plusDays(1);
            }
            LocalDate ab = erster;
            return GuthabenTx.Ergebnis.von(laeden.findById(shopId).map(s -> new Post(s.getEmail(), LadenNameMail.fuer(s),
                    ab, vorher, geraete)));
        });
        if (post.isEmpty()) return false;
        Post p = post.get();
        boolean raus = false;
        try {
            raus = mail.sendGuthabenAuffaelligMail(p.an(), p.laden(), p.von(), gestern, p.geraete());
        } finally {
            if (!raus) {
                tx.schreiben(() -> GuthabenTx.Ergebnis.von(laeden.guthabenMailZurueck(shopId, p.vorher())));
            }
        }
        return raus;
    }

    private static Instant anfang(LocalDate tag) { return tag.atStartOfDay(GuthabenRegeln.ZONE).toInstant(); }
}
