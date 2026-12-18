package com.example.stemplekarte.controller;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.config.KundenLink;
import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.repository.AppleDeviceRepository;
import com.example.stemplekarte.wallet.GoogleWalletService;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Knopf "Zu Apple/Google Wallet hinzufuegen" auf der Seite nach einem Stempel
 * (Selbst-Scan, NFC). Laeden ohne Anmeldung: der Kunde bekommt Stempel, auch
 * wenn er die Karte nie in die Wallet geholt hat - dann sieht er sie nirgends.
 * Der Stempel kommt trotzdem, darunter steht der Knopf.
 *
 * <p>In der Wallet heisst: Apple - ein iPhone hat sich fuer diese Karte
 * angemeldet (das passiert nur, wenn sie wirklich in der Wallet liegt).
 * Google - hat Google gemeldet, dass er gespeichert (oder wieder geloescht)
 * hat (googleGespeichert, wallet.GoogleRueckmeldung), gilt das. Sonst wie
 * frueher: der Kunde hat "Zu Google Wallet" gedrueckt (googleGeholt); null =
 * Karte von vor diesem Merker, zaehlt als drin. Auf Android fragt der Knopf
 * vorher Google selbst (hasUsers) - das gilt vor allem anderen.
 */
@Component
public class WalletKnopf {

    private final AppleDeviceRepository appleGeraete;
    private final GoogleWalletService google;
    private final AppProperties props;

    public WalletKnopf(AppleDeviceRepository appleGeraete, GoogleWalletService google, AppProperties props) {
        this.appleGeraete = appleGeraete;
        this.google = google;
        this.props = props;
    }

    /**
     * Liegt die Karte (vermutlich) in der Wallet dieses Handys?
     * iPhone: nur die Anmeldung zaehlt - sicher, und nimmt der Kunde die Karte
     * raus, meldet sich das iPhone ab. Android: Googles Rueckmeldung, ohne
     * die der Google-Merker (null = Altkarte, zaehlt als drin). Unbekanntes
     * Geraet: eins von beiden.
     */
    public boolean inWallet(CustomerCard cc, String userAgent) {
        boolean google = cc.getGoogleGespeichert() != null
                ? cc.getGoogleGespeichert()
                : cc.getGoogleGeholt() == null || cc.getGoogleGeholt();
        if (istIphone(userAgent)) return appleAngemeldet(cc);
        if (istAndroid(userAgent)) return googleJetzt(cc).orElse(google);
        return google || appleAngemeldet(cc);
    }

    /**
     * Android: Google selbst fragen (hasUsers), hoechstens FRAGEN_MS lang -
     * die Stempelseite soll nicht an Google haengen. Keine Antwort = leer,
     * dann gilt Rueckmeldung bzw. Merker wie bisher.
     */
    private java.util.Optional<Boolean> googleJetzt(CustomerCard cc) {
        java.util.concurrent.Future<java.util.Optional<Boolean>> f = FRAGEN.submit(() -> google.hatNutzer(cc));
        try {
            java.util.Optional<Boolean> r = f.get(FRAGEN_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
            return r != null ? r : java.util.Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            f.cancel(true);
            return java.util.Optional.empty();
        } catch (Exception e) {
            f.cancel(true);
            return java.util.Optional.empty();
        }
    }

    static final long FRAGEN_MS = 2500;
    private static final java.util.concurrent.ExecutorService FRAGEN =
            java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();

    private boolean appleAngemeldet(CustomerCard cc) {
        return !appleGeraete.findSerialsMitGeraet(List.of(cc.getId())).isEmpty();
    }

    static boolean istIphone(String ua) {
        return ua != null && (ua.contains("iPhone") || ua.contains("iPad") || ua.contains("iPod"));
    }

    static boolean istOperaIos(String ua) {
        return ua != null && java.util.regex.Pattern.compile(LandingController.OPERA_IOS).matcher(ua).find();
    }

    static boolean istAndroid(String ua) {
        return ua != null && ua.contains("Android");
    }

    /**
     * Fertiges HTML fuer HinweisSeite (extra), "" wenn die Karte schon in der
     * Wallet liegt. Ein Knopf passend zum Handy: iPhone Apple, Android Google,
     * sonst zur Kartenseite (dort stehen beide).
     */
    public String html(CustomerCard cc, String lang, String userAgent) {
        if (cc == null || inWallet(cc, userAgent)) return "";
        String customerId = cc.getCustomer().getId();
        String cardId = cc.getCard().getId();
        String ua = userAgent != null ? userAgent : "";
        String link;
        String text;
        String vorweg = "";
        if (istIphone(ua)) {
            link = props.baseUrl() + "/api/customer/" + customerId + "/card/" + cardId + "/apple-pass";
            text = Texts.t(lang, "card.apple");
            // Opera oeffnet keine .pkpass und kein x-safari-https: Link kopieren.
            if (istOperaIos(ua)) {
                vorweg = LandingController.operaHinweis(lang, true)
                        + "<script>" + LandingController.operaKopieren(lang) + "</script>";
            }
        } else if (istAndroid(ua) && google.istBereit()) {
            link = GoogleWalletService.holLink(props.baseUrl(), customerId, cardId);
            text = Texts.t(lang, "card.google");
        } else {
            link = KundenLink.kartenseite(props.baseUrl(), customerId, cardId);
            text = Texts.t(lang, "selbst.wallet_karte");
        }
        return vorweg + "<p class='wallet-hinweis' dir='auto'>" + LandingController.escapeHtml(Texts.t(lang, "selbst.wallet_hinweis"))
                + "</p><a class='knopf' href='" + LandingController.escapeHtml(link) + "'>"
                + LandingController.escapeHtml(text) + "</a>";
    }
}
