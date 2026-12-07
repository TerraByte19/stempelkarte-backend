package com.example.stemplekarte.service;

import com.example.stemplekarte.model.BetreiberHinweis;
import com.example.stemplekarte.repository.BetreiberHinweisRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.NoSuchElementException;

/**
 * Hinweise an den Betreiber (Zahlungs-Ereignisse). Einzige Stelle, ueber die
 * ein Betreiber-Hinweis entsteht: er wird immer gespeichert und steht im
 * Admin-Panel. Eine Mail geht nur raus, wenn BETREIBER_MAIL gesetzt ist.
 *
 * <p>melden() wirft nie. Aufgerufen wird es von ZahlungService nach der
 * Antwort an Stripe, auf einem eigenen Thread und nach dem Ende der
 * Buchungs-Transaktion (ZahlungBuchung). Es gibt also keine umgebende
 * Transaktion, die ein Fehler hier als rollback-only markieren koennte;
 * save() laeuft in seiner eigenen. Ein Fehler beim Speichern wird nur
 * geloggt - die Verarbeitung der Stripe-Meldung ist dann laengst fertig.
 */
@Service
public class BetreiberHinweisService {

    private static final Logger log = LoggerFactory.getLogger(BetreiberHinweisService.class);

    private final BetreiberHinweisRepository hinweise;
    private final EmailService mail;
    private final String betreiberMail;

    public BetreiberHinweisService(BetreiberHinweisRepository hinweise, EmailService mail,
                                   @Value("${stempelkarte.stripe.betreiber-mail:}") String betreiberMail) {
        this.hinweise = hinweise;
        this.mail = mail;
        this.betreiberMail = betreiberMail == null ? "" : betreiberMail.strip();
    }

    /** Speichert den Hinweis und schickt ihn, falls BETREIBER_MAIL gesetzt ist, per Mail. */
    public void melden(String art, String shopId, String shopName, String betreff, String text) {
        try {
            hinweise.save(BetreiberHinweis.create(art, shopId, shopName, betreff, text));
        } catch (RuntimeException e) {
            log.warn("[HINWEIS] Betreiber-Hinweis '{}' zu Laden {} nicht gespeichert: {}",
                    betreff, shopId, e.getMessage());
        }
        if (betreiberMail.isEmpty()) return;
        try {
            mail.sendBetreiberHinweis(betreiberMail, betreff, text);
        } catch (RuntimeException e) {
            log.warn("[HINWEIS] Betreiber-Mail '{}' nicht verschickt: {}", betreff, e.getMessage());
        }
    }

    /** Die neuesten 100, neueste zuerst. Ohne archivierte Laeden (Shop.archiviertAm). */
    public List<BetreiberHinweis> letzte() {
        return hinweise.sichtbareNeuesteZuerst(org.springframework.data.domain.PageRequest.of(0, 100));
    }

    /** Ungelesene ohne archivierte Laeden - die Zahl im Admin-Panel. */
    public long ungelesen() {
        return hinweise.zaehleSichtbareUngelesene();
    }

    @Transactional
    public void gelesen(String id) {
        BetreiberHinweis h = hinweise.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Hinweis nicht gefunden"));
        if (h.isGelesen()) return;
        h.setGelesen(true);
        hinweise.save(h);
    }

    /**
     * Markiert alle sichtbaren ungelesenen als gelesen und gibt ihre Anzahl
     * zurueck. Die eines archivierten Ladens bleiben ungelesen: der Betreiber
     * hat sie nie gesehen, nach dem Zurueckholen stehen sie wieder offen da.
     */
    @Transactional
    public int alleGelesen() {
        List<BetreiberHinweis> offen = hinweise.sichtbareUngelesene();
        offen.forEach(h -> h.setGelesen(true));
        hinweise.saveAll(offen);
        return offen.size();
    }
}
