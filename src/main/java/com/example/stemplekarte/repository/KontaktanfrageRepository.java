package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.Kontaktanfrage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

public interface KontaktanfrageRepository extends JpaRepository<Kontaktanfrage, String> {

    List<Kontaktanfrage> findTop200ByOrderByEingegangenAmDesc();

    /** Fuer AnfragenLoeschService. Dieselbe Bedingung wie loescheEingegangenVor. */
    @Query("select count(k) from Kontaktanfrage k where k.eingegangenAm < :grenze")
    long zaehleEingegangenVor(@Param("grenze") Instant grenze);

    @Transactional
    @Modifying
    @Query("delete from Kontaktanfrage k where k.eingegangenAm < :grenze")
    int loescheEingegangenVor(@Param("grenze") Instant grenze);
}
