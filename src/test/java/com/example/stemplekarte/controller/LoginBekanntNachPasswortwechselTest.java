package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.FilialZugang;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.ShopOrt;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.FilialZugangRepository;
import com.example.stemplekarte.repository.ShopOrtRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.LoginAttemptService;
import com.example.stemplekarte.service.FilialZugangService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Nach einem neuen Passwort gilt keine Adresse des Kontos mehr als bekannt:
 * sonst behielte, wer das alte Passwort hatte, seinen Vorrang am Login. Mit
 * echtem Spring, weil es an der Verdrahtung und am Commit haengt.
 */
@SpringBootTest
class LoginBekanntNachPasswortwechselTest {

    private static final String DAHEIM = "203.0.113.8";

    @Autowired private LoginAttemptService versuche;
    @Autowired private AdminController admin;
    @Autowired private FilialZugangService filialen;
    @Autowired private ShopRepository shops;
    @Autowired private ShopOrtRepository orte;
    @Autowired private FilialZugangRepository zugaenge;
    @Autowired private TransactionTemplate tx;
    @Autowired private ScheduledAnnotationBeanPostProcessor geplant;

    private Shop shop;
    private FilialZugang zugang;

    @BeforeEach
    void aufbau() {
        String n = UUID.randomUUID().toString().substring(0, 8);
        Shop s = Shop.create("bekannt-" + n + "@laden.test", "HASH", "Laden", 3);
        s.setTarif(Tarif.KETTE);
        shop = shops.save(s);
        ShopOrt ort = orte.save(ShopOrt.create(shop, "Mitte", 52.5, 13.4));
        zugang = zugaenge.save(FilialZugang.create(shop, "filiale-" + n, "HASH", ort.getId()));
    }

    /** 30 fremde Fehlversuche, dann die Adresse von daheim: nur bekannt kommt sie sofort durch. */
    private boolean bekannt(String konto) {
        for (int i = 1; i <= 30; i++) versuche.versuchBeginnen("198.51.100." + i, konto);
        return versuche.versuchBeginnen(DAHEIM, konto);
    }

    @Test
    void laden_adminSetztNeuesPasswort() {
        versuche.versuchErfolgreich(DAHEIM, shop.getEmail());
        assertThat(bekannt(shop.getEmail())).isTrue();
        assertThat(admin.changePassword(new AdminController.ChangePasswordRequest(shop.getId(), "neu-geheim1"))
                .getStatusCode().value()).isEqualTo(200);
        assertThat(bekannt(shop.getEmail())).isFalse();
    }

    @Test
    void filiale_neuesPasswort_erstNachDemCommit() {
        versuche.versuchErfolgreich(DAHEIM, zugang.getBenutzername());
        tx.executeWithoutResult(t -> {
            filialen.passwortSetzen(shop, zugang.getId(), "neu-geheim1");
            t.setRollbackOnly();
        });
        assertThat(bekannt(zugang.getBenutzername())).as("nicht gespeichert, altes Passwort gilt").isTrue();

        filialen.passwortSetzen(shop, zugang.getId(), "neu-geheim1");
        assertThat(bekannt(zugang.getBenutzername())).isFalse();
    }

    @Test
    void aufraeumlauf_istEingeplant() {
        assertThat(geplant.getScheduledTasks()).extracting(Object::toString)
                .anyMatch(t -> t.contains("LoginAttemptService.aufraeumen"));
    }
}
