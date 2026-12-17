package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopOrt;
import com.example.stemplekarte.model.StaffToken;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.ShopOrtRepository;
import com.example.stemplekarte.repository.StaffTokenRepository;
import com.example.stemplekarte.service.FilialenService;
import com.example.stemplekarte.service.GuthabenTestBasis;
import com.example.stemplekarte.service.KartenGeltung;
import com.example.stemplekarte.service.StandortPflicht;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Filiale und Standort am Scanner, durch die echte Filterkette. Haelt fest:
 * eine ausgeschaltete oder unfertige Filiale bucht nichts, ausserhalb des
 * Ladens wird nicht gebucht, und ob die Karte hier gilt, entscheidet beim
 * Verkaufen wie beim Buchen die feste Filiale des Geraets - nie das GPS.
 */
class GuthabenFilialeTest extends GuthabenTestBasis {

    private static final String BERLIN = ",\"lat\":52.5200,\"lon\":13.4050";
    private static final String MUENCHEN = ",\"lat\":48.1370,\"lon\":11.5750";
    private static final String KOELN = ",\"lat\":50.9380,\"lon\":6.9600";

    @Autowired private MockMvc mvc;
    @Autowired private StaffTokenRepository staff;
    @Autowired private ShopOrtRepository orte;

    private Shop kette;
    private Card karte;
    private ShopOrt nord;
    private CustomerCard cc;

    @BeforeEach
    void kette() {
        kette = laden("Kette");
        kette.setTarif(Tarif.KETTE);
        kette.setGeoBefreit(false);
        kette.updateLockScreen(null, 52.5200, 13.4050);
        kette = shops.save(kette);
        nord = orte.save(ShopOrt.create(kette, "Nord", 48.1370, 11.5750));
        karte = karte(kette);
        cc = kunde(kette, 5000);
    }

    private String geraet(String ortId) {
        StaffToken t = StaffToken.create(kette, "Kasse", StaffToken.ROLLE_MITARBEITER);
        t.ort(ortId);
        return staff.save(t).getToken();
    }

