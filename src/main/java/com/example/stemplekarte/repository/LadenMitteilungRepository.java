package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.LadenMitteilung;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;

public interface LadenMitteilungRepository extends JpaRepository<LadenMitteilung, String> {

    /** Admin-Liste: die neuesten 200, juengster Beginn zuerst. */
    List<LadenMitteilung> findTop200ByOrderBySichtbarVonDescIdDesc();

    /**
     * Was ein Laden gerade sieht: an alle oder an ihn, und jetzt im
     * Zeitraum. Neueste zuerst.
     */
    @Query("select m from LadenMitteilung m where m.sichtbarVon <= :jetzt and m.sichtbarBis > :jetzt "
            + "and (m.shopId is null or m.shopId = :shopId) order by m.sichtbarVon desc, m.id desc")
    List<LadenMitteilung> findSichtbar(String shopId, Instant jetzt);

    // Loeschen eines Ladens (LadenLoeschung): nur die an ihn gerichteten,
    // nie die an alle (shopId null).
    @org.springframework.data.jpa.repository.Modifying
    @Query("delete from LadenMitteilung m where m.shopId = :shopId")
    int loescheVonLaden(@org.springframework.data.repository.query.Param("shopId") String shopId);
}
