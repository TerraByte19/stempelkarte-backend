package com.example.stemplekarte.controller;

import com.example.stemplekarte.i18n.Texts;
import com.example.stemplekarte.model.GutscheinStatus;
import com.example.stemplekarte.model.GuthabenKonto;
import com.example.stemplekarte.service.BildUrl;
import com.example.stemplekarte.service.Geld;
import com.example.stemplekarte.service.GuthabenRegeln;
import com.example.stemplekarte.service.GuthabenService.BuchungAnsicht;
import com.example.stemplekarte.service.GuthabenService.KartenAnsicht;
import com.example.stemplekarte.service.GutscheinService.GeschenkAnsicht;
import com.example.stemplekarte.service.GutscheinService.KassenAnsicht;
import com.example.stemplekarte.service.GutscheinService.LadenAnsicht;
import com.example.stemplekarte.service.GutscheinService.VerwaltungAnsicht;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Baut die Kundenseiten der Guthabenkarte: Auswahl an der Kasse, Verwalten,
 * Geschenk, Kartenseite und die Hinweisseiten. Vorlagen, Stil und Skripte
 * liegen in resources/seiten und kommen am Stueck in die Antwort - keine
 * zweite Anfrage, die im Laden-WLAN haengen bleiben koennte.
 *
 * Wer diese Adressen hat, hat das Geld, und Name und Nachricht hat ein
 * Fremder geschrieben. Deshalb:
 * - Platzhalter werden in EINEM Durchgang ersetzt. Steht in einer Nachricht
 *   "{{nonce}}", bleibt das Text.
 * - HTML ueber escapeHtml, Werte fuer das Skript nur als JSON in einem Block,
 *   den kein Browser ausfuehrt. In Skripte wird nichts eingesetzt.
 * - Content-Security-Policy mit Einmal-Schluessel: selbst ein uebersehener
 *   Fehler fuehrt kein fremdes Skript aus.
 * - no-store, no-referrer und noindex auf jeder Antwort, auch auf Fehlern.
 * - Die Link-Vorschau nennt weder Betrag noch Namen noch Nachricht.
 */
final class GuthabenSeiten {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom ZUFALL = new SecureRandom();
    private static final DateTimeFormatter ZEIT = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm");
    private static final Pattern PLATZ = Pattern.compile("\\{\\{(t:)?([A-Za-z0-9_]+)}}");
    private static final Pattern BLOCK = Pattern.compile("\\{\\{#(\\w+)}}\\R?(.*?)\\{\\{/\\1}}\\R?", Pattern.DOTALL);

    private static final Map<String, String> DATEIEN = new HashMap<>();
    static {
        for (String n : List.of("rahmen.html", "wahl.html", "verwalten.html", "geschenk.html", "karte.html",
                "hinweis.html", "guthaben.css", "basis.js", "wahl.js", "verwalten.js", "geschenk.js", "karte.js",
                "hinweis.js", "feier.css", "feier.js")) {
            DATEIEN.put(n, lies(n));
        }
    }

    /**
     * Vor dem ersten Zeichnen: Geschenk zu, oder offen, wenn es in diesem Tab
     * schon ausgepackt wurde. Ohne JavaScript keine Klasse = alles lesbar.
     */
    private static final String GESCHENK_KOPF = "(function () { var o = null;"
            + " try { o = sessionStorage.getItem('stampit-gutschein-'"
            + " + location.pathname.replace(/\\/+$/, '').split('/').pop().slice(0, 16) + '-offen') } catch (e) {}"
            + " document.documentElement.classList.add(o ? 'offen' : 'zu') })()";

    private GuthabenSeiten() {}

    /** sprache = auf der Seite gezeigt; gewaehlt = ausdruecklich gewaehlt (?lang=), sonst null. */
    record Sprache(String sprache, String gewaehlt) {
        static Sprache von(String lang) {
            String g = Texts.gewaehlt(lang);
            return new Sprache(g != null ? g : Texts.STANDARD, g);
        }
    }

    // ── 1. Auswahl an der Kasse ─────────────────────────────────────────

