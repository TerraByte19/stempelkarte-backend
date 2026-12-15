package com.example.stemplekarte.service;

/**
 * Ein Laden mit offenem Kundengeld soll geloescht werden, ohne dass jemand
 * genau diesen Betrag bestaetigt hat. 409 mit code GUTHABEN_OFFEN und dem
 * Betrag (GlobalExceptionHandler): der Dialog zeigt ihn und fragt nach. Nicht
 * 403, darauf meldet das Frontend ab.
 */
public class GuthabenOffen extends RuntimeException {

    public static final String CODE = "GUTHABEN_OFFEN";

    private final long offenCents;

    public GuthabenOffen(long offenCents) {
        super("Kunden haben hier noch " + Geld.text(offenCents)
                + " Guthaben. Bitte den Betrag bestätigen, sonst wird nichts gelöscht.");
        this.offenCents = offenCents;
    }

    public long getOffenCents() { return offenCents; }

    /**
     * bestaetigt muss genau der aktuelle Betrag sein: hat sich seit dem
     * Oeffnen des Dialogs etwas geaendert, wird noch einmal gefragt.
     */
    public static void pruefe(long offen, Long bestaetigt) {
        if (offen > 0 && (bestaetigt == null || bestaetigt != offen)) throw new GuthabenOffen(offen);
    }
}
