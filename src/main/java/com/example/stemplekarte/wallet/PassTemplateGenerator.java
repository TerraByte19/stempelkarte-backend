package com.example.stemplekarte.wallet;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

@Service
public class PassTemplateGenerator {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(PassTemplateGenerator.class);

    /**
     * Laedt ein Bild von einer externen URL (Cloudinary) und protokolliert
     * Start, Ende und Dauer.
     *
     * Wichtig fuer die Fehlersuche: {@code ImageIO.read(URL)} nutzt die
     * Default-URLConnection - ohne Connect- und Read-Timeout. Bleibt die
     * Gegenstelle stumm, haengt dieser Aufruf unbegrenzt und blockiert den
     * Request, in dem der Pass gebaut wird. Im Log sieht man das daran, dass
     * eine BILD-START-Zeile OHNE passende BILD-FERTIG-Zeile bleibt.
     */
    private static BufferedImage ladeBild(String zweck, String url) throws IOException {
        log.info("[WALLET] BILD-START zweck={} url={}", zweck, url);
        // Zweite Sperre. Geprueft wird schon beim Speichern - aber hier
        // stehen auch Adressen aus der Zeit davor, und ein Name kann
        // zwischen Speichern und Abruf auf eine interne Adresse zeigen.
        // Faellt eine Adresse durch, greift die uebliche Ersatzkette
        // (Text-Logo, Balken, Plattform-Icon).
        if (!com.example.stemplekarte.service.BildUrl.istErlaubt(url)) {
            log.warn("[WALLET] BILD-ABGELEHNT zweck={} url={} grund=nicht_erlaubte_adresse", zweck, url);
            throw new IOException("Bild-Adresse nicht erlaubt: " + url);
        }
        long t0 = System.nanoTime();
        try {
            BufferedImage img = ImageIO.read(new URL(url));
            long dauerMs = (System.nanoTime() - t0) / 1_000_000L;
            if (img == null) {
                log.warn("[WALLET] BILD-LEER zweck={} url={} dauerMs={} (kein lesbares Bildformat)",
                        zweck, url, dauerMs);
            } else {
                log.info("[WALLET] BILD-FERTIG zweck={} dauerMs={} groesse={}x{}",
                        zweck, dauerMs, img.getWidth(), img.getHeight());
            }
            return img;
        } catch (Exception e) {
            log.warn("[WALLET] BILD-FEHLER zweck={} url={} dauerMs={} fehler={}",
                    zweck, url, (System.nanoTime() - t0) / 1_000_000L, e.toString());
            throw e instanceof IOException io ? io : new IOException(e);
        }
    }

    /** Streifen-Stile: jeder zeichnet strip.png, "number" zeichnet keinen. */
    private static final java.util.Set<String> STREIFEN_STILE =
            java.util.Set.of("grid", "balken", "ring", "fuellstand", "foto");

    private final com.example.stemplekarte.service.RewardService rewardService;

    public PassTemplateGenerator(com.example.stemplekarte.service.RewardService rewardService) {
        this.rewardService = rewardService;
    }

    static boolean istStreifenStil(String walletStyle) {
        return walletStyle != null && STREIFEN_STILE.contains(walletStyle.toLowerCase());
    }

    /**
     * Gesperrte Karte (Willkommensgeschenk offen): kein Streifen. Ein leeres
     * Stempelraster oder ein Balken bei 0 versprach Stempel, die es noch
     * nicht gibt. deleteStripImages laeuft davor immer - so bleibt auch
     * kein alter Streifen im Vorlagenordner liegen.
     */
    static boolean brauchtStreifen(String walletStyle, CustomerCard cc) {
        return istStreifenStil(walletStyle) && !cc.isWillkommenOffen();
    }

    /**
     * Eigenes Willkommensbild als Streifen - nur solange die Karte gesperrt
     * ist. Beim Freischalten faellt es weg und der normale Streifen (oder
     * keiner) kommt.
     */
    static boolean brauchtWillkommensBild(CustomerCard cc) {
        return cc.isWillkommenOffen() && notBlank(cc.getCard().getWelcomeImageUrl());
    }

    /**
     * Hintergrund, Text, Beschriftung. Karte vor Laden; gesperrt gewinnt die
     * eigene Willkommensfarbe, jede einzeln. Steht hier und nicht im
     * ApplePassService, weil das Logo-Bild mit derselben Hintergrundfarbe
     * gezeichnet wird - zwei Stellen, die sich nie widersprechen duerfen.
     */
    static String[] passFarben(Card card, Shop shop, CustomerCard cc) {
        String bg = notBlank(card.getColorBackground()) ? card.getColorBackground() : shop.getColorBackground();
        String fg = notBlank(card.getColorForeground()) ? card.getColorForeground() : shop.getColorForeground();
        String label = notBlank(card.getColorLabel()) ? card.getColorLabel() : shop.getColorLabel();
        if (cc.isWillkommenOffen()) {
            if (notBlank(card.getWelcomeColorBackground())) bg = card.getWelcomeColorBackground();
            if (notBlank(card.getWelcomeColorForeground())) fg = card.getWelcomeColorForeground();
            if (notBlank(card.getWelcomeColorLabel())) label = card.getWelcomeColorLabel();
        }
        // Alte Werte mit Leerzeichen (' #8C0A0D') getrimmt, Unsinn auf den
        // Standard. Leer oder null bleibt null: dann fehlt die Farbe im Pass und
        // Apple nimmt seine eigene, wie vor 19ad268 (live: color_label = '').
        return new String[] {
                com.example.stemplekarte.model.Farbe.optional(bg, "#3C3489"),
                com.example.stemplekarte.model.Farbe.optional(fg, "#FFFFFF"),
                com.example.stemplekarte.model.Farbe.optional(label, "#FAC875") };
    }

    // Apple erwartet icon.png / @2x / @3x - dieselbe Reihenfolge in beiden Feldern.
    // 38 Punkte laut aktuellen Design-Richtlinien (frueher 29), also 38/76/114 Pixel.
    private static final int[] ICON_GROESSEN = {38, 76, 114};
    private static final String[] ICON_DATEIEN = {"icon.png", "icon@2x.png", "icon@3x.png"};

    @Value("${stempelkarte.upload-path:./uploads}")
    private String uploadPath;

    @Value("${stempelkarte.apple.pass-type-identifier:pass.com.example.stempelkarte}")
    private String passTypeIdentifier;

    @Value("${stempelkarte.apple.team-identifier:ABCDE12345}")
    private String teamIdentifier;

