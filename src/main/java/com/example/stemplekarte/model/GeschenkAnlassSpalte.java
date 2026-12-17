package com.example.stemplekarte.model;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * Anlass als einfacher Text, aus demselben Grund wie GutscheinStatusSpalte
 * (keine CHECK-Regel, die ddl-auto nie erweitert). Ein Wert, den diese
 * Version nicht kennt (nach einem Zurueckrollen), ist Automatisch und kein
 * Fehler: am Anlass darf kein Geschenk scheitern.
 */
@Converter
public class GeschenkAnlassSpalte implements AttributeConverter<GeschenkAnlass, String> {

    @Override
    public String convertToDatabaseColumn(GeschenkAnlass a) { return a == null ? null : a.name(); }

    @Override
    public GeschenkAnlass convertToEntityAttribute(String s) {
        if (s == null) return null;
        for (GeschenkAnlass a : GeschenkAnlass.values()) if (a.name().equals(s)) return a;
        return null;
    }
}
