package com.example.stemplekarte.model;

/** Was im Verlauf des Inhabers steht. Nie umbenennen: der Name liegt in der Datenbank. */
public enum GuthabenEreignisArt {
    /** Neuer Code fuer einen Gutschein, alle alten Links tot. */
    NEUER_CODE,
    /** Die Adresse der Kartenseite wurde am Geraet gezeigt. */
    KARTENLINK,
    /** Verlorene oder kopierte Karte: neue Karte mit demselben Geld, die alte ist tot. */
    KARTE_ERSETZT,
    /** Tagesgrenze je Geraet geaendert. Nur noch alte Eintraege: die gibt es seit 17.12.2026 nicht mehr. */
    GRENZE_GERAET,
    /**
     * Tagesgrenze des Ladens geaendert. Bis 17.12.2026 die feste, seit 18.12.
     * die, die der Laden selbst festlegt; vorherCents/nachherCents null = keine.
     */
    GRENZE_LADEN,
    GERAETE_ABGEMELDET
}