    public String generateTemplate(CustomerCard cc) throws IOException {
        Card card = cc.getCard();
        Shop shop = card.getShop();
        int threshold = card.getRewardThreshold();
        // Gedeckelt: nach einem nachtraeglich gesenkten Schwellwert kann der
        // Stand ueber der Schwelle liegen - das Raster hat aber nur threshold
        // Felder.
        int stamps = Math.min(cc.getStamps(), threshold);

        // Karten-Design hat Vorrang, Fallback auf Shop
        String[] farben = passFarben(card, shop, cc);
        String bgColor = farben[0];
        String fgColor = farben[1];
        String labelColor = farben[2];
        String logoUrl = notBlank(card.getLogoUrl()) ? card.getLogoUrl() : shop.getLogoUrl();
        String walletStyle = card.getWalletStyle();
        String stampColor = card.getStampColor();
        String stampIconType = card.getStampIconType();
        String stampPreset = card.getStampPreset();
        String emptyStampStyle = card.getEmptyStampStyle();

        String passDir = vorlagenOrdner(cc);
        Path templatePath = Paths.get(passDir);
        Files.createDirectories(templatePath);

        // Name neben dem Logo: eigener Wallet-Name der Karte, sonst der
        // Ladenname. Derselbe Wert wie logoText im ApplePassService - das
        // Vorlagen-Verzeichnis liegt je Kundenkarte, zwei Karten eines
        // Ladens teilen sich also kein gezeichnetes Logo.
        String logoName = card.walletNameOderLaden();

        Files.writeString(templatePath.resolve("pass.json"),
                generatePassJson(shop.getName(), card.getName(), logoName, bgColor, fgColor, labelColor));

        Color namensFarbe = eigeneNamensFarbe(shop);
        if (namensFarbe != null) {
            generateLogoMitName(logoUrl, logoName, namensFarbe, templatePath);
        } else if (card.isBalance()) {
            // Guthabenkarte ohne Logo-Bild: kein gezeichneter Name. Er steht
            // schon als logoText im Kopf (ApplePassService#logoTextFuer); das
            // weisse Text-Logo daneben zeigte ihn doppelt - und auf hellem
            // Hintergrund gar nicht. Der Ordner bleibt je Kundenkarte
            // bestehen, ein altes Text-Logo muss also aktiv weg.
            if (!logoBildSchreiben(logoUrl, templatePath)) loescheLogoBilder(templatePath);
        } else {
            generateLogoImages(logoUrl, logoName, bgColor, templatePath);
        }
        generateIconImages(logoUrl, bgColor, templatePath);

        deleteStripImages(templatePath);
        if (card.isMember() || card.isPackage() || card.isBalance()) {
            // Mitglieds-, 10er- und Guthabenkarte: kein Raster, kein Balken - nur Logo und Felder.
        } else if (brauchtWillkommensBild(cc)) {
            generateWillkommensStreifen(card.getWelcomeImageUrl(), templatePath);
        } else if (brauchtStreifen(walletStyle, cc)) {
            if ("grid".equalsIgnoreCase(walletStyle)) {
                generateStripImages(stamps, threshold, walletStyle, stampColor,
                        stampIconType, stampPreset, card.getStampIconListe(),
                        emptyStampStyle, templatePath);
            } else {
                generateFortschrittStreifen(walletStyle, fortschritt(card, cc),
                        stampColor, card.getStripImageUrl(), templatePath);
            }
        }

        return passDir;
    }

    /**
     * Vorlagen-Ordner einer Testkarte (ApplePassService#generateVorschau)
     * nach dem Signieren wegraeumen. Loescht nur einen Ordner
     * "pass-templates/VORSCHAU-*.pass" direkt unter dem Upload-Pfad - nie den
     * einer echten Kundenkarte, auch nicht bei einem falschen Aufruf.
     */
    /** Ordner, den generateTemplate fuer diese Karte anlegt (zum Wegraeumen, auch nach einem Fehler). */
    public String vorlagenOrdner(CustomerCard cc) {
        return uploadPath + "/pass-templates/" + cc.getId() + ".pass";
    }

    public void vorschauVorlageLoeschen(String passDir) {
        if (passDir == null) return;
        Path ordner = Paths.get(passDir).toAbsolutePath().normalize();
        Path basis = Paths.get(uploadPath, "pass-templates").toAbsolutePath().normalize();
        String name = ordner.getFileName() != null ? ordner.getFileName().toString() : "";
        if (!basis.equals(ordner.getParent())
                || !CustomerCard.istVorschauSerial(name) || !name.endsWith(".pass")) {
            log.warn("[WALLET] VORSCHAU-VORLAGE nicht geloescht, unerwarteter Ordner: {}", passDir);
            return;
        }
        try (var dateien = Files.list(ordner)) {
            for (Path p : (Iterable<Path>) dateien::iterator) Files.deleteIfExists(p);
            Files.deleteIfExists(ordner);
        } catch (IOException e) {
            log.warn("[WALLET] VORSCHAU-VORLAGE nicht geloescht: {} ({})", passDir, e.toString());
        }
    }

    /**
     * Grau der ungueltigen Karte (ApplePassService#entwertetPass). Die Schrift
     * darauf ist weiss; das alte #8E8E93 kam damit nur auf 3,3:1, zu wenig zum
     * Lesen (WCAG AA: 4,5:1). #636366 schafft rund 6:1, mit der Label-Farbe 5:1.
     */
    public static final String ENTWERTET_FARBE = "#636366";

    /**
     * Vorlage fuer den ungueltigen Pass (voided): nur das Plattform-Icon.
     * Kein Laden-Logo, kein Streifen - nach dem Loeschen eines Ladens sind
     * seine Bilder bei Cloudinary ohnehin weg, und ein Abruf, der haengt,
     * soll den letzten Pass nicht aufhalten. Eigener Ordner, damit die
     * Vorlage einer noch lebenden Karte nicht ueberschrieben wird.
     */
    public String entwertetTemplate(String serial) throws IOException {
        String passDir = uploadPath + "/pass-templates/" + serial + ".ungueltig.pass";
        Path templatePath = Paths.get(passDir);
        Files.createDirectories(templatePath);
        generateIconImages(null, ENTWERTET_FARBE, templatePath);
        return passDir;
    }

    // ── pass.json ─────────────────────────────────────────────────────────────

    private String generatePassJson(String orgName, String cardName, String logoText,
                                    String bgColor, String fgColor, String labelColor) {
        return """
                {
                  "formatVersion": 1,
                  "passTypeIdentifier": "%s",
                  "teamIdentifier": "%s",
                  "organizationName": "%s",
                  "description": "%s",
                  "logoText": "%s",
                  "foregroundColor": "%s",
                  "backgroundColor": "%s",
                  "labelColor": "%s",
                  "storeCard": {}
                }
                """.formatted(
                passTypeIdentifier,
                teamIdentifier,
                orgName,
                cardName,
                logoText,
                hexToRgb(fgColor != null ? fgColor : "#FFFFFF"),
                hexToRgb(bgColor != null ? bgColor : "#3C3489"),
                hexToRgb(labelColor != null ? labelColor : "#FAC875")
        );
    }

    // ── Stempel-Raster (Strip) ────────────────────────────────────────────────

