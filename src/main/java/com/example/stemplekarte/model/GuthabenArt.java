package com.example.stemplekarte.model;

/**
 * Art einer Guthaben-Buchung.
 *
 * AUFLADUNG und ABBUCHUNG macht das Personal, GUTSCHEIN ist die erste
 * Gutschrift beim Einloesen eines Gutscheins, STORNO die Gegenbuchung zu
 * einer Aufladung oder Abbuchung.
 */
public enum GuthabenArt {
    AUFLADUNG,
    ABBUCHUNG,
    STORNO,
    GUTSCHEIN
}