    private ResultActions ruf(String geraet, String pfad, String felder) throws Exception {
        return mvc.perform(post("/api/guthaben" + pfad).header("X-Staff-Token", geraet)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"qrPayload\":\"" + qr(cc).replace("\"", "\\\"") + "\",\"bookingId\":\"GB-X\","
                        + "\"idempotencyKey\":\"" + key() + "\",\"name\":\"Kim Muster\",\"amountCents\":500" + felder + "}"));
    }

    private ResultActions info(String geraet) throws Exception {
        return mvc.perform(get("/api/guthaben/info").header("X-Staff-Token", geraet));
    }

    private void alle403(String geraet, String ort, String text, String... pfade) throws Exception {
        for (String pfad : pfade) {
            ruf(geraet, pfad, ort).andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value(text));
        }
    }

    private static final String[] MIT_KARTE = {"/aufladen", "/abbuchen", "/storno", "/kartenlink"};

    private String[] gutscheinPfade() {
        String id = gutscheine.ausstellen(700, "Kim Muster", key(), kasse(kette)).id();
        return new String[]{"/gutscheine", "/gutscheine/" + id + "/neuer-code", "/gutscheine/" + id + "/storno"};
    }

    @Test
    void filialeAusgeschaltet_nichtsGeht() throws Exception {
        nord.setAktiv(false);
        orte.save(nord);
        String g = geraet(nord.getId());
        alle403(g, MUENCHEN, FilialenService.FILIALE_AUS, MIT_KARTE);
        alle403(g, MUENCHEN, FilialenService.FILIALE_AUS, gutscheinPfade());
        alle403(g, MUENCHEN, FilialenService.FILIALE_AUS, "/stand");
        info(g).andExpect(status().isForbidden());
        // Der Hauptstandort macht weiter.
        ruf(geraet(null), "/abbuchen", BERLIN).andExpect(status().isOk());
        stimmt(cc, 4500);
    }

    @Test
    void filialeOhneStandort_nichtsGeht() throws Exception {
        String neu = orte.save(ShopOrt.createOhneStandort(kette, "Neu")).getId();
        String g = geraet(neu);
        alle403(g, BERLIN, FilialenService.STANDORT_FEHLT, MIT_KARTE);
        alle403(g, BERLIN, FilialenService.STANDORT_FEHLT, gutscheinPfade());
        info(g).andExpect(status().isForbidden());
        stimmt(cc, 5000);
    }

    @Test
    void ausserhalbDesLadensOderOhneOrt_nichtsGebucht_nachsehenGeht() throws Exception {
        String g = geraet(null);
        String[] voucher = gutscheinPfade();
        for (String ort : new String[]{KOELN, ""}) {
            for (String[] pfade : new String[][]{MIT_KARTE, voucher}) {
                for (String pfad : pfade) ruf(g, pfad, ort).andExpect(status().isForbidden());
            }
        }
        stimmt(cc, 5000);
        // Wie /api/scan/state: der Scanner fragt den Stand ohne Koordinaten ab.
        ruf(g, "/stand", "").andExpect(status().isOk());
        info(g).andExpect(status().isOk()).andExpect(jsonPath("$.aktiv").value(true));
        ruf(g, "/abbuchen", BERLIN).andExpect(status().isOk());
        ruf(g, voucher[2], BERLIN).andExpect(status().isOk());
    }

    /** Neuer Laden ohne gespeicherten Standort: Scannen gesperrt, auch fuer Guthaben. */
    @Test
    void ladenOhneStandort_standortPflicht() throws Exception {
        Shop s = laden("Ohne Ort");
        karte(s);
        kette = s;
        cc = kunde(s, 1000);
        String[] voucher = gutscheinPfade();
        s.setGeoBefreit(false);
        shops.save(s);
        String g = geraet(null);
        alle403(g, BERLIN, StandortPflicht.sperrText(), MIT_KARTE);
        alle403(g, BERLIN, StandortPflicht.sperrText(), voucher);
        stimmt(cc, 1000);
    }

    private void giltNurIn(String... orte) {
        karte.setGiltIn(List.of(orte));
        karte = cards.save(karte);
    }

    @Test
    void karteGiltInDerFilialeNicht_wederBuchenNochVerkaufen() throws Exception {
        giltNurIn(FilialenService.HAUPT);
        String g = geraet(nord.getId());
        alle403(g, MUENCHEN, KartenGeltung.GILT_NICHT, MIT_KARTE);
        alle403(g, MUENCHEN, KartenGeltung.GILT_NICHT, "/stand", "/gutscheine");
        info(g).andExpect(status().isOk()).andExpect(jsonPath("$.aktiv").value(false))
                .andExpect(jsonPath("$.cardId").value(karte.getId()));
        stimmt(cc, 5000);
    }

    /**
     * Geraet am Hauptstandort, das GPS zeigt auf die Filiale Nord. Buchen und
     * Verkaufen sagen dasselbe; der geratene Ort steht nur im Protokoll.
     */
    @Test
    void esZaehltDieFilialeDesGeraets_nichtDasGps() throws Exception {
        String g = geraet(null);
        giltNurIn(FilialenService.HAUPT);
        ruf(g, "/aufladen", MUENCHEN).andExpect(status().isOk());
        ruf(g, "/gutscheine", MUENCHEN).andExpect(status().isOk());
        info(g).andExpect(jsonPath("$.aktiv").value(true));
        assertThat(gutscheinRepo.findAll()).filteredOn(x -> x.getShopId().equals(kette.getId()) && x.getCustomerCardId() == null)
                .singleElement().satisfies(x -> assertThat(x.getOrtId()).isEqualTo(nord.getId()));

        giltNurIn(nord.getId());
        alle403(g, MUENCHEN, KartenGeltung.GILT_NICHT, "/aufladen", "/gutscheine");
        info(g).andExpect(jsonPath("$.aktiv").value(false));
        String imNorden = geraet(nord.getId());
        ruf(imNorden, "/gutscheine", MUENCHEN).andExpect(status().isOk());
        info(imNorden).andExpect(jsonPath("$.aktiv").value(true));
    }
}
