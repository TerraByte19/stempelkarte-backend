package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.GratisMonat;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

public interface GratisMonatRepository extends JpaRepository<GratisMonat, String> {

    /** Loescht alle Merker, deren letztes Ereignis vor grenze liegt. Gibt die Anzahl zurueck. */
    // Eigene Transaktion: der Aufruf aus dem geplanten Lauf (Selbstaufruf) hat keine.
    @Transactional
    @Modifying
    @Query("delete from GratisMonat g where g.angelegtAm < :grenze")
    int loescheAelterAls(@Param("grenze") Instant grenze);
}
