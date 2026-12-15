package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.GutscheinRepository;
import com.example.stemplekarte.repository.GuthabenKontoRepository;
import org.springframework.stereotype.Component;

/**
 * Nutzt ein Laden Guthaben? Freigeschaltet, oder es gibt noch Konten oder
 * offene Gutscheine: auch nach dem Abschalten liegt dort Geld der Kunden.
 * Dieselbe Regel, nach der das Dashboard den Bereich "Guthaben" zeigt.
 *
 * Jede Mail ueber Guthaben, die nicht aus einem Verkauf entsteht, fragt hier:
 * "Alle Geraete abmelden" hat auch ein Laden nur mit Stempelkarten.
 */
@Component
public class GuthabenNutzung {

    private final GuthabenSchalter schalter;
    private final GuthabenKontoRepository konten;
    private final GutscheinRepository gutscheine;

    public GuthabenNutzung(GuthabenSchalter schalter, GuthabenKontoRepository konten, GutscheinRepository gutscheine) {
        this.schalter = schalter;
        this.konten = konten;
        this.gutscheine = gutscheine;
    }

    /** In einer Transaktion aufrufen. */
    boolean nutzt(Shop shop) {
        return schalter.aktiv(shop) || konten.countByShopId(shop.getId()) > 0
                || gutscheine.anzahlOffenVonLaden(shop.getId()) > 0;
    }
}
