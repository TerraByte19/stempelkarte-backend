package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.GuthabenArt;
import com.example.stemplekarte.model.GuthabenBuchung;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface GuthabenBuchungRepository extends JpaRepository<GuthabenBuchung, String> {

    Optional<GuthabenBuchung> findByShopIdAndIdempotenzKey(String shopId, String idempotenzKey);

    boolean existsByShopIdAndIdempotenzKey(String shopId, String idempotenzKey);

    // Die letzte Buchung, die noch zaehlt: nicht storniert und selbst keine
    // Gegenbuchung. Nur sie darf zurueckgenommen werden. Die Zeitpunkte einer
    // Karte sind eindeutig (GuthabenService.zeitpunkt).
    Optional<GuthabenBuchung> findFirstByCustomerCardIdAndStorniertAmIsNullAndArtNotOrderByCreatedAtDesc(
            String customerCardId, GuthabenArt art);

    Optional<GuthabenBuchung> findFirstByCustomerCardIdOrderByCreatedAtDesc(String customerCardId);

    // Kartenseite des Kunden.
    List<GuthabenBuchung> findByCustomerCardIdOrderByCreatedAtDesc(String customerCardId, Pageable seite);

    Page<GuthabenBuchung> findByShopIdOrderByCreatedAtDescIdDesc(String shopId, Pageable seite);

    // Monatsgrenze: nur Aufladungen an der Kasse, stornierte nicht. Ein
    // eingeloester Gutschein (Art GUTSCHEIN) zaehlt nicht mit.
    @Query("select coalesce(sum(b.deltaCents), 0) from GuthabenBuchung b where b.customerCardId = :id "
            + "and b.art = com.example.stemplekarte.model.GuthabenArt.AUFLADUNG and b.storniertAm is null "
            + "and b.createdAt >= :ab")
    long aufgeladenSeit(@Param("id") String customerCardId, @Param("ab") Instant ab);

    @Query("select coalesce(sum(b.deltaCents), 0) from GuthabenBuchung b where b.shopId = :shopId "
            + "and b.art = :art and b.storniertAm is null and b.createdAt >= :ab")
    long summeVonLadenSeit(@Param("shopId") String shopId, @Param("art") GuthabenArt art, @Param("ab") Instant ab);

    // Tagesgrenze: Aufladungen je Geraet, ohne stornierte. Geraet null zaehlt beim Laden mit.
    @Query("select b.geraet, sum(b.deltaCents) from GuthabenBuchung b where b.shopId = :shopId "
            + "and b.art = com.example.stemplekarte.model.GuthabenArt.AUFLADUNG and b.storniertAm is null "
            + "and b.createdAt >= :ab group by b.geraet")
    List<Object[]> aufgeladenJeGeraet(@Param("shopId") String shopId, @Param("ab") Instant ab);

    // GuthabenAuffaellig: Ruecknahmen je Geraet, das zurueckgenommen hat.
    @Query("select b.staffLabel, count(b), sum(abs(b.deltaCents)) from GuthabenBuchung b where b.shopId = :shopId "
            + "and b.art = com.example.stemplekarte.model.GuthabenArt.STORNO and b.createdAt >= :ab and b.createdAt < :bis "
            + "group by b.staffLabel")
    List<Object[]> ruecknahmenJeGeraet(@Param("shopId") String shopId, @Param("ab") Instant ab, @Param("bis") Instant bis);

    @Query("select distinct b.shopId from GuthabenBuchung b "
            + "where b.art = com.example.stemplekarte.model.GuthabenArt.STORNO and b.createdAt >= :ab and b.createdAt < :bis")
    List<String> ladenMitRuecknahmen(@Param("ab") Instant ab, @Param("bis") Instant bis);

    // Karte ersetzen: der Verlauf zieht mit um.
    @Modifying
    @Query("update GuthabenBuchung b set b.customerCardId = :neu where b.customerCardId = :alt")
    int umziehen(@Param("alt") String alt, @Param("neu") String neu);

    @Query("select coalesce(sum(b.deltaCents), 0) from GuthabenBuchung b where b.customerCardId = :id")
    long summeVonKarte(@Param("id") String customerCardId);

    /** Wie PointsBookingRepository.anonymisieren: Karten bei einem Laden geloescht, Person bleibt. */
    @Modifying
    @Query("update GuthabenBuchung x set x.customerId = :ersatz "
            + "where x.shopId = :shopId and x.customerId = :customerId")
    int anonymisieren(@Param("shopId") String shopId, @Param("customerId") String customerId,
                      @Param("ersatz") String ersatz);

    /** Person ganz geloescht: ihre Buchungen bei allen Laeden. */
    @Modifying
    @Query("update GuthabenBuchung x set x.customerId = :ersatz where x.customerId = :customerId")
    int anonymisierenUeberall(@Param("customerId") String customerId, @Param("ersatz") String ersatz);

    @Modifying
    @Query("delete from GuthabenBuchung x where x.shopId = :shopId")
    int loescheVonLaden(@Param("shopId") String shopId);
}