    static ResponseEntity<String> wahl(Sprache sp, KassenAnsicht a, String basis) {
        Seite s = new Seite(sp, a.laden(), "wahl");
        s.setze("betrag", geld(s.lang, a.betragCents()));
        s.setze("gueltig", gueltig(s.lang, a.gueltigBis()));
        s.setze("vonMax", GuthabenKonto.VON_MAX);
        s.setze("nachrichtMax", GuthabenKonto.NACHRICHT_MAX);
        s.setze("anbieter", anbieter(s.lang, a.laden(), a.gueltigBis()));
        s.druck("druckUnten", 66, 10).druck("druckOben", -24, 10).druck("druckEcke", -24, 12);
        s.wert("basis", basis);
        s.text("zeichen", "count").text("fuerDich", "for_you")
                .text("nachrichtVon", "from").text("nachrichtOhne", "personal").text("geschenkVon", "gift_from");
        return s.fertig(200, "choice_tab", "choice_preview");
    }

    // ── 2. Verwalten ────────────────────────────────────────────────────

    static ResponseEntity<String> verwalten(Sprache sp, VerwaltungAnsicht a, String basis) {
        Seite s = new Seite(sp, a.laden(), "verwalten");
        boolean abgeholt = a.status() == GutscheinStatus.EINGELOEST;
        boolean offen = !abgeholt && !a.abgelaufen();
        boolean gesperrt = offen && a.status() == GutscheinStatus.GESPERRT;
        boolean versch = offen && !gesperrt;
        String titel = abgeholt ? "collected_title" : !offen ? "expired_gift_title"
                : gesperrt ? "blocked_title" : "manage_title";
        s.setze("ueberschrift", text(s.lang, titel));
        s.setze("text", abgeholt ? text(s.lang, "collected_text", zahl(datum(a.eingeloestAm())))
                : !offen ? text(s.lang, "expired_gift_text", bdi(a.laden().name()), zahl(datum(a.gueltigBis())))
                : text(s.lang, gesperrt ? "blocked_text" : "manage_text"));
        String worte = worte(s.lang, a.nachricht(), a.vonName(), "");
        s.block("versch", versch).block("gesperrt", gesperrt).block("abgeholt", abgeholt).block("aendern", offen)
                .block("inhalt", offen && !worte.isEmpty()).block("gueltig", offen);
        s.setze("worte", worte);
        s.setze("wegeKlasse", versch ? "abschnitt" : "gleich");
        s.setze("leer", abgeholt ? " leer" : "");
        s.setze("verschenktAm", text(s.lang, "wrapped_on", zahl(datum(a.verschenktAm()))));
        s.setze("betrag", geld(s.lang, a.betragCents()));
        s.setze("anbieter", anbieter(s.lang, a.laden(), a.gueltigBis()));
        s.druck("druckUnten", 66, 14).druck("druckOben", -24, 14);
        s.wert("stand", a.status().name() + (a.abgelaufen() ? "-ABGELAUFEN" : ""));
        s.wert("abgeholt", abgeholt);
        s.wert("basis", basis);
        s.text("teilenText", "share_text").text("kopiert", "copied")
                .text("vonHand", "copy_manual");
        return s.fertig(200, "manage_tab", "choice_preview");
    }

    // ── 3. Geschenk ─────────────────────────────────────────────────────

    static ResponseEntity<String> geschenk(Sprache sp, GeschenkAnsicht a) {
        Seite s = new Seite(sp, a.laden(), "geschenk");
        s.setze("betrag", geld(s.lang, a.betragCents()));
        s.setze("gueltig", gueltig(s.lang, a.gueltigBis()));
        s.setze("anbieter", anbieter(s.lang, a.laden(), a.gueltigBis()));
        s.setze("bild", bild(a.laden()));
        s.setze("sprachen", LandingController.sprachenLeiste(s.lang, ""));
        // Die Nachricht ist das Geschenk, nicht die Ueberschrift darueber. Ohne
        // Nachricht ist die Ueberschrift sichtbar.
        String worte = worte(s.lang, a.nachricht(), a.vonName(), laenge(a.nachricht()));
        String titel = leer(a.vonName()) ? text(s.lang, "gift_tab")
                : text(s.lang, "gift_from", "<bdi class=\"worte\">" + esc(a.vonName()) + "</bdi>");
        s.setze("worte", leer(a.nachricht())
                ? "<h1 id=\"anfang\" tabindex=\"-1\">" + titel + "</h1>"
                : "<h1 class=\"nur-vorleser\" id=\"anfang\" tabindex=\"-1\">" + text(s.lang, "gift_tab") + "</h1>"
                + "<div>" + worte + "</div>");
        s.druck("druckUnten", 66, 17).druck("druckOben", -24, 17).druck("druckLinks", -24, 17).druck("druckRechts", 66, 17);
        s.kopfSkript = GESCHENK_KOPF;
        // Feier nach dem Auspacken: nur der Name aus der festen Liste geht an die Seite.
        s.wert("feier", a.feier());
        s.dazu = "feier";
        return s.fertig(200, "gift_tab", "gift_preview");
    }

