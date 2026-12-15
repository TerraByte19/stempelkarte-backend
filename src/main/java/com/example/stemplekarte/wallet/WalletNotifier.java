package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.service.CardEventHub;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Die drei Wege, auf denen eine Aenderung beim Kunden ankommt: SSE an die
 * offene Kartenseite, stiller APNs-Push ans iPhone, direktes Update des
 * Google-Loyalty-Objekts.
 *
 * Lag zweimal inline im ScanController. Mit den vier Punkte-Endpunkten
 * waeren daraus sechs Kopien geworden.
 *
 * Die Regel, die hier zusammengehalten wird: ein fehlgeschlagener Push
 * bricht den Vorgang NIE ab. Der Stempel beziehungsweise die Buchung ist zu
 * dem Zeitpunkt bereits gesetzt - eine durchschlagende Ausnahme meldete dem
 * Personal einen Fehler fuer etwas, das stattgefunden hat, und provoziert
 * die doppelte Buchung.
 */
@Component
public class WalletNotifier implements com.example.stemplekarte.service.GuthabenMeldung {

    private static final Logger log = LoggerFactory.getLogger(WalletNotifier.class);

    private final CardEventHub cardEventHub;
    private final ApnsPushService apnsPushService;
    private final GoogleWalletService googleWalletService;

    public WalletNotifier(CardEventHub cardEventHub,
                          ApnsPushService apnsPushService,
                          GoogleWalletService googleWalletService) {
        this.cardEventHub = cardEventHub;
        this.apnsPushService = apnsPushService;
        this.googleWalletService = googleWalletService;
    }

    /** Nach jeder Stempelaenderung (Scan, Einloesen, Reset). */
    public void nachStempelAenderung(CustomerCard cc) {
        nachStempelAenderung(cc, GoogleWalletService.Meldung.KEINE);
    }

    /**
     * Wie oben, dazu eine eigene Google-Mitteilung (Apple meldet ueber das
     * changeMessage im Pass von selbst).
     */
    public void nachStempelAenderung(CustomerCard cc, GoogleWalletService.Meldung meldung) {
        sicher("SSE-Push", () -> cardEventHub.publishStamps(
                cc.getId(), cc.getStamps(), cc.getTotalRewards(),
                cc.getCard().getRewardThreshold()));
        walletWege(cc.getId(), meldung);
    }

    /**
     * Nach jeder Punktebuchung. zielName darf null sein (leerer Katalog).
     *
     * Nimmt bewusst nur die ID, nicht die Entity: alle drei Wege brauchen von
     * der Karte nichts weiter, und der Aufrufer sitzt ausserhalb der
     * Transaktion. Eine CustomerCard hier zu verlangen hiesse, einen
     * Lazy-Proxy ueber die geschlossene Session zu tragen.
     */
    public void nachPunkteAenderung(String customerCardId, long pointsX100,
                                    String zielName, long fehlendX100) {
        sicher("SSE-Push", () -> cardEventHub.publishPoints(
                customerCardId, pointsX100, zielName, fehlendX100));
        walletWege(customerCardId, GoogleWalletService.Meldung.PUNKTE);
    }

    /**
     * Nach jeder Guthaben-Buchung, erst nach dem Commit (GuthabenTx). Beim
     * Einloesen eines Gutscheins entsteht die Karte gerade erst: es gibt noch
     * keinen Pass, also auch nichts zu pushen.
     *
     * Apple bekommt genau einen stillen Push, den Text macht das changeMessage
     * im neuen Pass. Google braucht den Text von hier.
     */
    @Override
    public void nachGuthabenAenderung(Aenderung a) {
        sicher("SSE-Push", () -> cardEventHub.publishBalance(a.customerCardId(), a.standCents()));
        if (a.art() == com.example.stemplekarte.model.GuthabenArt.GUTSCHEIN) return;
        sicher("APNs Push", () -> apnsPushService.notifyUpdate(a.customerCardId()));
        sicher("Google Wallet Update", () -> googleWalletService.notifyGuthaben(a));
    }

    private void walletWege(String customerCardId, GoogleWalletService.Meldung meldung) {
        sicher("APNs Push", () -> apnsPushService.notifyUpdate(customerCardId));
        if (meldung == GoogleWalletService.Meldung.KEINE) {
            sicher("Google Wallet Update", () -> googleWalletService.notifyUpdate(customerCardId));
        } else {
            sicher("Google Wallet Update", () -> googleWalletService.notifyUpdate(customerCardId, meldung));
        }
    }

    /**
     * Willkommensgeschenk eingeloest. Apple meldet es ueber das
     * changeMessage im neuen Pass, Google braucht wie bei "Karte voll" einen
     * eigenen Aufruf.
     */
    public void nachFreischaltung(CustomerCard cc) {
        nachStempelAenderung(cc);
        sicher("Google Wallet 'Freigeschaltet'",
                () -> googleWalletService.notifyFreigeschaltet(cc.getId()));
    }

    /** Zusaetzliche "Karte voll"-Meldung. Apple bekommt sie ueber das
     *  changeMessage im Pass, Google braucht den expliziten Aufruf. */
    public void googleKarteVoll(String customerCardId, String text) {
        sicher("Google Wallet 'Karte voll'",
                () -> googleWalletService.notifyCardFull(customerCardId, text));
    }

    private void sicher(String was, Runnable arbeit) {
        try {
            arbeit.run();
        } catch (Exception e) {
            // Nur die Fehlerart: hier ist die Kartenart nicht bekannt, und der
            // Text koennte bei einer Guthabenkarte Privates enthalten. Genaueres
            // loggen die Dienste selbst.
            log.warn("{} fehlgeschlagen (nicht kritisch): {}", was, e.getClass().getSimpleName());
        }
    }
}
