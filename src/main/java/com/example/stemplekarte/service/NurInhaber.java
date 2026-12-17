package com.example.stemplekarte.service;

/**
 * Am Scanner abgelehnt, im Dashboard des Inhabers erlaubt: 409 mit code
 * NUR_INHABER (GlobalExceptionHandler). Nicht 403, darauf meldet das Frontend
 * das Geraet ab.
 */
public class NurInhaber extends RuntimeException {
    public static final String CODE = "NUR_INHABER";

    NurInhaber(String text) { super(text); }
}
