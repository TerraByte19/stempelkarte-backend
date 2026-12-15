package com.example.stemplekarte.security;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Dieser Weg ist im Support-Zugang des Betreibers zu (SupportSperre): 409 mit
 * dem Text. Jede schreibende Adresse unter /api/shop steht in
 * SupportSchreibwegeTest entweder als erlaubt oder traegt diese Markierung.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface NichtImSupport {
    /** Der Text fuer den Bildschirm. */
    String value();
}
