package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.PointsRounding;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.NoSuchElementException;

@Service
public class CardService {

    private final CardRepository cardRepo;

    public CardService(CardRepository cardRepo) {
        this.cardRepo = cardRepo;
    }

    @Transactional
    public Card create(Shop shop, String name, String description,
                       int rewardThreshold, String rewardText) {
        if (rewardThreshold < 1 || rewardThreshold > 100) {
            throw new IllegalArgumentException("Stempel-Anzahl muss zwischen 1 und 100 liegen");
        }
        return cardRepo.save(Card.create(shop, name, description, rewardThreshold, rewardText));
    }

    @Transactional
    public Card createPoints(Shop shop, String name, String description,
                             int pointsPerEuroX100, PointsRounding rounding) {
        if (pointsPerEuroX100 < 1 || pointsPerEuroX100 > PointsMath.MAX_POINTS_PER_EURO_X100) {
            throw new IllegalArgumentException(
                    "Kurs muss zwischen 1 und " + PointsMath.MAX_POINTS_PER_EURO_X100 + " liegen");
        }
        return cardRepo.save(Card.createPoints(shop, name, description,
                pointsPerEuroX100, rounding));
    }

    /** Mitgliedskarte: kein Stempel, keine Praemie, nur Ausweis und Besuche. */
    @Transactional
    public Card createMember(Shop shop, String name, String description) {
        return cardRepo.save(Card.createMember(shop, name, description));
    }

    /** 10er-Karte: groesse Besuche je Paket, einheit z. B. "Kurse" (leer = Besuche). */
    @Transactional
    public Card createPackage(Shop shop, String name, String description, Integer groesse, String einheit) {
        PaketService.Einstellung e = PaketService.pruefe(groesse, einheit);
        return cardRepo.save(Card.createPackage(shop, name, description, e.groesse(), e.einheit()));
    }

    @Transactional
    public Card save(Card card) {
        return cardRepo.save(card);
    }

    public List<Card> getByShop(Shop shop) {
        return cardRepo.findByShopAndActiveTrue(shop);
    }

    public Card getById(String id) {
        return cardRepo.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Karte nicht gefunden: " + id));
    }

    public Card getByIdAndShop(String id, Shop shop) {
        Card card = getById(id);
        if (!card.getShop().getId().equals(shop.getId())) {
            throw new IllegalArgumentException("Karte gehoert nicht zu diesem Shop");
        }
        return card;
    }

    // Wallet-Paesse der Kunden als ungueltig markieren. Optional nur fuer
    // Tests, die den Dienst von Hand bauen.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.wallet.WalletEntwertung entwertung;

    void entwertung(com.example.stemplekarte.wallet.WalletEntwertung e) { this.entwertung = e; }

    // Optional wie oben.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private GuthabenService guthaben;

    /**
     * "Karte loeschen" im Dashboard. Endgueltig: es gibt keinen Weg zurueck,
     * stempeln geht nicht mehr. Die Paesse der Kunden werden ungueltig
     * (WalletEntwertung) - vorher lagen sie unveraendert in der Wallet.
     * Ein zweiter Aufruf fuer eine schon deaktivierte Karte pusht nicht noch
     * einmal.
     */
    @Transactional
    public void deactivate(String cardId, Shop shop) {
        Card card = getByIdAndShop(cardId, shop);
        if (!card.isActive()) return;
        // Mit offenem Kundengeld bleibt die Karte. Haelt bis zum Commit die
        // Sperre auf dem Laden, sonst rutschte eine Aufladung dazwischen.
        if (card.isBalance() && guthaben != null) guthaben.pruefeOhneGuthaben(card);
        card.setActive(false);
        cardRepo.save(card);
        if (entwertung != null) entwertung.karteDeaktiviert(card);
    }
}