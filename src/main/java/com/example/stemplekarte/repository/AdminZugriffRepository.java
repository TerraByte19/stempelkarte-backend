package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.AdminZugriff;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

public interface AdminZugriffRepository extends JpaRepository<AdminZugriff, String> {

    List<AdminZugriff> findTop200ByOrderByZeitpunktDesc();

    // Nur fuer AdminProtokollLoeschService (aelter als zwoelf Monate).
    @Query("select count(z) from AdminZugriff z where z.zeitpunkt < :grenze")
    long zaehleAelterAls(@Param("grenze") Instant grenze);

    @Transactional
    @Modifying
    @Query("delete from AdminZugriff z where z.zeitpunkt < :grenze")
    int loescheAelterAls(@Param("grenze") Instant grenze);
}