    /** Kurze Worte gross, lange so, dass sie auf ein Handy passen. Viele Zeilen zaehlen wie viel Text. */
    private static String laenge(String nachricht) {
        if (nachricht == null) return "";
        long gewicht = nachricht.length() + 22 * nachricht.chars().filter(c -> c == '\n').count();
        return gewicht <= 70 ? "" : gewicht <= 160 ? " mittel" : " lang";
    }

    // ── 4. Kartenseite ──────────────────────────────────────────────────

    /** Was sich auf der offenen Kartenseite aendert, fertig in der Sprache des Kunden. */
    record Zeile(String text, String betrag, String wann, boolean storniert) {}
    record StandAntwort(long standCents, String standText, String bisText, List<Zeile> buchungen) {}

    static StandAntwort stand(String lang, KartenAnsicht a) {
        return new StandAntwort(a.standCents(), Geld.text(lang, a.standCents()),
                Texts.t(lang, "guthaben." + (a.abgelaufen() ? "card_expired" : "valid"), datum(a.gueltigBis())),
                a.buchungen().stream().map(b -> zeile(lang, b)).toList());
    }

    private static Zeile zeile(String lang, BuchungAnsicht b) {
        String art = Texts.t(lang, "guthaben.type_" + b.art().name());
        return new Zeile(b.storniert() ? art + " (" + Texts.t(lang, "guthaben.reversed") + ")" : art,
                (b.deltaCents() > 0 ? "+" : "") + Geld.text(lang, b.deltaCents()),
                ZEIT.format(b.createdAt().atZone(GuthabenRegeln.ZONE)), b.storniert());
    }

    static ResponseEntity<String> karte(String lang, LadenAnsicht laden, KartenAnsicht a, String appleUrl,
                                        String googleUrl, String bewertung) {
        Seite s = new Seite(new Sprache(lang, lang), laden, "karte");
        StandAntwort st = stand(lang, a);
        s.setze("stand", esc(st.standText()));
        s.setze("gueltig", esc(st.bisText()));
        s.setze("anbieter", anbieter(lang, laden, a.gueltigBis()));
        s.setze("bild", bild(laden));
        s.setze("apple", esc(appleUrl));
        s.setze("appleText", knopfText(lang, "card.apple"));
        s.setze("google", leer(googleUrl) ? "" : "<a class=\"knopf\" id=\"google-btn\" href=\"" + esc(googleUrl) + "\">"
                + knopfText(lang, "card.google") + "</a>");
        String worte = worte(lang, a.nachricht(), a.nachrichtVon(), "");
        s.block("inhalt", !worte.isEmpty());
        s.setze("worte", worte);
        s.setze("ohneBuchungen", st.buchungen().isEmpty() ? " hidden" : "");
        s.setze("buchungen", st.buchungen().stream().map(z -> "<li" + (z.storniert() ? " class=\"weg\"" : "") + "><span>"
                + esc(z.text()) + "</span><bdi class=\"geld\" dir=\"ltr\">" + esc(z.betrag())
                + "</bdi><span class=\"wann\">" + zahl(z.wann()) + "</span></li>").collect(Collectors.joining()));
        s.setze("inapp", LandingController.inAppHinweis(lang).replace("<script>", "<script nonce=\"" + s.nonce + "\">"));
        s.setze("bewertung", bewertung);
        s.wert("standCents", st.standCents());
        s.text("neuerStand", "new_balance");
        return s.fertig(200, "card_tab", null);
    }

    // ── 5. Hinweisseiten ────────────────────────────────────────────────

