package com.example.stemplekarte.controller;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;

import java.io.IOException;

/**
 * Betrag in Cent: nur eine ganze JSON-Zahl. Jackson macht sonst aus 19.99
 * still 19, aus 1e3 tausend und aus "1250" eine Zahl - ein Geraet, das Euro
 * statt Cent schickt, wuerde dann falsch buchen statt abgewiesen.
 *
 * Haengt an den Feldern der Guthaben-Endpunkte und nicht am ObjectMapper:
 * alte Apps duerfen an den bestehenden Endpunkten weiter schicken, was sie
 * immer geschickt haben.
 */
public class GanzeCents extends JsonDeserializer<Long> {

    @Override
    public Long deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
        if (!p.hasToken(JsonToken.VALUE_NUMBER_INT)) {
            return (Long) ctxt.handleUnexpectedToken(Long.class, p);
        }
        return p.getLongValue();
    }
}
