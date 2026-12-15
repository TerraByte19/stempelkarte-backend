package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.ScannerMessung;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface ScannerMessungRepository extends JpaRepository<ScannerMessung, String> {

    /** Begrenzt: mehr als 20000 Zeilen braucht die Zusammenfassung nicht, und mehr soll nicht in den Speicher. */
    List<ScannerMessung> findTop20000ByErstelltAmAfterOrderByErstelltAmDesc(Instant after);

    long countByShopIdAndErstelltAmAfter(String shopId, Instant after);

    // Loeschen eines Ladens (LadenLoeschung): in einem Rutsch, ohne jede Zeile zu laden.
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from ScannerMessung x where x.shopId = :shopId")
    int loescheVonLaden(@org.springframework.data.repository.query.Param("shopId") String shopId);

    // Nur fuer ScannerMessungLoeschService (aelter als sechs Monate).
    @org.springframework.data.jpa.repository.Query("select count(x) from ScannerMessung x where x.erstelltAm < :grenze")
    long zaehleAelterAls(@org.springframework.data.repository.query.Param("grenze") Instant grenze);

    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from ScannerMessung x where x.erstelltAm < :grenze")
    int loescheAelterAls(@org.springframework.data.repository.query.Param("grenze") Instant grenze);
}
