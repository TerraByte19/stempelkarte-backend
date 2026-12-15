package com.example.stemplekarte.model;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** Art einer Buchung als einfacher Text, ohne CHECK-Regel: siehe GutscheinStatusSpalte. */
@Converter
public class GuthabenArtSpalte implements AttributeConverter<GuthabenArt, String> {

    @Override
    public String convertToDatabaseColumn(GuthabenArt a) { return a == null ? null : a.name(); }

    @Override
    public GuthabenArt convertToEntityAttribute(String s) { return s == null ? null : GuthabenArt.valueOf(s); }
}
