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
        return html(lang, titel, text, shop, erfolg, extra, false);
    }

    /**
     * Wie oben. feier = Karte voll oder Praemie eingeloest: statt Haken ein
     * Partyzeichen und kurz Konfetti (reines CSS, ohne Skript; faellt bei
     * "weniger Bewegung" im Handy weg).
     */
    static String html(String lang, String titel, String text, Shop shop, boolean erfolg, String extra,
                       boolean feier) {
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
        String zeichen = feier ? "🎉" : erfolg ? "✓" : "!";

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
                        .bald {
                            display: inline-block; margin-top: 18px;
                            padding: 10px 18px; border-radius: 999px;
                            background: white; color: %s;
                            font-size: 16px; font-weight: 700; line-height: 1.3;
                            animation: pop 0.35s ease-out 0.2s both;
                        }
                        %s
                        @media (prefers-reduced-motion: reduce) {
                            .zeichen, .bald { animation: none; }
                            .konfetti { display: none; }
                        }
                    </style>
                </head>
                <body>
                    %s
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
                """.formatted(Texts.htmlAttrs(lang), LandingController.escapeHtml(titel), bg, bg, bg,
                feier ? KONFETTI_CSS : "", feier ? KONFETTI_HTML : "", logo, zeichen,
                LandingController.escapeHtml(titel), LandingController.escapeHtml(text), extra, ladenName);
    }

    /** Bunte Schnipsel, die einmal von oben durchs Bild fallen. */
    private static final int SCHNIPSEL = 28;
    private static final String[] FARBEN = {"#ffffff", "#ffd54a", "#ff7a7a", "#7ad3ff", "#9be59b", "#ffb3ec"};
    static final String KONFETTI_HTML;
    static final String KONFETTI_CSS;

    static {
        StringBuilder html = new StringBuilder("<div class='konfetti' aria-hidden='true'>");
        StringBuilder css = new StringBuilder("""
                .konfetti { position: fixed; inset: 0; pointer-events: none; overflow: hidden; }
                .konfetti i {
                    position: absolute; top: -20px; width: 9px; height: 15px; border-radius: 2px;
                    opacity: 0; animation: fallen 2.8s cubic-bezier(.25,.6,.5,1) forwards;
                }
                @keyframes fallen {
                    0%   { opacity: 1; transform: translate3d(0, 0, 0) rotate(0deg); }
                    85%  { opacity: 1; }
                    100% { opacity: 0; transform: translate3d(var(--x), 110vh, 0) rotate(var(--r)); }
                }
                """);
        // Feste Streuung statt Zufall: jede Seite sieht gleich aus, Tests bleiben stabil.
        for (int i = 0; i < SCHNIPSEL; i++) {
            html.append("<i></i>");
            int links = (i * 37 + 7) % 100;
            int x = ((i * 53) % 120) - 60;
            int r = 360 + (i * 97) % 540;
            int verzug = (i * 71) % 700;
            int dauer = 2200 + (i * 131) % 1200;
            css.append(".konfetti i:nth-child(").append(i + 1).append(") { left: ").append(links)
                    .append("%; --x: ").append(x).append("px; --r: ").append(i % 2 == 0 ? r : -r)
                    .append("deg; background: ").append(FARBEN[i % FARBEN.length])
                    .append("; animation-delay: ").append(verzug).append("ms; animation-duration: ")
                    .append(dauer).append("ms;")
                    .append(i % 3 == 0 ? " width: 10px; height: 10px; border-radius: 50%;" : "")
                    .append(" }\n");
        }
        KONFETTI_HTML = html.append("</div>").toString();
        KONFETTI_CSS = css.toString();
    }
}
