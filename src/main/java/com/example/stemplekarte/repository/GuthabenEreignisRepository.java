package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.GuthabenEreignis;
import com.example.stemplekarte.model.GuthabenEreignisArt;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface GuthabenEreignisRepository extends JpaRepository<GuthabenEreignis, String> {

    Page<GuthabenEreignis> findByShopIdOrderByCreatedAtDescIdDesc(String shopId, Pageable seite);

    List<GuthabenEreignis> findByGutscheinIdInAndArtOrderByCreatedAtAscIdAsc(Collection<String> gutscheinIds,
                                                                             GuthabenEreignisArt art);

    // Karte ersetzt oder Daten geloescht, wie in GutscheinRepository.
    @Modifying
    @Query("update GuthabenEreignis e set e.customerCardId = :neu where e.customerCardId = :alt")
    int umziehen(@Param("alt") String alt, @Param("neu") String neu);

    @Modifying
    @Query("update GuthabenEreignis e set e.customerCardId = null where e.customerCardId in :ids")
    int karteVergessen(@Param("ids") Collection<String> customerCardIds);

    @Modifying
    @Query("delete from GuthabenEreignis e where e.shopId = :shopId")
    int loescheVonLaden(@Param("shopId") String shopId);
}
