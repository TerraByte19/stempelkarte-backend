package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.PointsBooking;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface PointsBookingRepository extends JpaRepository<PointsBooking, String> {

    // Die letzten Buchungen einer Karte, neueste zuerst. Zehn reichen fuer
    // den Scanner: dort wird nur die juengste zum Zuruecknehmen angeboten,
    // der Rest dient der Nachschau an der Theke.
    List<PointsBooking> findTop10ByCustomerCardIdOrderByCreatedAtDesc(String customerCardId);

    // Fuer die Statistik: alle Buchungen eines Ladens ab einem Zeitpunkt.
    List<PointsBooking> findByShopIdAndCreatedAtAfterOrderByCreatedAtAsc(
            String shopId, Instant after);

    /** Wie ScanLogRepository.anonymisieren: Karten bei einem Laden geloescht, Person bleibt. */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update PointsBooking x set x.customerId = :ersatz "
            + "where x.shopId = :shopId and x.customerId = :customerId")
    int anonymisieren(@org.springframework.data.repository.query.Param("shopId") String shopId,
                      @org.springframework.data.repository.query.Param("customerId") String customerId,
                      @org.springframework.data.repository.query.Param("ersatz") String ersatz);

    // Loeschen eines Ladens (LadenLoeschung): in einem Rutsch, ohne jede Zeile zu laden.
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from PointsBooking x where x.shopId = :shopId")
    int loescheVonLaden(@org.springframework.data.repository.query.Param("shopId") String shopId);
}
