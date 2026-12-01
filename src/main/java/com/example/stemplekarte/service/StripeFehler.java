package com.example.stemplekarte.service;

/** Stripe hat mit einem Fehler geantwortet oder war nicht erreichbar. */
public class StripeFehler extends RuntimeException {

    private final int status;
    private final String code;

    public StripeFehler(int status, String code, String meldung) {
        super(meldung);
        this.status = status;
        this.code = code;
    }

    /** HTTP-Status von Stripe, 0 = keine Antwort. */
    public int getStatus() { return status; }

    /** Fehlercode von Stripe, z. B. resource_missing. Kann null sein. */
    public String getCode() { return code; }

    public boolean nichtGefunden() { return status == 404; }
}
