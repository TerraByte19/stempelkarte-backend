package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.Shop;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface ShopRepository extends JpaRepository<Shop, String> {
    Optional<Shop> findByEmail(String email);
    boolean existsByEmail(String email);

    // Reihenfolge des Admin-Panels. Name als zweites Kriterium, damit Laeden
    // mit gleichem sortOrder (Bestandslaeden stehen alle auf 0) wenigstens
    // stabil und lesbar sortiert sind statt in Datenbank-Reihenfolge.
    java.util.List<Shop> findAllByOrderBySortOrderAscNameAsc();

    // Demo-Laeden fuer die Website (DemoService).
    java.util.List<Shop> findByDemoTrue();

    java.util.List<Shop> findByTestBisNotNull();

    // Laden mit Zeilensperre laden (AboService): zwei Zahlungen fuer denselben
    // Laden zur selben Zeit rechnen nacheinander, keine geht verloren.
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select s from Shop s where s.id = :id")
    Optional<Shop> ladeMitSperre(@org.springframework.data.repository.query.Param("id") String id);
}