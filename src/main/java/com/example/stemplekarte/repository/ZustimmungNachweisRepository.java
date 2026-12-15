package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.ZustimmungNachweis;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

public interface ZustimmungNachweisRepository extends JpaRepository<ZustimmungNachweis, String> {

    List<ZustimmungNachweis> findByShopIdOrderByZeitpunktAsc(String shopId);

    // Loeschen eines Ladens (LadenLoeschung): in dessen Transaktion. Nur Zeilen
    // ohne Vermerk, ein frueherer Zeitpunkt bleibt stehen.
    @Modifying
    @Query("update ZustimmungNachweis n set n.ladenGeloeschtAm = :am "
            + "where n.shopId = :shopId and n.ladenGeloeschtAm is null")
    int markiereLadenGeloescht(@Param("shopId") String shopId, @Param("am") Instant am);

    // ZustimmungNachweisLoeschService: Zeilen, deren Laden es nicht mehr gibt,
    // die aber noch keinen Vermerk haben (Laeden, die vor dem Vermerk geloescht wurden).
    @Transactional
    @Modifying
    @Query("update ZustimmungNachweis n set n.ladenGeloeschtAm = :am "
            + "where n.ladenGeloeschtAm is null "
            + "and not exists (select s.id from Shop s where s.id = n.shopId)")
    int markiereVerwaiste(@Param("am") Instant am);

    // ZustimmungNachweisLoeschService: Laden laenger als drei Jahre weg.
    @Query("select count(n) from ZustimmungNachweis n where n.ladenGeloeschtAm < :grenze")
    long zaehleLadenGeloeschtVor(@Param("grenze") Instant grenze);

    @Transactional
    @Modifying
    @Query("delete from ZustimmungNachweis n where n.ladenGeloeschtAm < :grenze")
    int loescheLadenGeloeschtVor(@Param("grenze") Instant grenze);
}
