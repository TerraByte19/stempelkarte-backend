package com.example.stemplekarte.model;

/** Was im Verlauf des Inhabers steht. Nie umbenennen: der Name liegt in der Datenbank. */
public enum GuthabenEreignisArt {
    /** Neuer Code fuer einen Gutschein, alle alten Links tot. */
    NEUER_CODE,
    /** Die Adresse der Kartenseite wurde am Geraet gezeigt. */
    KARTENLINK,
    GRENZE_GERAET,
    GRENZE_LADEN,
    GERAETE_ABGEMELDET
}
