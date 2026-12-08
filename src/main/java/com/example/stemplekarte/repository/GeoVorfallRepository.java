package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.GeoVorfall;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface GeoVorfallRepository extends JpaRepository<GeoVorfall, String> {

    List<GeoVorfall> findTop100ByOrderByPassiertAmDesc();

    List<GeoVorfall> findTop100ByShopIdOrderByPassiertAmDesc(String shopId);

    long countByPassiertAmAfter(Instant zeitpunkt);

    // Loeschen eines Ladens (LadenLoeschung): in einem Rutsch, ohne jede Zeile zu laden.
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from GeoVorfall x where x.shopId = :shopId")
    int loescheVonLaden(@org.springframework.data.repository.query.Param("shopId") String shopId);
}
