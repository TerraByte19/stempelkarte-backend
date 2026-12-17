package com.example.stemplekarte.wallet;

import com.cloudinary.Cloudinary;
import com.cloudinary.Transformation;
import com.cloudinary.utils.ObjectUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Base64;
import java.util.Map;

/**
 * Lädt Bilder zu Cloudinary hoch und formatiert sie automatisch passend
 * für Apple/Google Wallet. Bilder überleben so jeden Render-Deploy.
 */
@Service
public class CloudinaryService {

    private static final Logger log = LoggerFactory.getLogger(CloudinaryService.class);

    private final Cloudinary cloudinary;

    public CloudinaryService(Cloudinary cloudinary) {
        this.cloudinary = cloudinary;
    }

    // ORIGINAL = unbeschnittenes Ausgangsbild (nur auf max. Kantenlaenge
    // begrenzt), damit der Inhaber Logo/Stempel spaeter erneut zuschneiden
    // kann, ohne die Datei neu hochzuladen.
    public enum ImageType { LOGO, HERO, STAMP, STRIP, NEWSLETTER, ORIGINAL }

    // Maximale Bildgröße (dekodierte Bytes). Schützt vor riesigen Uploads,
    // die Cloudinary-Kosten + Server-Speicher belasten würden. 5 MB ist für
    // Logos/Hero/Newsletter-Bilder mehr als genug.
    private static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024; // 5 MB

    /** Groesse und Zuschnitt je Bildart (Cloudinary-Transformation). */
    static Transformation<?> zuschnitt(ImageType type) {
        return switch (type) {
            case LOGO -> new Transformation<>()
                    .width(660).height(660)
                    .crop("pad")
                    .background("transparent")
                    // Kein Rand mehr: border("12px_solid_white") legte einen
                    // weissen Ring um jedes Logo, der im iPhone-Wallet sichtbar
                    // war und den der Laden nicht abschalten konnte.
                    .radius("max")
                    .quality("auto").fetchFormat("png");
            case HERO -> new Transformation<>()
                    .width(1125).height(369).crop("fill").gravity("center")
                    .quality("auto").fetchFormat("png");
            case STAMP -> new Transformation<>()
                    .width(400).height(400)
                    .crop("fill")
                    .gravity("center")     // zentriert den Ausschnitt
                    .quality("auto").fetchFormat("png");
            // Newsletter-Bilder: NICHT zuschneiden, nur auf max. Breite
            // begrenzen. crop("limit") behält das Seitenverhältnis und
            // verkleinert nur, wenn das Bild breiter als 1000px ist —
            // so wird nichts abgeschnitten.
            // Streifen im Apple-Pass: 375x144 Punkte, also 1125x432 Pixel.
            case STRIP -> new Transformation<>()
                    .width(1125).height(432).crop("fill").gravity("center")
                    .quality("auto").fetchFormat("png");
            case NEWSLETTER -> new Transformation<>()
                    .width(1000).crop("limit")
                    .quality("auto").fetchFormat("jpg");
            // Original: nichts abschneiden, nur auf max. 1600px Kante
            // begrenzen, PNG (Transparenz bleibt fuer spaeteres Zuschneiden).
            case ORIGINAL -> new Transformation<>()
                    .width(1600).height(1600).crop("limit")
                    .quality("auto").fetchFormat("png");
        };
    }

