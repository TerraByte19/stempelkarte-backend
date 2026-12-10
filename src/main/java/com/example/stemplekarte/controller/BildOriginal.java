package com.example.stemplekarte.controller;

import com.example.stemplekarte.wallet.CloudinaryService;

/**
 * Das unbeschnittene Original zu einem frisch hochgeladenen Bild. Es ist nur
 * fuer "Ausschnitt bearbeiten" da und muss immer zum aktuellen Bild gehoeren:
 * ein liegen gebliebenes aelteres Original oeffnete dort sonst das alte Bild.
 */
final class BildOriginal {

    private BildOriginal() {}

    /**
     * @param base64  unbeschnittenes Bild, darf fehlen (aelteres Frontend, Foto zu gross)
     * @param vonUrl  Adresse des gespeicherten Originals, aus dem neu
     *                zugeschnitten wurde, sonst null
     * @param bisher  Original, das gerade gespeichert ist
     * @return Adresse des passenden Originals oder null = es gibt keines
     */
    static String zumNeuenBild(CloudinaryService cloudinary, String base64, String vonUrl,
                               String bisher, String publicId) {
        if (base64 != null && !base64.isBlank()) {
            try {
                return cloudinary.upload(base64, publicId, CloudinaryService.ImageType.ORIGINAL);
            } catch (IllegalArgumentException e) {
                // Zu gross (aelteres Frontend schickt jedes Handyfoto mit): der
                // fertige Ausschnitt ist schon oben, also nur ohne Original weiter.
                return null;
            }
        }
        // Nur vergleichen, nie uebernehmen: die Adresse kommt vom Client.
        return bisher != null && !bisher.isBlank() && bisher.equals(vonUrl) ? bisher : null;
    }
}