    /**
     * basis nur bei "schon verwendet": war es dieses Handy selbst, fuehrt die
     * Seite zur gemerkten Karte oder holt ein verlorenes Ergebnis ab. Sonst null.
     */
    static ResponseEntity<String> hinweis(int status, Sprache sp, LadenAnsicht laden, String schluessel,
                                          String basis, boolean neuLaden, String... werte) {
        Seite s = new Seite(sp, laden, "hinweis");
        s.setze("ueberschrift", text(s.lang, schluessel + "_title"));
        s.setze("text", text(s.lang, schluessel + "_text", (Object[]) werte));
        s.block("neuLaden", neuLaden);
        s.druck("druckUnten", -24, 17);
        s.wert("weiter", basis != null);
        s.wert("basis", basis);
        s.ueberschrift = Texts.t(s.lang, "guthaben." + schluessel + "_title");
        return s.fertig(status, null, null);
    }

    /** Anmeldeseite einer Guthabenkarte: hier kann sich niemand anmelden. */
    static ResponseEntity<String> nurAnDerKasse(Sprache sp, LadenAnsicht laden) {
        return hinweis(200, sp, laden, "till", null, false, bdi(laden.name()));
    }

    // ── Werkzeug ────────────────────────────────────────────────────────

    private static final class Seite {
        final String lang;
        final String nonce;
        final LadenAnsicht laden;
        final String vorlage;
        final Map<String, String> werte = new HashMap<>();
        final Map<String, Boolean> bloecke = new HashMap<>();
        final Map<String, Object> daten = new LinkedHashMap<>();
        final Map<String, String> texte = new LinkedHashMap<>();
        String kopfSkript;
        String ueberschrift;
        /** Weitere Datei aus resources/seiten (name.css und name.js), nur auf dieser Seite. */
        String dazu;

        Seite(Sprache sp, LadenAnsicht laden, String vorlage) {
            this.lang = Texts.norm(sp.sprache());
            this.laden = laden;
            this.vorlage = vorlage;
            byte[] b = new byte[16];
            ZUFALL.nextBytes(b);
            this.nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
            daten.put("sprache", sp.gewaehlt());
            daten.put("texte", texte);
            text("offline", "js_offline").text("unklar", "js_unclear").text("zuViel", "js_busy")
                    .text("eingabe", "js_input").text("neuLaden", "reload").text("moment", "js_wait")
                    .text("name", "js_name").text("nochmal", "js_again").text("nochmalKnopf", "retry");
            setze("laden", esc(name()));
            setze("logo", BildUrl.istHttps(logo()) ? "<img class=\"logo\" src=\"" + esc(logo()) + "\" alt=\"\">" : "");
            setze("siegel", siegel());
            setze("fuss", "<div class=\"fuss\">" + LandingController.rechtsZeile(lang)
                    + LandingController.sprachenLeiste(lang, "") + "</div>");
        }

        String name() { return laden != null && laden.name() != null ? laden.name() : "Stampit"; }
        String logo() { return laden != null ? laden.logoUrl() : null; }
        String farbe() { return laden != null ? laden.colorBackground() : null; }

        /** Aufkleber: das Logo, sonst der erste Buchstabe des Ladens. */
        private String siegel() {
            if (BildUrl.istHttps(logo())) return "<img src=\"" + esc(logo()) + "\" alt=\"\">";
            int erster = name().strip().codePoints().filter(Character::isLetterOrDigit).findFirst().orElse('S');
            return "<span>" + esc(new String(Character.toChars(Character.toUpperCase(erster)))) + "</span>";
        }

        void setze(String name, Object wert) { werte.put(name, String.valueOf(wert)); }
        Seite block(String name, boolean da) { bloecke.put(name, da); return this; }
        void wert(String name, Object wert) { daten.put(name, wert); }
        Seite text(String name, String schluessel) { texte.put(name, Texts.t(lang, "guthaben." + schluessel)); return this; }

        /** Papier, bedruckt mit dem Namen des Ladens. Jeder Bogen braucht ein eigenes Muster (id). */
        Seite druck(String name, int winkel, int schrift) {
            String wort = name().strip();
            if (wort.codePointCount(0, wort.length()) > 22) {
                wort = wort.substring(0, wort.offsetByCodePoints(0, 21)).strip() + "…";
            }
            int breite = Math.round(wort.codePointCount(0, wort.length()) * schrift * .64f + schrift * 2.2f);
            int hoehe = schrift * 4;
            String t = "<text style=\"font-size:" + schrift + "px\" y=\"%d\" x=\"%d\">" + esc(wort).replace("%", "%%") + "</text>";
            setze(name, "<svg class=\"druck\" aria-hidden=\"true\" focusable=\"false\"><defs><pattern id=\"" + name
                    + "\" width=\"" + breite + "\" height=\"" + hoehe + "\" patternUnits=\"userSpaceOnUse\" "
                    + "patternTransform=\"rotate(" + winkel + ")\">"
                    + String.format(Locale.ROOT, t + t + t, schrift + 4, schrift, 3 * schrift + 4, schrift - breite / 2,
                    3 * schrift + 4, schrift + breite / 2)
                    + "</pattern></defs><rect width=\"100%\" height=\"100%\" fill=\"url(#" + name + ")\"/></svg>");
            return this;
        }

