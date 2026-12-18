package com.example.stemplekarte.controller;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Welche Browser-Kennungen als eingebauter Browser (In-App) gelten. Vorher
 * nur Instagram, Facebook, WhatsApp und Android-WebView; TikTok, Snapchat,
 * LinkedIn, LINE und Twitter/X fehlten (Fable-Pruefung 12.12.). Normale
 * Browser duerfen den Hinweis nie bekommen, sonst verschwindet dort
 * "Weiter mit Google".
 */
class InAppErkennungTest {

    private static final String[] IN_APP = {
            // TikTok iOS
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 musical_ly_34.1.0 JsSdk/2.0 NetType/WIFI Channel/App Store ByteLocale/de Region/DE BytedanceWebview/d8a21c6",
            // TikTok Android
            "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/AP1A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/122.0.0.0 Mobile Safari/537.36 trill_340103 JsSdk/1.0 NetType/WIFI BytedanceWebview/d8a21c6",
            // Snapchat iOS
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 Snapchat/13.1.0.36 (like Safari/8617.2.4.10.8, panda)",
            // LinkedIn iOS
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 [LinkedInApp]/9.29.6",
            // LINE iOS
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 Safari Line/14.3.0",
            // Twitter/X iOS
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 Twitter for iPhone/10.34",
            // Instagram, Facebook, WhatsApp wie bisher
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 Instagram 325.0.0.0 (iPhone14,5; iOS 17_4; de_DE)",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/21E219 [FBAN/FBIOS;FBAV/455.0.0.38.104]",
            "Mozilla/5.0 (Linux; Android 13; SM-A536B; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/122.0.0.0 Mobile Safari/537.36 WhatsApp/2.24.5.76",
    };

    private static final String[] NORMAL = {
            // Chrome Android
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            // Samsung Internet
            "Mozilla/5.0 (Linux; Android 14; SM-S921B) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/25.0 Chrome/121.0.0.0 Mobile Safari/537.36",
            // Safari iPhone
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1",
            // Chrome iPhone
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/131.0.6778.73 Mobile/15E148 Safari/604.1",
            // Firefox Android
            "Mozilla/5.0 (Android 14; Mobile; rv:133.0) Gecko/133.0 Firefox/133.0",
            // Rechner
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15",
    };

    @Test
    void eingebauteBrowser_werdenErkannt() {
        for (String ua : IN_APP) assertThat(LandingController.istInApp(ua)).as(ua).isTrue();
    }

    @Test
    void normaleBrowser_nie() {
        for (String ua : NORMAL) assertThat(LandingController.istInApp(ua)).as(ua).isFalse();
        assertThat(LandingController.istInApp(null)).isFalse();
    }

    @Test
    void skriptNutztDasselbeMuster() {
        assertThat(LandingController.inAppHinweis("de"))
                .contains("/" + LandingController.IN_APP_MUSTER + "/.test(ua)")
                .contains("/" + LandingController.ANDROID_WEBVIEW + "/.test(ua)");
    }

    @Test
    void operaAufDemIphone_wirdErkannt_safariNicht() {
        String opera = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 "
                + "(KHTML, like Gecko) Version/18.0 OPT/5.2.0 Mobile/15E148 Safari/604.1";
        String alt = "Mozilla/5.0 (iPhone; CPU iPhone OS 12_0 like Mac OS X) AppleWebKit/605.1.15 "
                + "(KHTML, like Gecko) OPiOS/16.0.14 Mobile/15E148 Safari/9537.53";
        String safari = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 "
                + "(KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1";
        org.assertj.core.api.Assertions.assertThat(WalletKnopf.istOperaIos(opera)).isTrue();
        org.assertj.core.api.Assertions.assertThat(WalletKnopf.istOperaIos(alt)).isTrue();
        org.assertj.core.api.Assertions.assertThat(WalletKnopf.istOperaIos(safari)).isFalse();
        // Hinweis steht versteckt auf jeder Kundenseite, das Skript kennt das Muster
        org.assertj.core.api.Assertions.assertThat(LandingController.inAppHinweis("de"))
                .contains("id='opera-ios'").contains("id='opera-link'").contains("clipboard.writeText")
                .contains("OPT\\/").doesNotContain("x-safari");
        // Apostroph im englischen Text bricht den JS-String nicht auf
        org.assertj.core.api.Assertions.assertThat(LandingController.inAppHinweis("en")).contains("Copy link for Safari");
        org.assertj.core.api.Assertions.assertThat(LandingController.jsText("can't </script>"))
                .isEqualTo("can\\'t \\u003c/script>");
    }
}
