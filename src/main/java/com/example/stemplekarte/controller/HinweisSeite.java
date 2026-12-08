package com.example.stemplekarte.controller;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.Shop;

/**
 * Kleine Hinweisseite fuer Kunden: ein Zeichen, eine Ueberschrift, ein Satz.
 * Zuerst fuer das NFC-Tippen gebaut (NfcController), jetzt auch fuer
 * "Karte nicht gefunden" auf der Kundenadresse (LandingController) - beide
 * Seiten sehen damit gleich aus und kennen dieselben Sprachen samt RTL.
 *
 * <p>Ohne Laden (unbekannte Karte, unbekannter Token) in der Standardfarbe.
 */
final class HinweisSeite {

    private HinweisSeite() {}

    /**
     * @param titel  schon uebersetzt
     * @param text   schon uebersetzt, wird hier escaped
     * @param extra  fertiges HTML unter dem Text (z.B. ein Knopf), sonst ""
     */
    static String html(String lang, String titel, String text, Shop shop, boolean erfolg, String extra) {
        // Die Ladenfarbe landet roh in einer CSS-Regel. Sie wird nirgends
        // geprueft, wenn der Laden sie setzt - "red;}body{opacity:0" reicht,
        // um die Seite seiner Kunden umzubauen. safeCssColor haelt das ab und
        // steht schon auf der Kartenseite (KartenseiteEscapingTest).
        String bg = LandingController.safeCssColor(
                shop != null ? shop.getColorBackground() : null);
        String ladenName = shop != null ? LandingController.escapeHtml(shop.getName()) : "";
        String logo = shop != null && shop.getLogoUrl() != null && !shop.getLogoUrl().isBlank()
                ? "<img class='logo' src='" + LandingController.escapeHtml(shop.getLogoUrl()) + "' alt=''>"
                : "";
        String zeichen = erfolg ? "✓" : "!";

        return """
                <!DOCTYPE html>
                <html%s>
                <head>
                    <meta charset="UTF-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <title>%s</title>
                    <style>
                        * { margin: 0; padding: 0; box-sizing: border-box; }
                        body {
                            font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
                            background: %s;
                            min-height: 100vh;
                            display: flex;
                            align-items: center;
                            justify-content: center;
                            padding: 24px;
                            color: white;
                            text-align: center;
                        }
                        .box { max-width: 340px; width: 100%%; }
                        .zeichen {
                            width: 96px; height: 96px;
                            margin: 0 auto 24px;
                            border-radius: 50%%;
                            background: rgba(255,255,255,0.18);
                            display: flex; align-items: center; justify-content: center;
                            font-size: 52px; line-height: 1;
                            animation: pop 0.35s ease-out;
                        }
                        @keyframes pop {
                            from { transform: scale(0.4); opacity: 0; }
                            to   { transform: scale(1);   opacity: 1; }
                        }
                        h1 { font-size: 26px; font-weight: 600; margin-bottom: 10px; }
                        p  { font-size: 16px; opacity: 0.85; line-height: 1.45; }
                        .logo {
                            width: 44px; height: 44px; border-radius: 10px;
                            object-fit: cover; margin-bottom: 14px;
                            background: rgba(255,255,255,0.2);
                        }
                        .laden { font-size: 14px; opacity: 0.7; margin-top: 28px; }
                        .knopf {
                            display: inline-block; margin-top: 22px;
                            padding: 13px 26px; border-radius: 12px;
                            background: white; color: %s;
                            font-size: 16px; font-weight: 600; text-decoration: none;
                        }
                    </style>
                </head>
                <body>
                    <div class="box">
                        %s
                        <div class="zeichen">%s</div>
                        <h1>%s</h1>
                        <p>%s</p>
                        %s
                        <div class="laden">%s</div>
                    </div>
                </body>
                </html>
                """.formatted(Texts.htmlAttrs(lang), LandingController.escapeHtml(titel), bg, bg, logo, zeichen,
                LandingController.escapeHtml(titel), LandingController.escapeHtml(text), extra, ladenName);
    }
}
