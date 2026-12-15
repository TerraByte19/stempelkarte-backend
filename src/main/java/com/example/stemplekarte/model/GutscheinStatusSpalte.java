package com.example.stemplekarte.model;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * Status als einfacher Text. Absichtlich nicht @Enumerated: dazu legt
 * Hibernate eine CHECK-Regel mit den heutigen Werten an, und ddl-auto: update
 * erweitert sie nie - ein neuer Status liesse sich live nicht speichern
 * (siehe KartenTypSpalte). Fuer GuthabenBuchung.art gilt dasselbe.
 */
@Converter
public class GutscheinStatusSpalte implements AttributeConverter<GutscheinStatus, String> {

    @Override
    public String convertToDatabaseColumn(GutscheinStatus s) { return s == null ? null : s.name(); }

    @Override
    public GutscheinStatus convertToEntityAttribute(String s) { return s == null ? null : GutscheinStatus.valueOf(s); }
}
