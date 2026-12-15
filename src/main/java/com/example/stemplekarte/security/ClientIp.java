package com.example.stemplekarte.security;

import jakarta.servlet.http.HttpServletRequest;

/**
 * IP des Aufrufers fuer Drosseln an offenen Endpunkten.
 *
 * <p>Vorher nahmen die Controller die ERSTE Adresse aus X-Forwarded-For. Die
 * schreibt aber der Aufrufer selbst: wer bei jeder Anfrage eine andere
 * erfundene IP vorne hineinsetzt, lief an jeder IP-Drossel vorbei - auch an
 * der Login-Sperre gegen Passwort-Raten (Laden und Admin). In Produktion am
 * 10.12.2026 nachgestellt: die erfundene Adresse stand im Log.
 * Deshalb hier die einzige Stelle, die X-Forwarded-For liest.
 *
 * <p>Produktion: Cloudflare vor Render (Antworten tragen Server: cloudflare
 * und CF-RAY). Cloudflare setzt CF-Connecting-IP auf die echte Adresse und
 * ueberschreibt einen mitgeschickten Wert. Ohne den Header (direkt auf Render
 * oder lokal): die LETZTE Adresse in X-Forwarded-For - die haengt der
 * vorderste Proxy an, den der Aufrufer nicht beeinflusst. Sonst die
 * Verbindung.
 *
 * <p>Vertrauensannahme: CF-Connecting-IP wird ungeprueft geglaubt. Das
 * stimmt nur fuer Anfragen, die durch Cloudflare kommen. Wer den Render-Host
 * unter Umgehung von Cloudflare direkt anspricht, kann den Header selbst
 * setzen (keine Pruefung der Cloudflare-Adressbereiche). Deshalb taugt diese
 * IP NUR fuer weiche Drosseln als zusaetzliche Schicht. Was Missbrauch
 * wirklich begrenzt, haengt nicht an der IP: Deckel je Adresse in der
 * Datenbank (SelbstAnmeldung.mails, Shop.anmeldeHinweisAm) und das
 * Tageskontingent der Anmelde-Mails (SelbstAnmeldungService).
 */
public final class ClientIp {

    private ClientIp() {}

    /** Laenger ist keine IP (IPv6 mit Zone hat hoechstens ~45 Zeichen). */
    private static final int MAX_LAENGE = 64;

    /** Null nur ohne Anfrage (Tests). */
    public static String von(HttpServletRequest request) {
        if (request == null) return null;
        String cf = sauber(request.getHeader("CF-Connecting-IP"));
        if (cf != null) return cf;
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null) {
            String[] teile = forwarded.split(",");
            for (int i = teile.length - 1; i >= 0; i--) {
                String ip = sauber(teile[i]);
                if (ip != null) return ip;
            }
        }
        return request.getRemoteAddr();
    }

    /**
     * Der Schluessel fuer JEDE Drossel je Absender, auch die am Login. Fuer
     * Protokoll und Log dagegen von(): dort gehoert die volle Adresse hin.
     */
    public static String schluessel(HttpServletRequest request) {
        return netz(von(request));
    }

    /**
     * Die Adresse, unter der ein Anschluss gezaehlt wird: IPv4 ganz, IPv6 nur
     * das Netz (/64). Ein einziger Hausanschluss hat 2^64 IPv6-Adressen - nach
     * voller Adresse gezaehlt waere jeder Versuch ein neuer Anschluss. Wer im
     * selben WLAN sitzt, teilt sich damit den Zaehler, wie bei IPv4 schon immer.
     *
     * <p>Als IPv6 verpackte IPv4-Adressen (::ffff:203.0.113.7) zaehlen wie
     * IPv4. Ihr /64 waere fuer die ganze Welt dasselbe.
     */
    static String netz(String ip) {
        if (ip == null || ip.indexOf(':') < 0) return ip;
        try {
            // Mit Doppelpunkt nimmt Java den Text nur als Adresse, es fragt nie im DNS nach.
            int zone = ip.indexOf('%');
            byte[] b = java.net.InetAddress.getByName(zone < 0 ? ip : ip.substring(0, zone)).getAddress();
            if (b.length == 4) return java.net.InetAddress.getByAddress(b).getHostAddress();
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < 8; i += 2) s.append(Integer.toHexString((b[i] & 0xff) << 8 | b[i + 1] & 0xff)).append(':');
            return s.append(":/64").toString();
        } catch (java.net.UnknownHostException e) {
            return ip;
        }
    }

    private static String sauber(String wert) {
        if (wert == null) return null;
        String w = wert.strip();
        if (w.isEmpty() || w.length() > MAX_LAENGE) return null;
        return w;
    }
}
