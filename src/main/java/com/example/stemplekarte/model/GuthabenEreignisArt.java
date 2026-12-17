package com.example.stemplekarte.model;

/** Was im Verlauf des Inhabers steht. Nie umbenennen: der Name liegt in der Datenbank. */
public enum GuthabenEreignisArt {
    /** Neuer Code fuer einen Gutschein, alle alten Links tot. */
    NEUER_CODE,
    /** Die Adresse der Kartenseite wurde am Geraet gezeigt. */
    KARTENLINK,
    /** Verlorene oder kopierte Karte: neue Karte mit demselben Geld, die alte ist tot. */
    KARTE_ERSETZT,
    /** Tagesgrenze je Geraet bzw. des Ladens geaendert. Nur noch alte Eintraege: die Grenze gibt es seit 17.12.2026 nicht mehr. */
    GRENZE_GERAET,
    GRENZE_LADEN,
    GERAETE_ABGEMELDET
}