    private void generateStripImages(int stamps, int threshold,
                                     String walletStyle, String stampColor,
                                     String stampIconType, String stampPreset,
                                     java.util.List<String> stampIconUrls, String emptyStampStyle,
                                     Path templatePath) throws IOException {
        java.util.List<BufferedImage> customIcons = loadCustomIcons(stampIconType, stampIconUrls);
        // 375x144 Punkte laut Apple, also 375/750/1125 Pixel breit. Vorher stand
        // hier 320x110 - die Masse alter Geraete. Auf heutigen iPhones wurde das
        // Bild hochskaliert und wirkte weich.
        ImageIO.write(renderStrip(stamps, threshold, stampColor, stampIconType,
                        stampPreset, emptyStampStyle, 375, 144, customIcons),
                "PNG", templatePath.resolve("strip.png").toFile());
        ImageIO.write(renderStrip(stamps, threshold, stampColor, stampIconType,
                        stampPreset, emptyStampStyle, 750, 288, customIcons),
                "PNG", templatePath.resolve("strip@2x.png").toFile());
        ImageIO.write(renderStrip(stamps, threshold, stampColor, stampIconType,
                        stampPreset, emptyStampStyle, 1125, 432, customIcons),
                "PNG", templatePath.resolve("strip@3x.png").toFile());
    }

    // Stempel-Bilder im Speicher behalten. Ein Pass wird bei jedem Stempel
    // neu gebaut; mit mehreren Bildern waeren das sonst jedes Mal mehrere
    // Abrufe nacheinander. Die Adresse traegt die Cloudinary-Version - ein
    // neu hochgeladenes Bild hat eine neue Adresse und trifft den Speicher
    // nicht. Klein gehalten (400x400 je Bild, rund 0,6 MB).
    private static final int ICON_SPEICHER_MAX = 16;
    private static final java.util.Map<String, BufferedImage> ICON_SPEICHER =
            java.util.Collections.synchronizedMap(
                    new java.util.LinkedHashMap<>(32, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(
                                java.util.Map.Entry<String, BufferedImage> aeltester) {
                            return size() > ICON_SPEICHER_MAX;
                        }
                    });

    /**
     * Laedt die eigenen Stempel-Bilder in Reihenfolge. Ein Bild, das sich
     * nicht laden laesst, faellt aus der Liste - die uebrigen wechseln sich
     * dann allein ab. Bleibt keines uebrig, zeichnet das Raster wie bisher
     * das eingebaute Symbol. Der Pass selbst scheitert daran nie.
     */
    private java.util.List<BufferedImage> loadCustomIcons(String stampIconType,
                                                          java.util.List<String> urls) {
        java.util.List<BufferedImage> bilder = new java.util.ArrayList<>();
        if (!"upload".equalsIgnoreCase(stampIconType) || urls == null) return bilder;
        for (String url : urls) {
            if (!notBlank(url)) continue;
            BufferedImage bild = ICON_SPEICHER.get(url);
            if (bild == null) {
                try {
                    bild = ladeBild("stempel-icon", url);
                } catch (Exception e) {
                    bild = null;
                }
                if (bild != null) ICON_SPEICHER.put(url, bild);
            }
            if (bild != null) bilder.add(bild);
        }
        return bilder;
    }

    /**
     * Zeichnet das Raster. Mehrere eigene Bilder wechseln sich der Reihe nach
     * ab: Feld 1 = Bild 1, Feld 2 = Bild 2, ..., danach wieder von vorn.
     */
    BufferedImage renderStrip(int stamps, int threshold,
                              String stampColorHex, String stampIconType,
                              String stampPreset, String emptyStampStyle,
                              int w, int h, java.util.List<BufferedImage> customIcons) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

        if (threshold < 1) threshold = 1;
        int cols = threshold <= 5 ? threshold : (int) Math.ceil(threshold / 2.0);
        int rows = (int) Math.ceil((double) threshold / cols);

        double padX = w * 0.05, padY = h * 0.10;
        double contentW = w - 2 * padX, contentH = h - 2 * padY;
        double cellW = contentW / cols, cellH = contentH / rows;
        double diameter = Math.min(cellW, cellH) * 0.80;

        Color stampColor = hexToColor(stampColorHex != null ? stampColorHex : "#6F4E37");
        String emptyStyle = emptyStampStyle == null ? "number" : emptyStampStyle;
        boolean useCustom = "upload".equalsIgnoreCase(stampIconType)
                && customIcons != null && !customIcons.isEmpty();
        String preset = stampPreset == null ? "coffee" : stampPreset;

        for (int i = 0; i < threshold; i++) {
            int r = i / cols, c = i % cols;
            int itemsInRow = Math.min(cols, threshold - r * cols);
            double rowOffset = (cols - itemsInRow) * cellW / 2.0;
            double cx = padX + rowOffset + c * cellW + cellW / 2;
            double cy = padY + r * cellH + cellH / 2;
            boolean filled = i < stamps;
            BufferedImage customIcon = useCustom ? customIcons.get(i % customIcons.size()) : null;
            drawStamp(g, filled, i + 1, cx, cy, diameter,
                    useCustom, customIcon, preset, stampColor, emptyStyle);
        }