        ResponseEntity<String> fertig(int status, String titelSchluessel, String vorschauSchluessel) {
            String titel = titelSchluessel == null ? ueberschrift
                    : Texts.t(lang, "guthaben." + titelSchluessel, name());
            // Vorschau in WhatsApp und Co.: nur fester Text und der Laden. Nie
            // Betrag, Name oder Nachricht - die Vorschau sieht jeder im Chat.
            Map<String, String> r = new HashMap<>();
            r.put("html", Texts.htmlAttrs(lang));
            r.put("titel", esc(titel));
            r.put("vorschau", vorschauSchluessel == null ? "" : esc(Texts.t(lang, "guthaben." + vorschauSchluessel)));
            r.put("vorschauLaden", "<meta property=\"og:site_name\" content=\"" + esc(name()) + "\">"
                    + (BildUrl.istHttps(logo()) ? "\n<meta property=\"og:image\" content=\"" + esc(logo()) + "\">" : ""));
            r.put("leiste", leiste());
            r.put("farben", GuthabenFarben.css(farbe(), laden != null ? laden.nameColor() : null));
            r.put("css", DATEIEN.get("guthaben.css") + (dazu == null ? "" : DATEIEN.get(dazu + ".css")));
            r.put("kopfSkript", kopfSkript == null ? "" : "<script nonce=\"" + nonce + "\">" + kopfSkript + "</script>");
            r.put("art", "karte".equals(vorlage) ? "kartenseite" : vorlage);
            r.put("koerper", fuelle(lang, bloecke(DATEIEN.get(vorlage + ".html"), bloecke), werte));
            r.put("daten", alsJson(daten));
            r.put("nonce", nonce);
            r.put("skript", DATEIEN.get("basis.js") + "\n" + DATEIEN.get(vorlage + ".js")
                    + (dazu == null ? "" : "\n" + DATEIEN.get(dazu + ".js")));
            return ResponseEntity.status(status)
                    .header("Cache-Control", "no-store")
                    .header("Referrer-Policy", "no-referrer")
                    .header("X-Robots-Tag", "noindex, nofollow")
                    .header("X-Content-Type-Options", "nosniff")
                    .header("Content-Security-Policy", "default-src 'none'; img-src 'self' https: data:; "
                            + "style-src 'unsafe-inline'; script-src 'nonce-" + nonce + "'; connect-src 'self'; "
                            + "base-uri 'none'; form-action 'none'; frame-ancestors 'none'")
                    .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                    .body(fuelle(lang, DATEIEN.get("rahmen.html"), r));
        }

        /** Farbe der Leiste oben im Browser: Papier, wo die Seite Papier ist. */
        private String leiste() {
            if ("geschenk".equals(vorlage) || "hinweis".equals(vorlage)) {
                return "<meta name=\"theme-color\" content=\"" + GuthabenFarben.papier(farbe()) + "\">";
            }
            return "<meta name=\"theme-color\" content=\"" + GuthabenFarben.hell(farbe()).grund()
                    + "\" media=\"(prefers-color-scheme: light)\">\n<meta name=\"theme-color\" content=\""
                    + GuthabenFarben.dunkel(farbe()).grund() + "\" media=\"(prefers-color-scheme: dark)\">";
        }
    }

    /** {{#name}}...{{/name}} stehen lassen oder streichen. Nur auf der Vorlage, nie auf Text von Fremden. */
    private static String bloecke(String vorlage, Map<String, Boolean> da) {
        String alt;
        String neu = vorlage;
        do {
            alt = neu;
            neu = BLOCK.matcher(alt).replaceAll(m -> {
                Boolean b = da.get(m.group(1));
                if (b == null) throw new IllegalStateException("Block nicht gesetzt: " + m.group(1));
                return b ? Matcher.quoteReplacement(m.group(2)) : "";
            });
        } while (!neu.equals(alt));
        return neu;
    }

