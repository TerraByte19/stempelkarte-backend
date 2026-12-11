package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.GoogleLoeschung;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface GoogleLoeschungRepository extends JpaRepository<GoogleLoeschung, String> {

    @Query("select g.customerCardId from GoogleLoeschung g where g.vorgemerktAm < :grenze "
            + "and g.customerCardId > :nach order by g.customerCardId")
    List<String> offen(@Param("grenze") Instant grenze, @Param("nach") String nach, Pageable seite);
}
