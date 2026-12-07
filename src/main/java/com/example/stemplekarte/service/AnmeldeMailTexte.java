package com.example.stemplekarte.service;

import com.example.stemplekarte.i18n.Texts;

import java.util.Map;

/**
 * Texte der beiden Mails der Selbst-Anmeldung (EmailService.sendAnmeldeMail),
 * in der Sprache, in der der Laden die Website gesehen hat.
 *
 * <p>Eigene Klasse statt Texts.java: die Mails an den Laden waren bisher nur
 * Deutsch, und Texts.java ist den Kundenseiten vorbehalten. Hier ist aber
 * die erste Mail, die ein neuer Laden je von uns bekommt - wer die Website
 * auf Tuerkisch gelesen hat, soll den Knopf auch auf Tuerkisch finden.
 *
 * <p>{1} = Stunden, die der Link gilt. Keine Geviertstriche (Hausregel).
 *
 * <p>Bewusst OHNE Ladennamen: die Mail geht an eine Adresse, die jeder ins
 * Formular tippen kann, und der Name kaeme ebenso ungeprueft aus dem
 * Formular. Mit "Hallo {name}" liesse sich unsere Absenderadresse fuer
 * Phishing-Text an Fremde nutzen ("Konto gesperrt: evil.example ...").
 * Deshalb auch kein {0} mehr in den Texten - AnmeldeMailTest prueft das.
 */
final class AnmeldeMailTexte {

    private AnmeldeMailTexte() {}

    record Text(String betreff, String ueberschrift, String text, String knopf) {}

    /** Hilfe bei vergessenem Passwort: die Absender-Adresse liest niemand. */
    static final String HILFE_MAIL = "info@stampit-app.de";

    private static final Map<String, Text> BESTAETIGEN = Map.of(
            "de", new Text(
                    "Bitte bestätige deine E-Mail - Stampit",
                    "Fast geschafft",
                    "Hallo,<br><br>danke für deine Anmeldung bei Stampit. Klick auf den Knopf, "
                            + "um deine E-Mail zu bestätigen und dein Passwort festzulegen. Danach bist du direkt "
                            + "in deinem Konto und richtest deine Karte in ein paar Minuten ein.<br><br>"
                            + "Der Link gilt {1} Stunden. Du hast dich nicht angemeldet? Dann ignoriere diese Mail einfach.",
                    "E-Mail bestätigen"),
            "en", new Text(
                    "Please confirm your email - Stampit",
                    "Almost done",
                    "Hello,<br><br>thanks for signing up for Stampit. Click the button to confirm "
                            + "your email and choose your password. You will go straight to your account and set up your card in a few minutes.<br><br>"
                            + "The link is valid for {1} hours. You did not sign up? Then just ignore this email.",
                    "Confirm email"),
            "tr", new Text(
                    "Lütfen e-postanı onayla - Stampit",
                    "Neredeyse bitti",
                    "Merhaba,<br><br>Stampit'e kaydolduğun için teşekkürler. E-postanı onaylamak ve "
                            + "şifreni belirlemek için düğmeye tıkla. Ardından doğrudan hesabına girersin ve kartını birkaç dakikada kurarsın.<br><br>"
                            + "Bağlantı {1} saat geçerlidir. Kaydolmadın mı? O zaman bu e-postayı dikkate alma.",
                    "E-postayı onayla"),
            "ar", new Text(
                    "يرجى تأكيد بريدك الإلكتروني - Stampit",
                    "اقتربت من الانتهاء",
                    "مرحبًا،<br><br>شكرًا لتسجيلك في Stampit. اضغط على الزر لتأكيد بريدك الإلكتروني واختيار كلمة المرور. "
                            + "بعدها تدخل مباشرة إلى حسابك وتجهّز بطاقتك في بضع دقائق.<br><br>"
                            + "الرابط صالح لمدة {1} ساعة. لم تسجّل بنفسك؟ تجاهل هذه الرسالة ببساطة.",
                    "تأكيد البريد الإلكتروني")
    );

    private static final Map<String, Text> SCHON_KONTO = Map.of(
            "de", new Text(
                    "Du hast schon ein Konto bei Stampit",
                    "Du hast schon ein Konto",
                    "Hallo,<br><br>gerade wollte sich jemand mit dieser E-Mail bei Stampit anmelden. "
                            + "Für diese E-Mail gibt es schon ein Konto. Melde dich einfach mit deinem Passwort an.<br><br>"
                            + "Passwort vergessen? Schreib uns an " + HILFE_MAIL + ", dann helfen wir dir.<br><br>"
                            + "Warst du das nicht? Dann ignoriere diese Mail. An deinem Konto hat sich nichts geändert.",
                    "Zum Login"),
            "en", new Text(
                    "You already have a Stampit account",
                    "You already have an account",
                    "Hello,<br><br>someone just tried to sign up for Stampit with this email. "
                            + "There is already an account for this email. Just log in with your password.<br><br>"
                            + "Forgot your password? Write to " + HILFE_MAIL + " and we will help you.<br><br>"
                            + "Was it not you? Then ignore this email. Nothing has changed in your account.",
                    "Go to login"),
            "tr", new Text(
                    "Stampit'te zaten bir hesabın var",
                    "Zaten bir hesabın var",
                    "Merhaba,<br><br>az önce biri bu e-postayla Stampit'e kaydolmak istedi. "
                            + "Bu e-posta için zaten bir hesap var. Şifrenle giriş yapman yeterli.<br><br>"
                            + "Şifreni mi unuttun? " + HILFE_MAIL + " adresine yaz, sana yardım edelim.<br><br>"
                            + "Sen değil miydin? O zaman bu e-postayı dikkate alma. Hesabında hiçbir şey değişmedi.",
                    "Girişe git"),
            "ar", new Text(
                    "لديك حساب في Stampit بالفعل",
                    "لديك حساب بالفعل",
                    "مرحبًا،<br><br>حاول شخص ما للتو التسجيل في Stampit بهذا البريد الإلكتروني. "
                            + "يوجد حساب لهذا البريد بالفعل. سجّل الدخول بكلمة مرورك ببساطة.<br><br>"
                            + "نسيت كلمة المرور؟ اكتب لنا على " + HILFE_MAIL + " وسنساعدك.<br><br>"
                            + "لم تكن أنت؟ تجاهل هذه الرسالة إذن. لم يتغير شيء في حسابك.",
                    "إلى تسجيل الدخول")
    );

    static Text bestaetigen(String lang) {
        return BESTAETIGEN.get(Texts.norm(lang));
    }

    static Text schonKonto(String lang) {
        return SCHON_KONTO.get(Texts.norm(lang));
    }
}
