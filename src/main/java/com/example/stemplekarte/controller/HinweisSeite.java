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
        return html(lang, titel, text, shop, erfolg, extra, Feier.KEINE, false);
    }

    /** Besonderer Moment nach einem Stempel (Selbst-Scan). */
    enum Feier { KEINE, VOLL, EINGELOEST }

    /**
     * Wie oben, fuer die zwei grossen Momente nach dem Selbst-Scan:
     * VOLL = Pokal auf Gold, Konfetti von oben; EINGELOEST = ganze Seite gruen,
     * Geschenk, goldene Sterne aus der Mitte. bewegung = Konfetti/Sterne zeigen
     * (Schalter der Karte); bei "weniger Bewegung" am Handy faellt beides weg.
     */
    static String html(String lang, String titel, String text, Shop shop, boolean erfolg, String extra,
                       Feier feier, boolean bewegung) {
        // Die Ladenfarbe landet roh in einer CSS-Regel. Sie wird nirgends
        // geprueft, wenn der Laden sie setzt - "red;}body{opacity:0" reicht,
        // um die Seite seiner Kunden umzubauen. safeCssColor haelt das ab und
        // steht schon auf der Kartenseite (KartenseiteEscapingTest).
        String bg = feier == Feier.EINGELOEST ? GRUEN : LandingController.safeCssColor(
                shop != null ? shop.getColorBackground() : null);
        String ladenName = shop != null ? LandingController.escapeHtml(shop.getName()) : "";
        String logo = shop != null && shop.getLogoUrl() != null && !shop.getLogoUrl().isBlank()
                ? "<img class='logo' src='" + LandingController.escapeHtml(shop.getLogoUrl()) + "' alt=''>"
                : "";
        String zeichen = switch (feier) {
            case VOLL -> POKAL;
            case EINGELOEST -> GESCHENK;
            case KEINE -> erfolg ? "✓" : "!";
        };
        String zeichenKlasse = switch (feier) {
            case VOLL -> "zeichen gold";
            case EINGELOEST -> "zeichen weiss";
            case KEINE -> "zeichen";
        };
        // Texte des Ladens koennen in anderer Schrift stehen als die Seite
        // (deutscher Text auf arabischer Seite): Richtung aus dem Text. Nur
        // hier - feste Texte (NFC) beginnen teils mit der lateinischen Praemie
        // und stuenden mit "auto" verdreht.
        String richtung = feier == Feier.KEINE ? "" : " dir=\"auto\"";
        String animCss = !bewegung ? "" : feier == Feier.VOLL ? KONFETTI_CSS : feier == Feier.EINGELOEST ? STERNE_CSS : "";
        String animHtml = !bewegung ? "" : feier == Feier.VOLL ? KONFETTI_HTML : feier == Feier.EINGELOEST ? STERNE_HTML : "";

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
                        .wallet-hinweis { margin-top: 26px; font-size: 15px; }
                        .wallet-hinweis + .knopf { margin-top: 12px; }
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
                        .zeichen.gold { background: #ffd54a; }
                        .zeichen.weiss { background: #ffffff; }
                        .bald.gold { background: #ffd54a; color: #3a2700; }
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
                        <div class="%s">%s</div>
                        <h1%s>%s</h1>
                        <p%s>%s</p>
                        %s
                        <div class="laden">%s</div>
                    </div>
                </body>
                </html>
                """.formatted(Texts.htmlAttrs(lang), LandingController.escapeHtml(titel), bg, bg, bg,
                animCss, animHtml, logo, zeichenKlasse, zeichen,
                richtung, LandingController.escapeHtml(titel), richtung, LandingController.escapeHtml(text),
                extra, ladenName);
    }

    private static final String GRUEN = "#14704a";
    private static final String POKAL = "<svg width='52' height='52' viewBox='0 0 24 24' fill='none' stroke='#3a2700' "
            + "stroke-width='2' stroke-linecap='round' stroke-linejoin='round' aria-hidden='true'>"
            + "<path d='M8 21h8M12 17v4M7 4h10v5a5 5 0 0 1-10 0V4z'/>"
            + "<path d='M17 5h3v2a3 3 0 0 1-3 3M7 5H4v2a3 3 0 0 0 3 3'/></svg>";
    private static final String GESCHENK = "<svg width='52' height='52' viewBox='0 0 24 24' fill='none' stroke='" + GRUEN + "' "
            + "stroke-width='2' stroke-linecap='round' stroke-linejoin='round' aria-hidden='true'>"
            + "<path d='M20 12v9H4v-9M2 7h20v5H2zM12 21V7'/>"
            + "<path d='M12 7H7.5a2.5 2.5 0 0 1 0-5C11 2 12 7 12 7zM12 7h4.5a2.5 2.5 0 0 0 0-5C13 2 12 7 12 7z'/></svg>";

    /** Karte voll: bunte Schnipsel, Kreise und Streifen fallen einmal von oben. */
    private static final int SCHNIPSEL = 70;
    private static final String[] FARBEN = {"#ffffff", "#ffd54a", "#ff7a7a", "#7ad3ff", "#9be59b", "#ffb3ec", "#ffa94d"};
    static final String KONFETTI_HTML;
    static final String KONFETTI_CSS;
    /** Praemie eingeloest: goldene Sterne platzen einmal aus der Mitte. */
    private static final int STERNE = 40;
    private static final String[] GOLD = {"#ffd54a", "#fff3b0", "#ffffff", "#ffc233"};
    static final String STERNE_HTML;
    static final String STERNE_CSS;

    static {
        // Feste Streuung statt Zufall: jede Seite sieht gleich aus, Tests bleiben stabil.
        StringBuilder html = new StringBuilder("<div class='konfetti' aria-hidden='true'>");
        StringBuilder css = new StringBuilder("""
                .konfetti { position: fixed; inset: 0; pointer-events: none; overflow: hidden; }
                .konfetti i {
                    position: absolute; top: -30px; border-radius: 2px;
                    opacity: 0; animation: fallen 4.6s cubic-bezier(.25,.6,.5,1) forwards;
                }
                @keyframes fallen {
                    0%   { opacity: 1; transform: translate3d(0, 0, 0) rotate(0deg); }
                    80%  { opacity: 1; }
                    100% { opacity: 0; transform: translate3d(var(--x), 110vh, 0) rotate(var(--r)); }
                }
                """);
        for (int i = 0; i < SCHNIPSEL; i++) {
            html.append("<i></i>");
            int form = i % 4;
            String groesse = form == 3 ? "width: 4px; height: 22px;"
                    : form == 0 ? "width: 10px; height: 10px; border-radius: 50%;" : "width: 9px; height: 15px;";
            css.append(".konfetti i:nth-child(").append(i + 1).append(") { left: ").append((i * 37 + 5) % 100)
                    .append("%; ").append(groesse).append(" --x: ").append((i * 41) % 140 - 70)
                    .append("px; --r: ").append((i % 2 == 0 ? 1 : -1) * (360 + (i * 97) % 720))
                    .append("deg; background: ").append(FARBEN[i % FARBEN.length])
                    .append("; animation-delay: ").append((i * 53) % 1800).append("ms; }\n");
        }
        KONFETTI_HTML = html.append("</div>").toString();
        KONFETTI_CSS = css.toString();

        StringBuilder sh = new StringBuilder("<div class='konfetti' aria-hidden='true'>");
        StringBuilder sc = new StringBuilder("""
                .konfetti { position: fixed; inset: 0; pointer-events: none; overflow: hidden; }
                .konfetti i {
                    position: absolute; left: 50%; top: 32%; opacity: 0;
                    clip-path: polygon(50% 0,61% 35%,98% 35%,68% 57%,79% 91%,50% 70%,21% 91%,32% 57%,2% 35%,39% 35%);
                    animation: platzen 2.4s cubic-bezier(.15,.7,.4,1) forwards;
                }
                @keyframes platzen {
                    0%   { opacity: 1; transform: translate3d(0, 0, 0) scale(.3); }
                    70%  { opacity: 1; }
                    100% { opacity: 0; transform: translate3d(var(--x), var(--y), 0) scale(1) rotate(var(--r)); }
                }
                """);
        for (int i = 0; i < STERNE; i++) {
            sh.append("<i></i>");
            double w = i * 2 * Math.PI / STERNE;
            int weit = 130 + (i * 29) % 110;
            int g = 10 + (i % 4) * 5;
            sc.append(".konfetti i:nth-child(").append(i + 1).append(") { width: ").append(g)
                    .append("px; height: ").append(g).append("px; --x: ").append(Math.round(Math.cos(w) * weit))
                    .append("px; --y: ").append(Math.round(Math.sin(w) * weit * 1.4))
                    .append("px; --r: ").append(180 + (i * 61) % 360).append("deg; background: ")
                    .append(GOLD[i % GOLD.length]).append("; animation-delay: ").append((i * 37) % 600)
                    .append("ms; }\n");
        }
        STERNE_HTML = sh.append("</div>").toString();
        STERNE_CSS = sc.toString();
    }
}