        g.dispose();
        return img;
    }

    private void drawStamp(Graphics2D g, boolean filled, int number,
                           double cx, double cy, double d,
                           boolean useCustom, BufferedImage customIcon,
                           String preset, Color stampColor, String emptyStyle) {
        double r = d / 2;
        if (filled) {
            // Eigenes Bild ohne weisse Scheibe dahinter - sonst wird ein
            // freigestelltes PNG weiss hinterlegt.
            if (!useCustom) {
                g.setColor(new Color(255, 255, 255, 242));
                g.fill(new Ellipse2D.Double(cx - r, cy - r, d, d));
            }
            if (useCustom) {
                drawImageInCircle(g, customIcon, cx, cy, d * 0.92, 1f);
            } else {
                drawPreset(g, preset, cx, cy, d * 0.55, stampColor, 255);
            }
        } else {
            if ("number".equalsIgnoreCase(emptyStyle)) {
                g.setColor(new Color(255, 255, 255, 85));
                g.setStroke(new BasicStroke((float) Math.max(2, d * 0.045)));
                g.draw(new Ellipse2D.Double(cx - r, cy - r, d, d));
                g.setColor(new Color(255, 255, 255, 140));
                g.setFont(new Font("Arial", Font.BOLD, (int) (d * 0.42)));
                FontMetrics fm = g.getFontMetrics();
                String s = String.valueOf(number);
                g.drawString(s, (float) (cx - fm.stringWidth(s) / 2.0),
                        (float) (cy + fm.getAscent() / 2.0 - fm.getDescent() / 2.0));
            } else {
                g.setColor(new Color(255, 255, 255, 45));
                g.fill(new Ellipse2D.Double(cx - r, cy - r, d, d));
                if (useCustom) {
                    drawImageInCircle(g, customIcon, cx, cy, d * 0.92, 0.35f);
                } else {
                    drawPreset(g, preset, cx, cy, d * 0.55, new Color(255, 255, 255), 90);
                }
            }
        }
    }

    private void drawImageInCircle(Graphics2D g, BufferedImage img,
                                   double cx, double cy, double d, float alpha) {
        Shape oldClip = g.getClip();
        Composite oldComp = g.getComposite();
        g.setClip(new Ellipse2D.Double(cx - d / 2, cy - d / 2, d, d));
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha));
        g.drawImage(img, (int) (cx - d / 2), (int) (cy - d / 2), (int) d, (int) d, null);
        g.setComposite(oldComp);
        g.setClip(oldClip);
    }

    private void drawPreset(Graphics2D g, String preset, double cx, double cy,
                            double size, Color base, int alpha) {
        Color col = new Color(base.getRed(), base.getGreen(), base.getBlue(), alpha);
        g.setColor(col);
        String p = preset == null ? "coffee" : preset.toLowerCase();
        switch (p) {
            case "star"   -> g.fill(starShape(cx, cy, size / 2));
            case "heart"  -> g.fill(heartShape(cx, cy, size / 2));
            case "square" -> {
                double s = size * 0.86;
                g.fill(new RoundRectangle2D.Double(cx - s / 2, cy - s / 2, s, s, s * 0.22, s * 0.22));
            }
            case "dot"    -> g.fill(new Ellipse2D.Double(cx - size / 2, cy - size / 2, size, size));
            default       -> drawCoffee(g, cx, cy, size, col);
        }
    }

    private void drawCoffee(Graphics2D g, double cx, double cy, double size, Color col) {
        double bw = size * 0.74, bh = size * 0.84;
        double bx = cx - size * 0.46, by = cy - bh / 2;
        g.setColor(col);
        g.fill(new RoundRectangle2D.Double(bx, by, bw, bh, bw * 0.18, bw * 0.18));
        g.setStroke(new BasicStroke((float) (size * 0.12), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Arc2D.Double(bx + bw * 0.78, by + bh * 0.16, size * 0.34, bh * 0.52, 90, -180, Arc2D.OPEN));
    }

    private Shape starShape(double cx, double cy, double rOuter) {
        double rInner = rOuter * 0.42;
        Path2D p = new Path2D.Double();
        for (int i = 0; i < 10; i++) {
            double ang = Math.PI / 2 + i * Math.PI / 5;
            double rad = (i % 2 == 0) ? rOuter : rInner;
            double x = cx + Math.cos(ang) * rad;
            double y = cy - Math.sin(ang) * rad;
            if (i == 0) p.moveTo(x, y); else p.lineTo(x, y);
        }
        p.closePath();
        return p;
    }

    private Shape heartShape(double cx, double cy, double s) {
        Path2D p = new Path2D.Double();
        p.moveTo(cx, cy + s * 0.55);
        p.curveTo(cx - s * 1.2, cy - s * 0.2, cx - s * 0.4, cy - s * 1.0, cx, cy - s * 0.35);
        p.curveTo(cx + s * 0.4, cy - s * 1.0, cx + s * 1.2, cy - s * 0.2, cx, cy + s * 0.55);
        p.closePath();
        return p;
    }

    private void deleteStripImages(Path templatePath) {
        for (String n : new String[]{"strip.png", "strip@2x.png", "strip@3x.png"}) {
            try { Files.deleteIfExists(templatePath.resolve(n)); }
            catch (IOException ignored) {}
        }
    }

    // ── Logo / Icon ───────────────────────────────────────────────────────────

    private void generateLogoImages(String logoUrl, String shopName,
                                    String bgColor, Path templatePath) throws IOException {
        if (logoBildSchreiben(logoUrl, templatePath)) return;
        createTextLogo(shopName, bgColor, 160, 50,
                templatePath.resolve("logo.png").toString());
        createTextLogo(shopName, bgColor, 320, 100,
                templatePath.resolve("logo@2x.png").toString());
        createTextLogo(shopName, bgColor, 480, 150,
                templatePath.resolve("logo@3x.png").toString());
    }

    /** Logo-Bild des Ladens in drei Groessen. false = keins hinterlegt oder nicht ladbar. */
    private boolean logoBildSchreiben(String logoUrl, Path templatePath) {
        if (!notBlank(logoUrl)) return false;
        try {
            BufferedImage logo = ladeBild("laden-logo", logoUrl);
            ImageIO.write(resizeImage(logo, 160, 50), "PNG",
                    templatePath.resolve("logo.png").toFile());
            ImageIO.write(resizeImage(logo, 320, 100), "PNG",
                    templatePath.resolve("logo@2x.png").toFile());
            // @3x fehlte bisher ganz; ohne die Datei skaliert iOS die @2x hoch.
            ImageIO.write(resizeImage(logo, 480, 150), "PNG",
                    templatePath.resolve("logo@3x.png").toFile());
            return true;
        } catch (Exception e) {
            log.warn("[WALLET] BILD-FALLBACK zweck=laden-logo -> Text-Logo statt Bild", e);
            return false;
        }
    }

    private void loescheLogoBilder(Path templatePath) {
        for (String n : new String[]{"logo.png", "logo@2x.png", "logo@3x.png"}) {
            try { Files.deleteIfExists(templatePath.resolve(n)); }
            catch (IOException ignored) {}
        }
    }

    /** Eigene Farbe des Ladennamens, oder null = wie bisher (logoText). */
    static Color eigeneNamensFarbe(Shop shop) {
        String c = shop.getNameColor();
        if (c == null || !c.matches("#[0-9A-Fa-f]{6}")) return null;
        return new Color(Integer.parseInt(c.substring(1), 16));
    }

    private void generateLogoMitName(String logoUrl, String shopName, Color farbe,
                                     Path templatePath) throws IOException {
        BufferedImage logo = null;
        if (notBlank(logoUrl)) {
            try {
                logo = ladeBild("laden-logo", logoUrl);
            } catch (Exception e) {
                log.warn("[WALLET] BILD-FALLBACK zweck=laden-logo -> nur Name", e);
            }
        }
        String[] dateien = {"logo.png", "logo@2x.png", "logo@3x.png"};
        for (int faktor = 1; faktor <= 3; faktor++) {
            ImageIO.write(logoMitName(logo, shopName, farbe, 160 * faktor, 50 * faktor), "PNG",
                    templatePath.resolve(dateien[faktor - 1]).toFile());
        }
    }

    // ── Schrift fuer den gezeichneten Namen ──────────────────────────────
    // Fest mitgeliefert (resources/fonts, Lizenz daneben). Font.SANS_SERIF
    // ist je Rechner eine andere Schrift: lokal unter Windows Arial, auf
    // Render (Linux, eclipse-temurin) DejaVu Sans - deutlich breiter. Die
    // Tests liefen deshalb gruen, waehrend auf dem Server "BackBaron Witten…"
    // im Pass stand. DejaVu Sans Bold, weil Render sie vermutlich schon
    // nutzt: Laeden mit Namensfarbe sehen dort aus wie bisher.
    static final String SCHRIFT_DATEI = "/fonts/DejaVuSans-Bold.ttf";
    private static final Font NAMENS_SCHRIFT = ladeNamensSchrift();

    private static Font ladeNamensSchrift() {
        try (InputStream in = PassTemplateGenerator.class.getResourceAsStream(SCHRIFT_DATEI)) {
            if (in == null) throw new IOException("fehlt im Classpath: " + SCHRIFT_DATEI);
            return Font.createFont(Font.TRUETYPE_FONT, in);
        } catch (Exception e) {
            log.warn("[WALLET] SCHRIFT-FALLBACK {} nicht ladbar ({}) -> SansSerif", SCHRIFT_DATEI, e.toString());
            return null;
        }
    }

    /** true, wenn die mitgelieferte Schrift geladen ist (sonst SansSerif). */
    static boolean eigeneSchriftGeladen() {
        return NAMENS_SCHRIFT != null;
    }

    /** Fette Schrift fuer den Namen in Pixel-Groesse. Die Datei ist schon fett - nicht noch einmal BOLD. */
    static Font namensSchrift(int groesse) {
        return NAMENS_SCHRIFT != null
                ? NAMENS_SCHRIFT.deriveFont(Font.PLAIN, (float) groesse)
                : new Font(Font.SANS_SERIF, Font.BOLD, groesse);
    }

    /**
     * Wie Logo und Name in maxW x h aufgeteilt werden. zeilen: eine oder
     * zwei Zeilen; endet die letzte auf "…", wurde gekuerzt.
     */
    record Aufteilung(int logoW, int logoH, int abstand, Font font, FontMetrics fm,
                      java.util.List<String> zeilen) {
        /** Der gezeichnete Name in einer Zeile (zwei Zeilen mit Leerzeichen verbunden). */
        String text() { return String.join(" ", zeilen); }
        int textBreite() {
            int w = 0;
            for (String z : zeilen) w = Math.max(w, fm.stringWidth(z));
            return w;
        }
    }

    /** Anteile der Breite, die das Logo bei langen Namen noch bekommt (Stufe 2 und 3). */
    private static final double[] LOGO_ANTEILE_LANG = {0.45, 0.35, 0.25, 0.20, 0.15};

    /** Stufe 3 (eine Zeile, kleine Schrift): das Logo bleibt bei mindestens 30 %. */
    private static final double[] LOGO_ANTEILE_EINZEILIG = {0.45, 0.35, 0.30};

    /**
     * Teilt die Flaeche zwischen Logo und Name auf.
     *
     * Stufe 1 ist die alte Regel und bleibt fuer alles, was damit passt,
     * unveraendert: eine Zeile, Logo bis 45 % der Breite, Schrift von 0,36 h
     * bis 0,26 h. Mit eigenem Kartennamen (Kette: "BackBaron Wittenau", bis
     * 20 Zeichen) reichte das nicht, der Name endete auf "…".
     *
     * Stufe 2: zwei Zeilen, geteilt am Leerzeichen, das die laengere Zeile
     * am kuerzesten macht. Schrift 0,30 h bis 0,22 h, das Logo gibt nach und
     * nach Breite ab (bis 15 %). Zwei Zeilen lesen sich besser als eine
     * winzige.
     * Stufe 3: eine Zeile mit kleinerer Schrift (bis 0,18 h), fuer Namen ohne
     * Leerzeichen. Das Logo behaelt hier mindestens 30 %.
     * Stufe 4: kuerzen - genau wie die alte Regel (Logo 45 %, Schrift 0,26 h,
     * "…"). Wird der Name ohnehin gekuerzt, bringt ein kleineres Logo nichts;
     * bestehende Laeden mit langem Namen sehen so aus wie vorher.
     */
    static Aufteilung aufteilen(BufferedImage logo, String name, int maxW, int h) {
        BufferedImage mess = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D mg = mess.createGraphics();
        try {
            int gross = (int) Math.round(h * 0.36);
            int minAlt = (int) Math.round(h * 0.26);
            int zweiGross = (int) Math.round(h * 0.30);
            int zweiMin = (int) Math.round(h * 0.22);
            int einsMin = (int) Math.round(h * 0.18);
            int abstandAlt = logo != null ? (int) Math.round(h * 0.16) : 0;
            int abstandEng = logo != null ? (int) Math.round(h * 0.10) : 0;

            // Stufe 1: wie bisher.
            for (int gr = gross; gr >= minAlt; gr--) {
                Aufteilung a = einzeilig(mg, logo, name, maxW, h, 0.45, abstandAlt, gr);
                if (a != null) return a;
            }
            // Stufe 2: zwei Zeilen.
            for (double anteil : LOGO_ANTEILE_LANG) {
                for (int gr = zweiGross; gr >= zweiMin; gr--) {
                    Aufteilung a = zweizeilig(mg, logo, name, maxW, h, anteil, abstandEng, gr);
                    if (a != null) return a;
                }
            }
            // Stufe 3: eine Zeile, kleinere Schrift, Logo nicht unter 30 %.
            for (double anteil : LOGO_ANTEILE_EINZEILIG) {
                for (int gr = minAlt; gr >= einsMin; gr--) {
                    Aufteilung a = einzeilig(mg, logo, name, maxW, h, anteil, abstandEng, gr);
                    if (a != null) return a;
                }
            }
            // Stufe 4: passt gar nicht - alte Regel, Name kuerzen.
            int[] lg = logoGroesse(logo, maxW, h, 0.45);
            int platz = Math.max(1, maxW - lg[0] - abstandAlt);
            Font font = namensSchrift(minAlt);
            FontMetrics fm = mg.getFontMetrics(font);
            String text = name;
            while (fm.stringWidth(text) > platz && text.length() > 1) {
                text = text.substring(0, text.length() - 2).stripTrailing() + "…";
            }
            return new Aufteilung(lg[0], lg[1], abstandAlt, font, fm, java.util.List.of(text));
        } finally {
            mg.dispose();
        }
    }

    private static Aufteilung einzeilig(Graphics2D mg, BufferedImage logo, String name, int maxW, int h,
                                        double anteil, int abstand, int groesse) {
        int[] lg = logoGroesse(logo, maxW, h, anteil);
        int platz = Math.max(1, maxW - lg[0] - abstand);
        Font font = namensSchrift(groesse);
        FontMetrics fm = mg.getFontMetrics(font);
        if (fm.stringWidth(name) > platz) return null;
        return new Aufteilung(lg[0], lg[1], abstand, font, fm, java.util.List.of(name));
    }

    private static Aufteilung zweizeilig(Graphics2D mg, BufferedImage logo, String name, int maxW, int h,
                                         double anteil, int abstand, int groesse) {
        Font font = namensSchrift(groesse);
        FontMetrics fm = mg.getFontMetrics(font);
        // Beide Zeilen muessen in die Hoehe passen.
        if (2 * (fm.getAscent() + fm.getDescent()) > h) return null;
        String[] beste = null;
        int besteBreite = Integer.MAX_VALUE;
        for (int i = name.indexOf(' '); i > 0; i = name.indexOf(' ', i + 1)) {
            String oben = name.substring(0, i).strip();
            String unten = name.substring(i + 1).strip();
            if (oben.isEmpty() || unten.isEmpty()) continue;
            int breite = Math.max(fm.stringWidth(oben), fm.stringWidth(unten));
            if (breite < besteBreite) {
                besteBreite = breite;
                beste = new String[] {oben, unten};
            }
        }
        if (beste == null) return null;
        int[] lg = logoGroesse(logo, maxW, h, anteil);
        int platz = Math.max(1, maxW - lg[0] - abstand);
        if (besteBreite > platz) return null;
        return new Aufteilung(lg[0], lg[1], abstand, font, fm, java.util.List.of(beste[0], beste[1]));
    }

    /** Logo-Breite und -Hoehe: hoechstens h hoch und anteil * maxW breit. Ohne Logo 0 x 0. */
    private static int[] logoGroesse(BufferedImage logo, int maxW, int h, double anteil) {
        if (logo == null) return new int[] {0, 0};
        double f = Math.min((double) h / logo.getHeight(), maxW * anteil / logo.getWidth());
        return new int[] {
                Math.max(1, (int) Math.round(logo.getWidth() * f)),
                Math.max(1, (int) Math.round(logo.getHeight() * f))};
    }

    /**
     * Logo und Ladenname nebeneinander in einem Bild, der Name in der eigenen
     * Farbe. Apple faerbt logoText immer in der Textfarbe der Karte - eine
     * eigene Farbe fuer den Namen geht nur, wenn er im Bild steckt.
     *
     * Hoechstens maxW x h (Apple: 160 x 50 pt). Schrift so gross wie Apples
     * eigener logoText; reicht der Platz nicht, siehe {@link #aufteilen}. Das
     * Bild ist nur so breit wie sein Inhalt, damit die Kopffelder rechts
     * daneben ihren Platz behalten.
     */
    static BufferedImage logoMitName(BufferedImage logo, String name, Color farbe, int maxW, int h) {
        Aufteilung a = aufteilen(logo, name, maxW, h);
        int logoW = a.logoW();
        int logoH = a.logoH();
        int abstand = a.abstand();
        FontMetrics fm = a.fm();

        int w = Math.min(maxW, logoW + abstand + a.textBreite() + 2);
        BufferedImage img = new BufferedImage(Math.max(1, w), h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        if (logo != null) {
            g.drawImage(halbiereBisPasst(logo, logoW, logoH), 0, (h - logoH) / 2, logoW, logoH, null);
        }
        g.setFont(a.font());
        g.setColor(farbe);
        if (a.zeilen().size() == 1) {
            g.drawString(a.zeilen().get(0), logoW + abstand, (h + fm.getAscent() - fm.getDescent()) / 2);
        } else {
            // Zwei Zeilen als Block senkrecht mittig.
            int zeile = fm.getAscent() + fm.getDescent();
            int oben = (h - 2 * zeile) / 2;
            g.drawString(a.zeilen().get(0), logoW + abstand, oben + fm.getAscent());
            g.drawString(a.zeilen().get(1), logoW + abstand, oben + zeile + fm.getAscent());
        }
        g.dispose();
        return img;
    }

    // --- ICON FÜR DIE PUSH-BENACHRICHTIGUNG ---
    // Reihenfolge: Laden-Logo auf der Kartenfarbe, sonst platform-icon.png aus
    // dem Classpath (src/main/resources/static/, überlebt jeden Render-Deploy),
    // sonst ein einfarbiges Viereck. Das Icon erscheint auch in der Wallet-Liste
    // und auf dem Sperrbildschirm, nicht nur in der Benachrichtigung.
    private void generateIconImages(String logoUrl, String bgColor, Path templatePath) throws IOException {
        if (notBlank(logoUrl)) {
            try {
                BufferedImage logo = ladeBild("laden-icon", logoUrl);
                if (logo != null) {
                    Color bg = hexToColor(bgColor);
                    for (int i = 0; i < ICON_GROESSEN.length; i++) {
                        ImageIO.write(iconMitLogo(logo, bg, ICON_GROESSEN[i]), "PNG",
                                templatePath.resolve(ICON_DATEIEN[i]).toFile());
                    }
                    return;
                }
            } catch (Exception e) {
                log.warn("[WALLET] BILD-FALLBACK zweck=laden-icon -> Plattform-Icon statt Laden-Logo", e);
            }
        }

        try (InputStream in = getClass().getResourceAsStream("/static/platform-icon.png")) {
            if (in != null) {
                BufferedImage baseIcon = ImageIO.read(in);
                if (baseIcon != null) {
                    for (int i = 0; i < ICON_GROESSEN.length; i++) {
                        int s = ICON_GROESSEN[i];
                        ImageIO.write(resizeImage(baseIcon, s, s), "PNG",
                                templatePath.resolve(ICON_DATEIEN[i]).toFile());
                    }
                    return;
                }
            }
        } catch (Exception e) {
            // Falls Lesen/Skalieren fehlschlägt, geht es unten beim Fallback weiter
        }

        // Fallback: einfarbiges Viereck, falls platform-icon.png nicht im Classpath liegt
        for (int i = 0; i < ICON_GROESSEN.length; i++) {
            createColorIcon(bgColor, ICON_GROESSEN[i],
                    templatePath.resolve(ICON_DATEIEN[i]).toString());
        }
    }

    /**
     * Zeichnet das Laden-Logo mittig auf ein Quadrat in der Kartenfarbe.
     *
     * <p>Das Icon ist quadratisch, die meisten Laden-Logos sind breit. Blosses
     * Skalieren würde aus einem 480x150-Logo einen 29x9-Streifen machen - hier
     * bleibt das Seitenverhältnis erhalten und der Rest ist Kartenfarbe.
     */
    static BufferedImage iconMitLogo(BufferedImage logo, Color bg, int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setColor(bg);
        // Volle Flaeche: iOS rundet die Ecken selbst. Runden wir zusaetzlich,
        // liegt eine zweite Rundung auf der ersten.
        g.fillRect(0, 0, size, size);

        // Rand, damit das Logo nicht an den gerundeten Ecken des Systems klebt
        int innen = Math.max(1, (int) Math.round(size * 0.78));
        double faktor = Math.min((double) innen / logo.getWidth(), (double) innen / logo.getHeight());
        int w = Math.max(1, (int) Math.round(logo.getWidth() * faktor));
        int h = Math.max(1, (int) Math.round(logo.getHeight() * faktor));
        g.drawImage(halbiereBisPasst(logo, w, h), (size - w) / 2, (size - h) / 2, w, h, null);
        g.dispose();
        return img;
    }

    /**
     * Verkleinert schrittweise um jeweils die Haelfte, bis das Ziel nah ist.
     *
     * Ein 480 breites Logo in einem Rutsch auf 23 Pixel zu ziehen ueberspringt
     * fast jede Pixelreihe - Schrift franst aus. Mehrere halbe Schritte mitteln
     * dagegen, das kostet hier nichts und ist bei 29 Pixeln der Unterschied
     * zwischen lesbar und Brei.
     */
    private static BufferedImage halbiereBisPasst(BufferedImage bild, int zielW, int zielH) {
        BufferedImage aktuell = bild;
        while (aktuell.getWidth() > zielW * 2 && aktuell.getHeight() > zielH * 2) {
            int w = Math.max(zielW, aktuell.getWidth() / 2);
            int h = Math.max(zielH, aktuell.getHeight() / 2);
            BufferedImage kleiner = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = kleiner.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(aktuell, 0, 0, w, h, null);
            g.dispose();
            aktuell = kleiner;
        }
        return aktuell;
    }

    // -- Fortschritts-Streifen ------------------------------------------------

    /**
     * Wie voll die Karte ist, als Anteil zwischen 0 und 1.
     *
     * <p>Stempelkarte: Stempel durch Schwelle. Punktekarte: Punktestand durch
     * die naechste Praemie aus dem Katalog - dieselbe Zeile, die auch auf der
     * Karte steht, damit Balken und Text nicht auseinanderlaufen.
     */
    double fortschritt(Card card, CustomerCard cc) {
        if (card.getType() == com.example.stemplekarte.model.CardType.POINTS) {
            var ziel = com.example.stemplekarte.service.RewardService
                    .naechstesZiel(rewardService.list(card), cc.getPointsX100());
            if (ziel == null) return 0.0;
            return anteil(cc.getPointsX100(), ziel.getCostPointsX100());
        }
        return anteil(cc.getStamps(), card.getRewardThreshold());
    }

    /** Gedeckelt auf 0..1; ein Ziel von 0 oder weniger gilt als voll. */
    static double anteil(long stand, long ziel) {
        if (ziel <= 0) return 1.0;
        if (stand <= 0) return 0.0;
        return Math.min(1.0, (double) stand / ziel);
    }

    /**
     * Willkommensbild als Streifen. Laesst es sich nicht laden, bleibt der
     * Streifen weg - genau wie eine gesperrte Karte ohne Bild. Ein Platzhalter
     * waere schlechter als nichts.
     */
    private void generateWillkommensStreifen(String bildUrl, Path templatePath) throws IOException {
        BufferedImage foto;
        try {
            foto = ladeBild("willkommen-bild", bildUrl);
        } catch (Exception e) {
            log.warn("[WALLET] BILD-FALLBACK zweck=willkommen-bild -> kein Streifen", e);
            return;
        }
        int[][] masse = {{375, 144}, {750, 288}, {1125, 432}};
        String[] namen = {"strip.png", "strip@2x.png", "strip@3x.png"};
        for (int i = 0; i < masse.length; i++) {
            ImageIO.write(renderFoto(foto, masse[i][0], masse[i][1], false), "PNG",
                    templatePath.resolve(namen[i]).toFile());
        }
    }

    private void generateFortschrittStreifen(String stil, double anteil, String akzentFarbe,
                                             String stripImageUrl, Path templatePath) throws IOException {
        BufferedImage foto = null;
        if ("foto".equalsIgnoreCase(stil)) {
            if (notBlank(stripImageUrl)) {
                try {
                    foto = ladeBild("streifen-foto", stripImageUrl);
                } catch (Exception e) {
                    log.warn("[WALLET] BILD-FALLBACK zweck=streifen-foto -> Balken statt Foto", e);
                }
            }
            // Ohne Bild bleibt der Streifen nicht leer: der Balken zeigt
            // denselben Stand und die Felder sitzen weiter richtig.
            if (foto == null) stil = "balken";
        }

        Color akzent = hexToColor(notBlank(akzentFarbe) ? akzentFarbe : "#FAC875");
        int[][] masse = {{375, 144}, {750, 288}, {1125, 432}};
        String[] namen = {"strip.png", "strip@2x.png", "strip@3x.png"};
        for (int i = 0; i < masse.length; i++) {
            int w = masse[i][0], h = masse[i][1];
            BufferedImage img = switch (stil.toLowerCase()) {
                case "ring" -> renderRing(anteil, akzent, w, h);
                case "fuellstand" -> renderFuellstand(anteil, akzent, w, h);
                case "foto" -> renderFoto(foto, w, h);
                default -> renderBalken(anteil, akzent, w, h);
            };
            ImageIO.write(img, "PNG", templatePath.resolve(namen[i]).toFile());
        }
    }

    private static Graphics2D leinwand(BufferedImage img) {
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        return g;
    }

    /** Waagerechter Balken, links gefuellt. Hintergrund bleibt durchsichtig. */
    static BufferedImage renderBalken(double anteil, Color akzent, int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = leinwand(img);
        int randX = Math.round(w * 0.06f);
        int hoehe = Math.max(4, Math.round(h * 0.16f));
        // Unteres Drittel: darueber zeigt iOS das primaere Feld an.
        int y = Math.round(h * 0.68f);
        int breite = w - 2 * randX;
        int bogen = hoehe;

        g.setColor(new Color(255, 255, 255, 64));
        g.fillRoundRect(randX, y, breite, hoehe, bogen, bogen);
        int gefuellt = (int) Math.round(breite * Math.max(0, Math.min(1, anteil)));
        if (gefuellt > 0) {
            g.setColor(akzent);
            g.fillRoundRect(randX, y, Math.max(hoehe, gefuellt), hoehe, bogen, bogen);
        }
        g.dispose();
        return img;
    }

    /** Ring rechts, Text hat links Platz. */
    static BufferedImage renderRing(double anteil, Color akzent, int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = leinwand(img);
        int durchmesser = Math.round(h * 0.62f);
        int x = w - durchmesser - Math.round(w * 0.07f);
        int y = (h - durchmesser) / 2;
        int dicke = Math.max(3, Math.round(durchmesser * 0.16f));

        g.setStroke(new java.awt.BasicStroke(dicke, java.awt.BasicStroke.CAP_ROUND,
                java.awt.BasicStroke.JOIN_ROUND));
        g.setColor(new Color(255, 255, 255, 64));
        g.drawOval(x, y, durchmesser, durchmesser);

        int winkel = (int) Math.round(360 * Math.max(0, Math.min(1, anteil)));
        if (winkel > 0) {
            g.setColor(akzent);
            // Start oben, im Uhrzeigersinn - so liest man einen Fortschritt.
            g.drawArc(x, y, durchmesser, durchmesser, 90, -winkel);
        }
        g.dispose();
        return img;
    }

    /** Welle, die mit dem Stand steigt. */
    static BufferedImage renderFuellstand(double anteil, Color akzent, int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = leinwand(img);
        double a = Math.max(0, Math.min(1, anteil));
        // Auch bei 0 bleibt ein Streifen am Boden stehen, sonst sieht die
        // Karte am Anfang aus, als waere das Bild nicht geladen.
        double hoeheAnteil = 0.08 + a * 0.84;
        double pegel = h * (1 - hoeheAnteil);
        double wellenHoehe = h * 0.07;

        java.awt.geom.Path2D p = new java.awt.geom.Path2D.Double();
        p.moveTo(0, pegel);
        for (int x = 0; x <= w; x += Math.max(1, w / 60)) {
            double y = pegel + Math.sin((double) x / w * Math.PI * 3) * wellenHoehe;
            p.lineTo(x, y);
        }
        p.lineTo(w, h);
        p.lineTo(0, h);
        p.closePath();

        g.setColor(new Color(akzent.getRed(), akzent.getGreen(), akzent.getBlue(), 90));
        g.translate(0, h * 0.05);
        g.fill(p);
        g.translate(0, -h * 0.05);
        g.setColor(akzent);
        g.fill(p);
        g.dispose();
        return img;
    }

    /**
     * Foto als Streifen, mittig zugeschnitten und links abgedunkelt.
     *
     * <p>Ueber dem Streifen liegen die Felder des Passes. Ohne die dunkle
     * Seite verschwindet weisse Schrift auf hellen Stellen des Fotos.
     */
    static BufferedImage renderFoto(BufferedImage foto, int w, int h) {
        return renderFoto(foto, w, h, true);
    }

    /** abdunkeln=false fuer Streifen ohne Text darueber (Willkommensbild). */
    static BufferedImage renderFoto(BufferedImage foto, int w, int h, boolean abdunkeln) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = leinwand(img);

        double faktor = Math.max((double) w / foto.getWidth(), (double) h / foto.getHeight());
        int bw = Math.max(1, (int) Math.round(foto.getWidth() * faktor));
        int bh = Math.max(1, (int) Math.round(foto.getHeight() * faktor));
        g.drawImage(foto, (w - bw) / 2, (h - bh) / 2, bw, bh, null);

        if (abdunkeln) {
            g.setPaint(new java.awt.GradientPaint(0, 0, new Color(0, 0, 0, 170),
                    w * 0.7f, 0, new Color(0, 0, 0, 0)));
            g.fillRect(0, 0, w, h);
        }
        g.dispose();
        return img;
    }

    private void createTextLogo(String text, String bgColor, int width, int height,
                                String outputPath) throws IOException {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(0, 0, 0, 0));
        g.fillRect(0, 0, width, height);
        g.setColor(Color.WHITE);
        TextLogo t = textLogoAufteilen(text, width, height);
        g.setFont(t.font());
        FontMetrics fm = g.getFontMetrics();
        int x = (width - fm.stringWidth(t.text())) / 2;
        int y = (height + fm.getAscent() - fm.getDescent()) / 2;
        g.drawString(t.text(), Math.max(0, x), y);
        g.dispose();
        ImageIO.write(img, "PNG", Paths.get(outputPath).toFile());
    }

    record TextLogo(Font font, String text) {}

    /**
     * Schrift und Text fuer das Text-Logo (kein Logo-Bild, keine Namensfarbe).
     * Vorher: Schrift immer h/2, gekuerzt nur nach Zeichenzahl (ab 16 auf
     * 13 + ".."). Breite Namen liefen rechts aus dem Bild - seit dem
     * Kartennamen (bis 20 Zeichen) haeufiger. Jetzt: wie bisher, wenn es
     * passt; sonst Schrift kleiner bis 0,22 h, erst darunter "…".
     */
    static TextLogo textLogoAufteilen(String text, int width, int height) {
        BufferedImage mess = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D mg = mess.createGraphics();
        try {
            int min = (int) Math.round(height * 0.22);
            for (int gr = height / 2; gr >= min; gr--) {
                Font font = namensSchrift(gr);
                if (mg.getFontMetrics(font).stringWidth(text) <= width) return new TextLogo(font, text);
            }
            Font font = namensSchrift(min);
            FontMetrics fm = mg.getFontMetrics(font);
            String kurz = text;
            while (fm.stringWidth(kurz) > width && kurz.length() > 1) {
                kurz = kurz.substring(0, kurz.length() - 2).stripTrailing() + "…";
            }
            return new TextLogo(font, kurz);
        } finally {
            mg.dispose();
        }
    }

    private void createColorIcon(String bgColor, int size, String outputPath) throws IOException {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(hexToColor(bgColor));
        g.fillRect(0, 0, size, size);
        g.dispose();
        ImageIO.write(img, "PNG", Paths.get(outputPath).toFile());
    }

    private BufferedImage resizeImage(BufferedImage original, int maxWidth, int maxHeight) {
        double aspectOriginal = (double) original.getWidth() / original.getHeight();
        double aspectTarget = (double) maxWidth / maxHeight;

        int targetWidth = maxWidth;
        int targetHeight = maxHeight;

        if (aspectOriginal > aspectTarget) {
            targetHeight = (int) (maxWidth / aspectOriginal);
        } else {
            targetWidth = (int) (maxHeight * aspectOriginal);
        }

        BufferedImage resized = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = resized.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);

        g.drawImage(original, 0, 0, targetWidth, targetHeight, null);
        g.dispose();

        return resized;
    }

    // ── Hilfsmethoden ─────────────────────────────────────────────────────────

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private Color hexToColor(String hex) {
        if (hex == null || !hex.startsWith("#")) return new Color(60, 52, 137);
        try {
            int r = Integer.parseInt(hex.substring(1, 3), 16);
            int g = Integer.parseInt(hex.substring(3, 5), 16);
            int b = Integer.parseInt(hex.substring(5, 7), 16);
            return new Color(r, g, b);
        } catch (Exception e) {
            return new Color(60, 52, 137);
        }
    }

    private String hexToRgb(String hex) {
        if (hex == null || !hex.startsWith("#")) return "rgb(60,52,137)";
        try {
            int r = Integer.parseInt(hex.substring(1, 3), 16);
            int g = Integer.parseInt(hex.substring(3, 5), 16);
            int b = Integer.parseInt(hex.substring(5, 7), 16);
            return "rgb(%d,%d,%d)".formatted(r, g, b);
        } catch (Exception e) {
            return "rgb(60,52,137)";
        }
    }
}