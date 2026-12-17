package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.service.GuthabenTestBasis;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Nur gegen Postgres (GUTHABEN_TEST_URL, siehe GuthabenTestBasis), im Profil
 * prod. Verletzt ein Schreiben eine Tabellenregel, haengt Postgres die ganze
 * Zeile an die Meldung ("Failing row contains ..."), also auch Name und
 * Nachricht des Schenkenden. Haelt fest: im Log steht die verletzte Regel,
 * aber nichts Privates.
 */
@ActiveProfiles("prod")
// Mit den Standardwerten startet prod nicht (GeheimnisPruefung).
@org.springframework.test.context.TestPropertySource(properties = {
        "stempelkarte.jwt-secret=nur-fuer-diesen-test-mindestens-32-zeichen-lang",
        "stempelkarte.admin-secret=nur-fuer-diesen-test"})
@EnabledIfEnvironmentVariable(named = "GUTHABEN_TEST_URL", matches = "jdbc:postgresql:.*")
@ExtendWith(OutputCaptureExtension.class)
class GuthabenPostgresLogTest extends GuthabenTestBasis {

    private static final String NAME = "Geheimname";
    private static final String NACHRICHT = "Geheimnachricht";

    @Autowired private MockMvc mvc;
    @Autowired private StaffTokenRepository staff;

    private interface Aufruf { void los() throws Exception; }

    /** Eine Regel auf Zeit, die genau der naechste Schreibvorgang verletzt. */
    private void mitRegel(String tabelle, String bedingung, Aufruf a) throws Exception {
        jdbc.execute("alter table " + tabelle + " add constraint test_regel check (" + bedingung + ") not valid");
        try {
            a.los();
        } finally {
            jdbc.execute("alter table " + tabelle + " drop constraint test_regel");
        }
    }

    private static void nurDieRegel(CapturedOutput log) {
        assertThat(log.getAll()).contains("test_regel").contains("Unerwarteter Fehler")
                .doesNotContain("Failing row").doesNotContain(NAME).doesNotContain(NACHRICHT);
    }

    @Test
    void konto_regelVerletzt_nachrichtNichtImLog(CapturedOutput log) throws Exception {
        Shop s = laden("Log Konto");
        karte(s);
        var g = gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s));
        gutscheine.einloesen(token(gutscheine.verschenken(token(g.url()), NAME, NACHRICHT).geschenkUrl()), "de");
        CustomerCard cc = karteVon(g.id());
        String geraet = staff.save(StaffToken.create(s, "Kasse", StaffToken.ROLLE_MITARBEITER)).getToken();
        mitRegel("guthaben_konten", "stand_cents <> 777", () -> mvc.perform(post("/api/guthaben/abbuchen")
                        .header("X-Staff-Token", geraet).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"qrPayload\":\"" + qr(cc).replace("\"", "\\\"") + "\",\"amountCents\":223,"
                                + "\"idempotencyKey\":\"" + key() + "\"}"))
                .andExpect(status().isInternalServerError()));
        stimmt(cc, 1000);
        nurDieRegel(log);
        // In der abgelehnten Zeile stehen auch die beiden Codes der Karte.
        var konto = konten.findById(cc.getId()).orElseThrow();
        assertThat(log.getAll().contains(konto.getZahlCode())).isFalse();
        assertThat(log.getAll().contains(konto.getSeitenCode())).isFalse();
    }

    @Test
    void gutschein_regelVerletzt_nameUndNachrichtNichtImLog(CapturedOutput log) throws Exception {
        Shop s = laden("Log Gutschein");
        karte(s);
        var g = gutscheine.ausstellen(1000, "Kim Muster", key(), kasse(s));
        mitRegel("gutscheine", "von_name <> '" + NAME + "'", () -> mvc.perform(post("/g/" + token(g.url()) + "/verschenken")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"vonName\":\"" + NAME + "\",\"nachricht\":\"" + NACHRICHT + "\"}"))
                .andExpect(status().isInternalServerError()));
        nurDieRegel(log);
    }
}
