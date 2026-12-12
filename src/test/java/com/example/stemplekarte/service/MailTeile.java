package com.example.stemplekarte.service;

import jakarta.mail.BodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

/**
 * Liest die Teile einer verschickten Mail. Seit Dezember 2026 hat jede Mail
 * einen Klartext- und einen HTML-Teil (EmailService.send), getContent() ist
 * also kein String mehr.
 */
final class MailTeile {

    private MailTeile() {}

    static String html(MimeMessage m) throws Exception {
        return teil(m, "text/html");
    }

    static String text(MimeMessage m) throws Exception {
        return teil(m, "text/plain");
    }

    private static String teil(MimeMessage m, String typ) throws Exception {
        MimeMultipart teile = (MimeMultipart) m.getContent();
        for (int i = 0; i < teile.getCount(); i++) {
            BodyPart b = teile.getBodyPart(i);
            if (b.getDataHandler().getContentType().toLowerCase().startsWith(typ)) {
                return (String) b.getContent();
            }
        }
        throw new AssertionError("Mail ohne Teil " + typ);
    }
}
