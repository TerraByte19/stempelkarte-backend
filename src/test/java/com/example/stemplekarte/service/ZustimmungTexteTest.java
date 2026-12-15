package com.example.stemplekarte.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Die Haken-Saetze, die als Nachweis gespeichert werden. Der deutsche Wortlaut
 * steht hier ausgeschrieben, genau wie im Frontend-Test zustimmung.test.js:
 * aendert jemand den Satz nur auf einer Seite, wird einer der beiden Tests rot
 * - sonst stuende im Nachweis ein anderer Text, als der Laden gesehen hat.
 */
class ZustimmungTexteTest {

    @Test
    void deutscherWortlautWieInDerRechtspruefung() {
        assertThat(ZustimmungTexte.AGB_AVV.get("de")).isEqualTo(
                "Ich stimme den AGB und dem Vertrag zur Auftragsverarbeitung (AVV) zu. "
                        + "Vertragssprache ist Deutsch, beide Texte gibt es nur auf Deutsch.");
        assertThat(ZustimmungTexte.UNTERNEHMER.get("de")).isEqualTo(
                "Ich melde meinen Laden als Unternehmer an, nicht als Privatperson.");
        assertThat(ZustimmungTexte.UNTERNEHMER_DIALOG.get("de")).isEqualTo(
                "Ich führe meinen Laden als Unternehmer, nicht als Privatperson.");
        assertThat(ZustimmungTexte.LOGIN_DIALOG.get("de")).isEqualTo(
                "Ich stimme den AGB und dem Vertrag zur Auftragsverarbeitung (AVV) zu. "
                        + "Sie gelten ab heute für meinen Laden.");
    }

    @Test
    void jederSatzInAllenVierSprachen_ohneGeviertstrich() {
        for (Map<String, String> saetze : List.of(ZustimmungTexte.AGB_AVV, ZustimmungTexte.UNTERNEHMER,
                ZustimmungTexte.UNTERNEHMER_DIALOG, ZustimmungTexte.LOGIN_DIALOG)) {
            assertThat(saetze.keySet()).containsExactlyInAnyOrder("de", "en", "ar", "tr");
            saetze.values().forEach(t -> assertThat(t).isNotBlank().doesNotContain("—"));
        }
    }

    @Test
    void unbekannteSpracheIstDeutsch() {
        assertThat(ZustimmungTexte.loginDialog("fr"))
                .isEqualTo(ZustimmungTexte.LOGIN_DIALOG.get("de") + "\n" + ZustimmungTexte.UNTERNEHMER_DIALOG.get("de"));
        assertThat(ZustimmungTexte.anmeldung(null))
                .isEqualTo(ZustimmungTexte.AGB_AVV.get("de") + "\n" + ZustimmungTexte.UNTERNEHMER.get("de"));
    }
}
