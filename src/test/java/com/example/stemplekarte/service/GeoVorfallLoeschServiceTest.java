package com.example.stemplekarte.service;

import com.example.stemplekarte.model.GeoVorfall;
import com.example.stemplekarte.repository.GeoVorfallRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;

/** Alte abgelehnte Scans verschwinden, aber erst wenn der Betreiber den Schalter umlegt. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:geoloeschtest;DB_CLOSE_DELAY=-1")
@ExtendWith(OutputCaptureExtension.class)
class GeoVorfallLoeschServiceTest {

    @Autowired private GeoVorfallRepository repo;
    @Autowired private GeoVorfallLoeschService ausgeliefert;

    @BeforeEach
    void dreiAlte() {
        repo.deleteAll();
        for (int i = 0; i < 3; i++) {
            repo.save(GeoVorfall.create("SHOP-GEHEIM", null, null, "Kasse Erika", GeoVorfall.Art.WEIT_WEG, 52.5, 13.4, 900L));
        }
    }

    @Test
    void abWerkAus_nurAnzahlImLog(CapturedOutput log) {
        assertThat(ausgeliefert.loeschen()).isZero();
        assertThat(repo.count()).isEqualTo(3);
        assertThat(log.getAll()).contains("Trockenlauf: wuerde 3 alte Eintraege")
                .doesNotContain("Erika").doesNotContain("SHOP-GEHEIM");
    }

    @Test
    void eingeschaltet_loeschtAlle_danachStill(CapturedOutput log) {
        GeoVorfallLoeschService dienst = new GeoVorfallLoeschService(repo, true);
        assertThat(dienst.loeschen()).isEqualTo(3);
        assertThat(repo.count()).isZero();
        int bisher = log.getAll().length();
        assertThat(dienst.loeschen()).isZero();
        assertThat(log.getAll().substring(bisher)).doesNotContain("[GEO]");
    }
}
