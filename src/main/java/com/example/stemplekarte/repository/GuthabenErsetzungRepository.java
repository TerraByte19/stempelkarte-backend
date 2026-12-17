package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.GuthabenErsetzung;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface GuthabenErsetzungRepository extends JpaRepository<GuthabenErsetzung, String> {

    Optional<GuthabenErsetzung> findByShopIdAndIdempotenzKey(String shopId, String idempotenzKey);

    boolean existsByShopIdAndAlteKarte(String shopId, String alteKarte);

    @Modifying
    @Query("delete from GuthabenErsetzung e where e.shopId = :shopId")
    int loescheVonLaden(@Param("shopId") String shopId);
}
