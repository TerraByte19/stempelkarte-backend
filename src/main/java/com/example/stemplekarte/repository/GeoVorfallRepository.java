package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.GeoVorfall;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface GeoVorfallRepository extends JpaRepository<GeoVorfall, String> {

    List<GeoVorfall> findTop100ByOrderByPassiertAmDesc();

    List<GeoVorfall> findTop100ByShopIdOrderByPassiertAmDesc(String shopId);

    // Admin-Panel (Reiter Technik): ohne archivierte Laeden (Shop.archiviertAm).
    @org.springframework.data.jpa.repository.Query("select v from GeoVorfall v where v.shopId not in "
            + "(select s.id from Shop s where s.archiviertAm is not null) order by v.passiertAm desc")
    List<GeoVorfall> ohneArchivNeuesteZuerst(org.springframework.data.domain.Pageable seite);

    long countByPassiertAmAfter(Instant zeitpunkt);

    // Loeschen eines Ladens (LadenLoeschung): in einem Rutsch, ohne jede Zeile zu laden.
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from GeoVorfall x where x.shopId = :shopId")
    int loescheVonLaden(@org.springframework.data.repository.query.Param("shopId") String shopId);
}
