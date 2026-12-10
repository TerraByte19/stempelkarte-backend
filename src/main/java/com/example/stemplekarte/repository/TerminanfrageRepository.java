package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.Terminanfrage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public interface TerminanfrageRepository extends JpaRepository<Terminanfrage, String> {

    List<Terminanfrage> findTop200ByOrderByEingegangenAmDesc();

    /**
     * Fuer AnfragenLoeschService. Dieselbe Bedingung wie loescheEingegangenVor:
     * ein Termin heute oder spaeter zaehlt nie mit, egal wie alt die Anfrage ist.
     */
    @Query("select count(t) from Terminanfrage t where t.eingegangenAm < :grenze and t.wunschAm < :heute")
    long zaehleEingegangenVor(@Param("grenze") Instant grenze, @Param("heute") LocalDate heute);

    @Transactional
    @Modifying
    @Query("delete from Terminanfrage t where t.eingegangenAm < :grenze and t.wunschAm < :heute")
    int loescheEingegangenVor(@Param("grenze") Instant grenze, @Param("heute") LocalDate heute);
}
