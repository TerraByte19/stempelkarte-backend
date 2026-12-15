package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.BetreiberHinweis;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BetreiberHinweisRepository extends JpaRepository<BetreiberHinweis, String> {

    List<BetreiberHinweis> findTop100ByOrderByErstelltAmDescIdDesc();

    List<BetreiberHinweis> findByGelesenFalse();

    long countByGelesenFalse();

    boolean existsByArtAndErstelltAmAfter(String art, java.time.Instant grenze);

    // Admin-Panel: Hinweise zu archivierten Laeden (Shop.archiviertAm) stehen
    // nicht in der Liste und zaehlen nicht bei "ungelesen". Ohne Laden oder
    // zu einem geloeschten Laden: sichtbar wie bisher.
    String SICHTBAR = "(h.shopId is null or h.shopId not in "
            + "(select s.id from Shop s where s.archiviertAm is not null))";

    @org.springframework.data.jpa.repository.Query(
            "select h from BetreiberHinweis h where " + SICHTBAR + " order by h.erstelltAm desc, h.id desc")
    List<BetreiberHinweis> sichtbareNeuesteZuerst(org.springframework.data.domain.Pageable seite);

    @org.springframework.data.jpa.repository.Query(
            "select h from BetreiberHinweis h where h.gelesen = false and " + SICHTBAR)
    List<BetreiberHinweis> sichtbareUngelesene();

    @org.springframework.data.jpa.repository.Query(
            "select count(h) from BetreiberHinweis h where h.gelesen = false and " + SICHTBAR)
    long zaehleSichtbareUngelesene();

    // HinweisLoeschService: alles ausser dem Nachweis ueber geloeschte Laeden.
    String ALT = "h.erstelltAm < :grenze and h.art <> 'LOESCHUNG'";

    @org.springframework.data.jpa.repository.Query("select count(h) from BetreiberHinweis h where " + ALT)
    long zaehleAelterAls(@org.springframework.data.repository.query.Param("grenze") java.time.Instant grenze);

    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from BetreiberHinweis h where " + ALT)
    int loescheAelterAls(@org.springframework.data.repository.query.Param("grenze") java.time.Instant grenze);
}
