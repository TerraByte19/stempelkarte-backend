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

    private static String sauber(String wert) {
        if (wert == null) return null;
        String w = wert.strip();
        if (w.isEmpty() || w.length() > MAX_LAENGE) return null;
        return w;
    }
}
