package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CardRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.wallet.CloudinaryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Raeumt unbeschnittene Originalbilder bei Cloudinary weg, auf die nichts mehr
 * zeigt. Faellt ein Original weg (controller.BildOriginal), ist danach seine
 * Adresse vergessen - die Datei bliebe sonst fuer immer liegen, auch nach dem
 * Loeschen des Ladens (LadenLoeschung kennt nur gespeicherte Adressen).
 */
@Component
public class OriginalBilder {

    private static final Logger log = LoggerFactory.getLogger(OriginalBilder.class);

    private static final String ORDNER = "stampit/originals/";

    /** Namensanfaenge der Originale, dahinter die ID des Ladens oder der Karte (siehe die Uploads). */
    private static final List<String> NAMEN = List.of("logo-orig-", "hero-orig-", "strip-orig-", "stamp-orig-");

    private final ShopRepository shops;
    private final CardRepository karten;
    private final CloudinaryService cloudinary;

    public OriginalBilder(ShopRepository shops, CardRepository karten, CloudinaryService cloudinary) {
        this.shops = shops;
        this.karten = karten;
        this.cloudinary = cloudinary;
    }

    /**
     * NACH dem Speichern aufrufen, mit der Adresse, die vorher gespeichert war.
     * Loescht die Datei nur, wenn weder der Laden noch eine seiner Karten sie
     * noch braucht (die Einrichtung uebernimmt das Original des Ladens auf die
     * Karte). In einer Transaktion erst nach dem Commit.
     *
     * Wirft nie: das Speichern ist schon durch. Was liegen bleibt, raeumt
     * spaetestens das Loeschen des Ladens weg ({@link #moegliche}).
     */
    public void aufraeumen(Shop laden, String frueher) {
        try {
            String datei = CloudinaryService.publicIdAus(frueher);
            if (datei == null || !datei.startsWith(ORDNER)) return;
            Shop shop = shops.findById(laden.getId()).orElse(laden);
            List<Card> alle = karten.findByShop(shop);
            if (!LadenLoeschung.gehoertZu(frueher, shop, alle)) return;
            // Dateiname statt Adresse vergleichen: ein neuer Upload unter
            // demselben Namen aendert nur die Versionsnummer in der Adresse.
            for (String url : LadenLoeschung.bilderVon(shop, alle)) {
                if (datei.equals(CloudinaryService.publicIdAus(url))) return;
            }
            nachCommit(() -> cloudinary.loesche(frueher));
        } catch (RuntimeException e) {
            log.warn("Altes Original nicht aufgeraeumt ({}): {}", frueher, e.getMessage());
        }
    }

    private static void nachCommit(Runnable arbeit) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            arbeit.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { arbeit.run(); }
        });
    }

    /**
     * Beim Loeschen eines Ladens: alle Originale, die es unter den festen Namen
     * geben KOENNTE und die nicht schon in bekannte stehen. Faengt Dateien, deren
     * Adresse vergessen ist (aeltere Uploads, Cloudinary war beim Aufraeumen
     * nicht da). Gibt es eine Datei nicht, zaehlt das beim Loeschen als erledigt.
     *
     * @return Kennungen bei Cloudinary (stampit/originals/...) fuer CloudinaryService#loescheDatei
     */
    static List<String> moegliche(Shop shop, List<Card> karten, List<String> bekannte) {
        Set<String> schonDabei = new LinkedHashSet<>();
        for (String url : bekannte) schonDabei.add(CloudinaryService.publicIdAus(url));
        List<String> ids = new ArrayList<>();
        ids.add(shop.getId());
        for (Card c : karten) ids.add(c.getId());
        List<String> out = new ArrayList<>();
        for (String id : ids) {
            for (String name : NAMEN) {
                // Einen Streifen gibt es nur an der Karte.
                if (name.startsWith("strip") && id.equals(shop.getId())) continue;
                String datei = ORDNER + name + id;
                if (!schonDabei.contains(datei)) out.add(datei);
            }
        }
        return out;
    }
}
