package com.example.stemplekarte.service;

import com.example.stemplekarte.i18n.Texts;

import java.util.Map;

/**
 * Die Haken-Saetze zu AGB und AVV, wie der Laden sie sieht (Rechtspruefung
 * Frage 3, 4 und 27). Gespeichert wird im ZustimmungNachweis der Satz in der
 * Sprache der Oberflaeche - also das, was der Inhaber wirklich gelesen hat.
 *
 * <p>Muss zu den Texten im Frontend passen (src/i18n.anmeldung.js
 * anm_zustimmung mit anm_zustimmung_agb/avv, src/i18n.agb.js
 * zust_unternehmer und agb_dialog_haken; dort mit eingesetzten
 * Link-Woertern). Der Frontend-Test zustimmung.test.js prueft die deutschen
 * Saetze Wort fuer Wort gegen dieselben Strings wie ZustimmungTexteTest hier.
 * Wer einen Satz aendert, aendert ihn an beiden Stellen.
 *
 * <p>Nicht in Texts.java: das ist aus docs/i18n generiert und haelt die
 * Texte fuer Endkunden, diese hier sieht nur der Laden.
 */
public final class ZustimmungTexte {

    private ZustimmungTexte() {}

    /** Selbst-Anmeldung: AGB und AVV mit einem Haken, Deutsch als Vertragssprache. */
    static final Map<String, String> AGB_AVV = Map.of(
            "de", "Ich stimme den AGB und dem Vertrag zur Auftragsverarbeitung (AVV) zu. "
                    + "Vertragssprache ist Deutsch, beide Texte gibt es nur auf Deutsch.",
            "en", "I agree to the terms and conditions and the data processing agreement (AVV). "
                    + "The contract language is German, both texts are only available in German.",
            "ar", "أوافق على الشروط والأحكام العامة واتفاقية معالجة البيانات (AVV). "
                    + "لغة العقد هي الألمانية، والنصّان متوفران بالألمانية فقط.",
            "tr", "Genel İş Koşulları ile Veri İşleme Sözleşmesi (AVV) metnini kabul ediyorum. "
                    + "Sözleşme dili Almancadır, iki metin de yalnızca Almanca olarak mevcuttur.");

    /** Selbst-Anmeldung: eigener Haken fuer die Unternehmer-Eigenschaft (Frage 27). */
    static final Map<String, String> UNTERNEHMER = Map.of(
            "de", "Ich melde meinen Laden als Unternehmer an, nicht als Privatperson.",
            "en", "I am registering my shop as a business, not as a private individual.",
            "ar", "أسجّل متجري بصفتي تاجرًا، وليس بصفتي شخصًا عاديًا.",
            "tr", "İşletmemi özel kişi olarak değil, girişimci olarak kaydediyorum.");

    /**
     * Dialog nach dem Login: eigener Haken fuer die Unternehmer-Eigenschaft
     * (Frage 27). Anders als bei der Anmeldung "fuehre", nicht "melde an":
     * der Laden ist ja schon angemeldet.
     */
    static final Map<String, String> UNTERNEHMER_DIALOG = Map.of(
            "de", "Ich führe meinen Laden als Unternehmer, nicht als Privatperson.",
            "en", "I run my shop as a business, not as a private individual.",
            "ar", "أدير متجري بصفتي تاجرًا، وليس بصفتي شخصًا عاديًا.",
            "tr", "İşletmemi özel kişi olarak değil, girişimci olarak işletiyorum.");

    /** Dialog nach dem Login fuer Bestandslaeden (Frage 4). */
    static final Map<String, String> LOGIN_DIALOG = Map.of(
            "de", "Ich stimme den AGB und dem Vertrag zur Auftragsverarbeitung (AVV) zu. "
                    + "Sie gelten ab heute für meinen Laden.",
            "en", "I agree to the terms and conditions and the data processing agreement (AVV). "
                    + "They apply to my shop from today.",
            "ar", "أوافق على الشروط والأحكام العامة واتفاقية معالجة البيانات (AVV). "
                    + "وتسري على متجري اعتبارًا من اليوم.",
            "tr", "Genel İş Koşulları ile Veri İşleme Sözleşmesi (AVV) metnini kabul ediyorum. "
                    + "Bugünden itibaren işletmem için geçerlidir.");

    /** Alter Dialog ohne AVV (App vor diesem Stand). Gab es nur so, auf Deutsch gespeichert. */
    static final String LOGIN_DIALOG_NUR_AGB = "Ich habe die AGB gelesen und stimme zu";

    static String text(Map<String, String> saetze, String sprache) {
        return saetze.get(Texts.norm(sprache));
    }

    /** Beide Haken der Selbst-Anmeldung, je Zeile einer. */
    public static String anmeldung(String sprache) {
        return text(AGB_AVV, sprache) + "\n" + text(UNTERNEHMER, sprache);
    }

    /** Beide Haken des Dialogs nach dem Login, je Zeile einer. */
    public static String loginDialog(String sprache) {
        return text(LOGIN_DIALOG, sprache) + "\n" + text(UNTERNEHMER_DIALOG, sprache);
    }
}
