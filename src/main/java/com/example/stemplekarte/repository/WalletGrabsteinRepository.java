package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.WalletGrabstein;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;

public interface WalletGrabsteinRepository extends JpaRepository<WalletGrabstein, String> {

    // Aufraeumen (WalletEntwertung#aufraeumen): erst die Geraete-Registrierungen
    // der abgelaufenen Grabsteine, dann die Grabsteine selbst - in dieser
    // Reihenfolge, sonst findet die erste Abfrage die Seriennummern nicht mehr.
    // Zwei Fristen: grenze fuer geloeschte Laeden, grenzeDsgvo fuer DSGVO-Loeschungen.
    String ABGELAUFEN = "((g.dsgvo = false and g.geloeschtAm < :grenze) "
            + "or (g.dsgvo = true and g.geloeschtAm < :grenzeDsgvo))";

    @Modifying
    @Query("delete from AppleDeviceRegistration r where r.serialNumber in "
            + "(select g.serialNumber from WalletGrabstein g where " + ABGELAUFEN + ")")
    int loescheRegistrierungenAelterAls(@Param("grenze") Instant grenze, @Param("grenzeDsgvo") Instant grenzeDsgvo);

    @Modifying
    @Query("delete from WalletGrabstein g where " + ABGELAUFEN)
    int loescheAelterAls(@Param("grenze") Instant grenze, @Param("grenzeDsgvo") Instant grenzeDsgvo);
}
