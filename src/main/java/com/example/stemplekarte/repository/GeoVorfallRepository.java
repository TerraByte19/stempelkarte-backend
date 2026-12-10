package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.GeoVorfall;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GeoVorfallRepository extends JpaRepository<GeoVorfall, String> {

    /** Fuer GeoVorfallLoeschService: alle auf einmal, es kommt nichts Neues mehr dazu. */
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from GeoVorfall x")
    int loescheAlle();

    // Loeschen eines Ladens (LadenLoeschung): in einem Rutsch, ohne jede Zeile zu laden.
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from GeoVorfall x where x.shopId = :shopId")
    int loescheVonLaden(@org.springframework.data.repository.query.Param("shopId") String shopId);
}
