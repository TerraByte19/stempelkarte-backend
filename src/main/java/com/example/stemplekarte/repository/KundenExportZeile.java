package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.CardType;

import java.time.Instant;
import java.time.LocalDate;

/**
 * Eine Zeile des CSV-Exports als reine Projektion (CustomerCardRepository
 * streamExport und streamExportKette). Bewusst keine Entities: die blieben bis zum Ende der
 * Transaktion im Persistenzkontext haengen, und bei 50.000 Kundenkarten
 * waere der Heap auf Render (rund 128 MB) schnell voll. Projektionen werden
 * nicht verwaltet und koennen nach dem Schreiben sofort weg.
 *
 * <p>Ohne interne IDs: die Kunden-ID oeffnet die Kundenseiten unter
 * /api/customer/{id}/... ohne Anmeldung und gehoert nicht in eine Datei,
 * die der Laden weitergibt.
 *
 * @param ersterBesuch erster Scan dieser Kundenkarte, nur bei Ketten gefuellt
 * @param ortId        Filiale dieses ersten Scans ("" = Hauptstandort), nur bei Ketten
 */
public record KundenExportZeile(String name, String email, boolean emailBestaetigt, String telefon,
                                LocalDate geburtstag, String karte, CardType art, boolean karteAktiv,
                                int stempel, long punkteX100, Integer paketRest, int einloesungen,
                                Instant angelegt, Instant letzterBesuch, boolean werbung, Instant werbungAm,
                                String sprache, Instant ersterBesuch, String ortId) {

    /** Ohne Filiale (kein Kette-Tarif): die Abfrage spart sich die Unterabfragen. */
    public KundenExportZeile(String name, String email, boolean emailBestaetigt, String telefon,
                             LocalDate geburtstag, String karte, CardType art, boolean karteAktiv,
                             int stempel, long punkteX100, Integer paketRest, int einloesungen,
                             Instant angelegt, Instant letzterBesuch, boolean werbung, Instant werbungAm,
                             String sprache) {
        this(name, email, emailBestaetigt, telefon, geburtstag, karte, art, karteAktiv, stempel, punkteX100,
                paketRest, einloesungen, angelegt, letzterBesuch, werbung, werbungAm, sprache, null, null);
    }
}
