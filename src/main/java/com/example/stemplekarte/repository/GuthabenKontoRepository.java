package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.GuthabenKonto;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface GuthabenKontoRepository extends JpaRepository<GuthabenKonto, String> {

    // Zeile sperren, OHNE sie zu laden (wie CustomerCardRepository.sperrePerId):
    // eine JPA-Sperre laedt das Konto, und das laege dann veraltet in der
    // Sitzung, waehrend die andere Kasse bucht. Erst sperren, dann laden.
    @Query(value = "select customer_card_id from guthaben_konten where customer_card_id = :id for update",
            nativeQuery = true)
    Optional<String> sperrePerId(@Param("id") String id);

    // Nur die ID: das Konto selbst wird erst unter der Sperre geladen.
    @Query("select k.customerCardId from GuthabenKonto k where k.zahlCode = :code")
    Optional<String> idZuZahlCode(@Param("code") String code);

    @Query("select k.customerCardId from GuthabenKonto k where k.seitenCode = :code")
    Optional<String> idZuSeitenCode(@Param("code") String code);

    // Karte ersetzen: dasselbe Konto unter neuer Kundenkarte mit neuen Codes.
    // Nativ, weil JPA einen Primaerschluessel nie aendert.
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "update guthaben_konten set customer_card_id = :neu, zahl_code = :zahl, seiten_code = :seite, "
            + "version = version + 1 where customer_card_id = :alt", nativeQuery = true)
    int umziehen(@Param("alt") String alt, @Param("neu") String neu, @Param("zahl") String zahlCode,
                 @Param("seite") String seitenCode);

    // Offenes Guthaben eines Ladens, auch abgelaufenes: geloescht wird
    // dadurch nichts, also bleibt es auch beim Loeschen des Ladens im Weg.
    @Query("select coalesce(sum(k.standCents), 0) from GuthabenKonto k where k.shopId = :shopId")
    long summeVonLaden(@Param("shopId") String shopId);

    @Query("select coalesce(sum(k.standCents), 0) from GuthabenKonto k where k.customerCardId in "
            + "(select cc.id from CustomerCard cc where cc.card.id = :cardId)")
    long summeVonKarte(@Param("cardId") String cardId);

    // Loesch-Seite des Kunden: wie viel Geld waere weg?
    @Query("select coalesce(sum(k.standCents), 0) from GuthabenKonto k where k.customerCardId in "
            + "(select cc.id from CustomerCard cc where cc.customer.id = :customerId)")
    long summeVonKunde(@Param("customerId") String customerId);

    @Query(value = "select customer_card_id from guthaben_konten where customer_card_id in "
            + "(select id from customer_cards where customer_id = :customerId) for update", nativeQuery = true)
    List<String> sperreVonKunde(@Param("customerId") String customerId);

    @Query("select coalesce(sum(k.standCents), 0) from GuthabenKonto k where k.shopId = :shopId "
            + "and k.customerCardId in (select cc.id from CustomerCard cc where cc.customer.id = :customerId)")
    long summeVonKundeBeiLaden(@Param("customerId") String customerId, @Param("shopId") String shopId);

    long countByShopId(String shopId);

    // Admin-Liste: alle Laeden in einer Abfrage statt einer je Zeile.
    @Query("select k.shopId, sum(k.standCents) from GuthabenKonto k group by k.shopId")
    List<Object[]> summeJeLaden();

    List<GuthabenKonto> findByCustomerCardIdIn(Collection<String> ids);

    @Modifying
    @Query("delete from GuthabenKonto k where k.customerCardId in :ids")
    int loesche(@Param("ids") Collection<String> ids);

    @Modifying
    @Query("delete from GuthabenKonto k where k.shopId = :shopId")
    int loescheVonLaden(@Param("shopId") String shopId);
}
