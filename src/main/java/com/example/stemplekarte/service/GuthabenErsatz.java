package com.example.stemplekarte.service;

import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.GuthabenEreignis;
import com.example.stemplekarte.model.GuthabenErsetzung;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.GuthabenBuchungRepository;
import com.example.stemplekarte.repository.GuthabenEreignisRepository;
import com.example.stemplekarte.repository.GuthabenErsetzungRepository;
import com.example.stemplekarte.repository.GuthabenKontoRepository;
import com.example.stemplekarte.repository.GutscheinRepository;
import com.example.stemplekarte.wallet.WalletEntwertung;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.NoSuchElementException;

/**
 * Karte verloren, gestohlen oder als Screenshot im Umlauf: der Inhaber gibt
 * eine neue aus. Stand, Gueltigkeit, Nachricht und Verlauf bleiben, alles
 * Alte ist sofort tot.
 *
 * Nur neue Codes reichen dafuer nicht. Apple und Google kennen die Karte unter
 * ihrer Kundenkarten-ID und holen sich den jeweils neuesten Stand: das alte
 * Handy bekaeme den neuen QR-Code gleich mit. Deshalb zieht das Konto auf eine
 * neue ID um, und die alte wird entwertet wie eine geloeschte Karte
 * (WalletEntwertung: Grabstein fuer Apple, leeres Objekt bei Google).
 *
 * Wer zur selben Zeit abbucht, kommt entweder vorher dran oder findet die
 * Karte nicht mehr: beide halten die Zeilensperre des Kontos, und danach gibt
 * es die alte ID nicht mehr.
 */
@Service
public class GuthabenErsatz {

    private static final Logger log = LoggerFactory.getLogger(GuthabenErsatz.class);
    static final String SCHON_ERSETZT = "Diese Karte wurde schon ersetzt. Bitte die Liste neu laden.";

    private final GuthabenService guthaben;
    private final GuthabenTx tx;
    private final GuthabenErsetzungRepository ersetzungen;
    private final GuthabenKontoRepository konten;
    private final GuthabenBuchungRepository buchungen;
    private final GutscheinRepository gutscheine;
    private final CustomerCardRepository kundenkarten;
    private final AppleDeviceRepository geraete;
    private final CardEventHub kartenseiten;
    private final WalletEntwertung entwertung;
    private final GuthabenEreignisRepository ereignisse;

    @Autowired(required = false)
    private WebhookService webhooks;

    public GuthabenErsatz(GuthabenService guthaben, GuthabenTx tx, GuthabenErsetzungRepository ersetzungen,
                          GuthabenKontoRepository konten, GuthabenBuchungRepository buchungen,
                          GutscheinRepository gutscheine, CustomerCardRepository kundenkarten,
                          AppleDeviceRepository geraete, CardEventHub kartenseiten, WalletEntwertung entwertung,
                          GuthabenEreignisRepository ereignisse) {
        this.guthaben = guthaben;
        this.tx = tx;
        this.ersetzungen = ersetzungen;
        this.konten = konten;
        this.buchungen = buchungen;
        this.gutscheine = gutscheine;
        this.kundenkarten = kundenkarten;
        this.geraete = geraete;
        this.kartenseiten = kartenseiten;
        this.entwertung = entwertung;
        this.ereignisse = ereignisse;
    }

    /** url ist der Zugang zum Geld: nur als QR-Code fuer den Kunden zeigen, nie loggen. */
    public record Ersetzt(String url, String customerCardId, long standCents) {
        @Override
        public String toString() { return "Ersetzt[karte=" + customerCardId + "]"; }
    }

    /**
     * Derselbe Schluessel noch einmal (Antwort ging verloren): dieselbe neue
     * Karte, es wird nichts zweimal ersetzt.
     */
    public Ersetzt ersetzen(Shop laden, String customerCardId, String idempotencyKey) {
        String key = GuthabenRegeln.pruefeKey(idempotencyKey);
        return tx.schreiben(() -> {
            Shop shop = guthaben.sperreLaden(laden.getId());
            GuthabenErsetzung schon = ersetzungen.findByShopIdAndIdempotenzKey(shop.getId(), key).orElse(null);
            if (schon != null) {
                if (!schon.getAlteKarte().equals(customerCardId)) throw GuthabenService.keyKonflikt();
                return GuthabenTx.Ergebnis.von(antwort(schon.getNeueKarte()));
            }
            if (ersetzungen.existsByShopIdAndAlteKarte(shop.getId(), customerCardId)) throw schonErsetzt();

            CustomerCard cc = kundenkarten.findById(customerCardId)
                    .filter(k -> k.getCard().isBalance() && k.getCard().getShop().getId().equals(shop.getId()))
                    .orElseThrow(GuthabenErsatz::nichtDa);
            konten.sperrePerId(customerCardId).orElseThrow(GuthabenErsatz::nichtDa);
            // Erst nach der Sperre lesen: eine Abbuchung davor zaehlt schon mit.
            long stand = konten.findById(customerCardId).orElseThrow(GuthabenErsatz::nichtDa).getStandCents();
            String kunde = cc.getCustomer().getId();
            String karte = cc.getCard().getId();
            // Nur als Vorlage fuer ID und Apple-Schluessel, wird nie gespeichert.
            CustomerCard neu = CustomerCard.create(cc.getCustomer(), cc.getCard());

            // Solange es die alte Karte noch gibt: daraus entsteht der Grabstein.
            if (!entwertung.vorLoeschen(List.of(cc)).contains(customerCardId)) {
                geraete.deleteBySerialNumber(customerCardId);
            }
            konten.umziehen(customerCardId, neu.getId(), GutscheinToken.neu(), GutscheinToken.neu());
            gutscheine.umziehen(customerCardId, neu.getId());
            kundenkarten.umziehen(customerCardId, neu.getId(), neu.getAuthToken(), guthaben.jetzt());
            buchungen.umziehen(customerCardId, neu.getId());
            ereignisse.umziehen(customerCardId, neu.getId());
            // Nur der Inhaber kommt hierher (/api/shop, nicht im Support-Zugang).
            ereignisse.save(GuthabenEreignis.ersetzt(shop.getId(), neu.getId(), stand, GutscheinService.DASHBOARD,
                    guthaben.jetzt()));
            ersetzungen.saveAndFlush(GuthabenErsetzung.neu(shop.getId(), customerCardId, neu.getId(), key,
                    guthaben.jetzt()));

            log.info("[GUTHABEN] Karte ersetzt laden={} alt={} neu={}", shop.getId(), customerCardId, neu.getId());
            if (webhooks != null) {
                webhooks.melde(shop, "balance.card_replaced", WebhookService.daten("customerId", kunde,
                        "cardId", karte, "previousCustomerCardId", customerCardId, "customerCardId", neu.getId()));
            }
            return new GuthabenTx.Ergebnis<>(antwort(neu.getId()), () -> kartenseiten.beende(customerCardId));
        });
    }

    private Ersetzt antwort(String customerCardId) {
        // Inzwischen noch einmal ersetzt oder geloescht: die Karte von damals gibt es nicht mehr.
        return konten.findById(customerCardId)
                .map(k -> new Ersetzt(guthaben.kartenseite(customerCardId), customerCardId, k.getStandCents()))
                .orElseThrow(GuthabenErsatz::schonErsetzt);
    }

    private static ResponseStatusException schonErsetzt() {
        return new ResponseStatusException(HttpStatus.CONFLICT, SCHON_ERSETZT);
    }

    private static NoSuchElementException nichtDa() { return new NoSuchElementException("Karte nicht gefunden"); }
}
