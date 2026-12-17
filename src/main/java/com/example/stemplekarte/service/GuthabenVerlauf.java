package com.example.stemplekarte.service;

import com.example.stemplekarte.model.GuthabenEreignis;
import com.example.stemplekarte.model.GuthabenEreignisArt;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.GuthabenEreignisRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Was der Inhaber neben den Buchungen sehen muss: neue Codes, gezeigte
 * Kartenlinks, ersetzte Karten, abgemeldete Geraete, bis 17.12.2026 auch
 * geaenderte Tagesgrenzen.
 *
 * merke laeuft in der Transaktion des Vorgangs: ohne Eintrag kein neuer Code
 * und kein Link.
 */
@Component
public class GuthabenVerlauf {

    private final GuthabenEreignisRepository ereignisse;
    private final GuthabenTx tx;

    public GuthabenVerlauf(GuthabenEreignisRepository ereignisse, GuthabenTx tx) {
        this.ereignisse = ereignisse;
        this.tx = tx;
    }

    /**
     * von = Geraet oder "Dashboard". betragCents: Wert des Gutscheins oder Stand
     * der Karte in dem Moment. statusVorher, verschenktAm, gesperrtAm nur bei NEUER_CODE,
     * vorherCents und nachherCents nur bei den Grenzen, anzahl nur bei
     * GERAETE_ABGEMELDET.
     */
    public record Zeile(String id, Instant createdAt, String art, String von, String ortId, String gutscheinId,
                        String customerCardId, Long betragCents, String statusVorher, Instant verschenktAm,
                        Instant gesperrtAm, Long vorherCents, Long nachherCents, Integer anzahl, boolean idVerborgen) {
        static Zeile von(GuthabenEreignis e) {
            return new Zeile(e.getId(), e.getCreatedAt(), e.getArt().name(), e.getStaffLabel(), e.getOrtId(),
                    e.getGutscheinId(), e.getCustomerCardId(), e.getBetragCents(), e.getStatusVorher(),
                    e.getVerschenktAm(), e.getGesperrtAm(), e.getVorherCents(), e.getNachherCents(), e.getAnzahl(), false);
        }

        /** Support-Zugang: wie GuthabenService.BuchungZeile. */
        Zeile ohneId() {
            return new Zeile(id, createdAt, art, von, ortId, gutscheinId, null, betragCents, statusVorher, verschenktAm,
                    gesperrtAm, vorherCents, nachherCents, anzahl, true);
        }
    }

    public record Seite(List<Zeile> items, int page, int totalPages, long totalItems) {
        public Seite fuerSupport() {
            return new Seite(items.stream().map(Zeile::ohneId).toList(), page, totalPages, totalItems);
        }
    }

    /** Ein neuer Code fuer einen Gutschein. statusVorher VERSCHENKT oder GESPERRT: ein Kunde hatte ihn schon. */
    public record Neuausstellung(Instant am, String von, String statusVorher, Instant verschenktAm, Instant gesperrtAm) {}

    void merke(GuthabenEreignis e) { ereignisse.save(e); }

    public Seite seite(Shop shop, int seite) {
        return tx.lesen(() -> {
            Page<GuthabenEreignis> p = ereignisse.findByShopIdOrderByCreatedAtDescIdDesc(shop.getId(),
                    PageRequest.of(Math.max(0, seite), GuthabenService.SEITE));
            return new Seite(p.getContent().stream().map(Zeile::von).toList(), p.getNumber(), p.getTotalPages(),
                    p.getTotalElements());
        });
    }

    /** Je Gutschein, aelteste zuerst. Gutscheine ohne neuen Code fehlen. */
    Map<String, List<Neuausstellung>> neuausstellungen(Collection<String> gutscheinIds) {
        Map<String, List<Neuausstellung>> out = new HashMap<>();
        if (gutscheinIds.isEmpty()) return out;
        for (GuthabenEreignis e : ereignisse.findByGutscheinIdInAndArtOrderByCreatedAtAscIdAsc(gutscheinIds,
                GuthabenEreignisArt.NEUER_CODE)) {
            out.computeIfAbsent(e.getGutscheinId(), k -> new ArrayList<>()).add(new Neuausstellung(e.getCreatedAt(),
                    e.getStaffLabel(), e.getStatusVorher(), e.getVerschenktAm(), e.getGesperrtAm()));
        }
        return out;
    }
}