    /**
     * Lädt ein Base64-Bild hoch, formatiert es passend zum Typ und gibt die
     * öffentliche HTTPS-URL zurück.
     *
     * @param base64    reines Base64 (ohne data:-Präfix)
     * @param publicId  eindeutiger Name, z.B. "logo-CARD-1234"
     * @param type      bestimmt Größe und Zuschnitt
     */
    public String upload(String base64, String publicId, ImageType type) {
        try {
            if (base64 == null || base64.isBlank()) {
                throw new IllegalArgumentException("Kein Bild übermittelt");
            }
            // Schneller Vorab-Check über die Base64-Länge: Base64 ist ~4/3 so
            // groß wie die Rohdaten. So lehnen wir Riesen-Uploads ab, BEVOR wir
            // sie überhaupt komplett dekodieren.
            long approxBytes = (long) (base64.length() * 3L / 4L);
            if (approxBytes > MAX_IMAGE_BYTES) {
                throw new IllegalArgumentException(
                        "Bild zu groß (max. " + (MAX_IMAGE_BYTES / (1024 * 1024)) + " MB)");
            }

            byte[] bytes = Base64.getDecoder().decode(base64);

            // Exakte Prüfung nach dem Dekodieren (Sicherheitsnetz)
            if (bytes.length > MAX_IMAGE_BYTES) {
                throw new IllegalArgumentException(
                        "Bild zu groß (max. " + (MAX_IMAGE_BYTES / (1024 * 1024)) + " MB)");
            }

            Transformation<?> transformation = zuschnitt(type);

            String folder = switch (type) {
                case LOGO  -> "stampit/logos";
                case HERO  -> "stampit/heroes";
                case STAMP -> "stampit/stamps";
                case STRIP -> "stampit/strips";
                case NEWSLETTER -> "stampit/newsletters";
                case ORIGINAL -> "stampit/originals";
            };

            // WICHTIG: transformation.generate() wandelt das Objekt in einen String um,
            // wodurch die API-Signatur korrekt berechnet wird.
            Map<?, ?> result = cloudinary.uploader().upload(bytes, ObjectUtils.asMap(
                    "public_id", publicId,
                    "folder", folder,
                    "overwrite", true,
                    "invalidate", true,
                    "resource_type", "image",
                    "transformation", transformation.generate()
            ));

            String url = (String) result.get("secure_url");
            log.info("Cloudinary Upload OK ({}): {}", type, url);
            return url;
        } catch (IllegalArgumentException e) {
            // Validierungsfehler (z.B. zu groß / leer) sauber durchreichen,
            // damit der Nutzer die echte Meldung sieht.
            log.warn("Bild-Upload abgelehnt ({}): {}", type, e.getMessage());
            throw e;
        } catch (Exception e) {
            log.error("Cloudinary Upload fehlgeschlagen ({}): {}", type, e.getMessage());
            throw new RuntimeException("Bild-Upload fehlgeschlagen: " + e.getMessage(), e);
        }
    }

    // Nur Bilder, die Stampit selbst hochgeladen hat: .../upload/[...]/v123/stampit/<ordner>/<name>.<endung>
    private static final java.util.regex.Pattern EIGENES_BILD = java.util.regex.Pattern.compile(
            "^https://res\\.cloudinary\\.com/[^/]+/image/upload/(?:.*/)?v\\d+/(stampit/[A-Za-z0-9_\\-/]+)\\.[A-Za-z0-9]+$");

    /**
     * public_id eines von Stampit hochgeladenen Bildes, sonst null (fremde
     * Adresse, anderer Ordner, kaputt). Nur was hier erkannt wird, darf
     * geloescht werden.
     */
    public static String publicIdAus(String url) {
        if (url == null || url.isBlank()) return null;
        java.util.regex.Matcher m = EIGENES_BILD.matcher(url.strip());
        if (!m.matches()) return null;
        String id = m.group(1);
        return id.contains("//") ? null : id;
    }

    /**
     * Loescht ein Bild bei Cloudinary (Laden geloescht, Original ersetzt). Wirft nie:
     * false = nicht geloescht (fremde Adresse, Fehler) - dann bleibt das Bild
     * liegen und wird geloggt, die Loeschung der Daten laeuft trotzdem.
     */
    public boolean loesche(String url) {
        return loescheDatei(publicIdAus(url));
    }

    /** Wie {@link #loesche}, mit der Kennung bei Cloudinary (stampit/ordner/name) statt der Adresse. */
    public boolean loescheDatei(String publicId) {
        if (publicId == null || !publicId.startsWith("stampit/")) return false;
        // Ohne Schluessel (lokal, Tests) gar nicht erst anfragen.
        if (cloudinary.config != null
                && (cloudinary.config.apiSecret == null || cloudinary.config.apiSecret.isBlank())) {
            log.warn("Cloudinary: Bild {} nicht geloescht: kein Schluessel", publicId);
            return false;
        }
        try {
            Map<?, ?> r = cloudinary.uploader().destroy(publicId, ObjectUtils.asMap(
                    "resource_type", "image", "invalidate", true));
            Object ergebnis = r == null ? null : r.get("result");
            // "not found" = schon weg, zaehlt als erledigt.
            boolean ok = "ok".equals(ergebnis) || "not found".equals(ergebnis);
            if (!ok) log.warn("Cloudinary: Bild {} nicht geloescht: {}", publicId, ergebnis);
            return ok;
        } catch (Exception e) {
            log.warn("Cloudinary: Bild {} nicht geloescht: {}", publicId, e.getMessage());
            return false;
        }
    }
}