    /** Ein Durchgang: was eingesetzt wurde, wird nicht noch einmal gelesen. {{t:x}} = Text guthaben.x. */
    static String fuelle(String lang, String vorlage, Map<String, String> werte) {
        return PLATZ.matcher(vorlage).replaceAll(m -> {
            String wert = m.group(1) != null ? text(lang, m.group(2)) : werte.get(m.group(2));
            if (wert == null) throw new IllegalStateException("Platzhalter nicht gesetzt: " + m.group(2));
            return Matcher.quoteReplacement(wert);
        });
    }

    /** JSON fuer den Datenblock. Ohne spitze Klammern: "</script>" in einem Text beendete ihn sonst. */
    static String alsJson(Object daten) {
        try {
            return JSON.writeValueAsString(daten).replace("<", "\\u003c").replace(">", "\\u003e")
                    .replace("&", "\\u0026").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Fester Text, escaped. Eingesetzte Werte sind schon fertiges HTML (bdi, zahl, geld). */
    private static String text(String lang, String schluessel, Object... html) {
        String key = "guthaben." + schluessel;
        String roh = Texts.t(lang, key);
        if (roh.equals(key)) throw new IllegalStateException("Text fehlt: " + key);
        String out = esc(roh);
        for (int i = 0; i < html.length; i++) out = out.replace("{" + i + "}", String.valueOf(html[i]));
        return out;
    }

    /**
     * Nachricht und Name als HTML, leer ohne beides. Beides ist Fremdtext:
     * der Vorspann sagt, dass hier ein Mensch schreibt und nicht der Laden.
     */
    private static String worte(String lang, String nachricht, String von, String klasse) {
        StringBuilder sb = new StringBuilder();
        String name = leer(von) ? null : "<bdi class=\"worte\">" + esc(von) + "</bdi>";
        if (!leer(nachricht)) {
            sb.append("<div class=\"vorspann\">").append(name == null ? text(lang, "personal") : text(lang, "from", name))
                    .append("</div>");
            sb.append("<div class=\"worte text").append(klasse).append("\" dir=\"auto\">").append(esc(nachricht)).append("</div>");
        } else if (name != null) sb.append("<div class=\"von\">").append(text(lang, "gift_from", name)).append("</div>");
        return sb.toString();
    }

    /** Name in einem Satz: bdi, sonst bringt ein lateinischer Name den arabischen Satz durcheinander. */
    static String bdi(String name) { return "<bdi>" + esc(name) + "</bdi>"; }

    static String zahl(String wert) { return "<bdi dir=\"ltr\">" + esc(wert) + "</bdi>"; }

    static String geld(String lang, long cents) {
        return "<bdi dir=\"ltr\" class=\"geld\">" + esc(Geld.text(lang, cents)) + "</bdi>";
    }

    private static String gueltig(String lang, LocalDate bis) { return text(lang, "valid", zahl(datum(bis))); }

    /** Die Wallet-Texte der anderen Kartenseiten, ohne das Emoji davor. */
    private static String knopfText(String lang, String key) {
        return esc(Texts.t(lang, key).replaceFirst("^[^\\p{L}]+", ""));
    }

    private static String anbieter(String lang, LadenAnsicht laden, LocalDate bis) {
        return text(lang, "provider", bdi(laden.name()), zahl(datum(bis)));
    }

    private static String bild(LadenAnsicht laden) {
        return BildUrl.istHttps(laden.heroImageUrl())
                ? "<img class=\"karte-bild\" src=\"" + esc(laden.heroImageUrl()) + "\" alt=\"\">" : "";
    }

    static String datum(LocalDate d) { return d == null ? "" : GuthabenRegeln.DATUM.format(d); }

    private static String datum(Instant i) { return i == null ? "" : datum(GuthabenRegeln.tag(i)); }

    private static boolean leer(String s) { return s == null || s.isBlank(); }

    private static String esc(String s) { return LandingController.escapeHtml(s); }

    private static String lies(String name) {
        try (InputStream in = GuthabenSeiten.class.getResourceAsStream("/seiten/" + name)) {
            if (in == null) throw new IllegalStateException("Vorlage fehlt: " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
