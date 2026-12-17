package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.Gutschein;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface GutscheinRepository extends JpaRepository<Gutschein, String> {

    // Noch nicht abgeholtes Geld. GESPERRT gehoert dazu: da ist nur der Link tot.
    String OFFENES_GELD = "g.status not in (com.example.stemplekarte.model.GutscheinStatus.EINGELOEST, "
            + "com.example.stemplekarte.model.GutscheinStatus.STORNIERT)";

    // Zeile sperren, ohne sie zu laden (siehe GuthabenKontoRepository.sperrePerId).
    // Der Hash steht in der Bedingung: hat inzwischen ein neuer Code den alten
    // ersetzt, findet die wartende Anfrage nach der Sperre nichts mehr.
    @Query(value = "select id from gutscheine where id = :id for update", nativeQuery = true)
    Optional<String> sperrePerId(@Param("id") String id);

    @Query(value = "select id from gutscheine where shop_id = :shopId and idempotenz_key = :key for update",
            nativeQuery = true)
    Optional<String> sperrePerKey(@Param("shopId") String shopId, @Param("key") String key);

    @Query(value = "select id from gutscheine where kassen_hash = :hash for update", nativeQuery = true)
    Optional<String> sperrePerKassenHash(@Param("hash") String hash);

    @Query(value = "select id from gutscheine where geschenk_hash = :hash for update", nativeQuery = true)
    Optional<String> sperrePerGeschenkHash(@Param("hash") String hash);

    @Query(value = "select id from gutscheine where verwaltungs_hash = :hash for update", nativeQuery = true)
    Optional<String> sperrePerVerwaltungsHash(@Param("hash") String hash);

    // Nur ansehen (GET): ohne Sperre, ohne jede Aenderung.
    Optional<Gutschein> findByKassenHash(String hash);
    Optional<Gutschein> findByGeschenkHash(String hash);
    Optional<Gutschein> findByVerwaltungsHash(String hash);

    Optional<Gutschein> findByShopIdAndIdempotenzKey(String shopId, String idempotenzKey);

    boolean existsByShopIdAndIdempotenzKey(String shopId, String idempotenzKey);

    Page<Gutschein> findByShopIdOrderByCreatedAtDescIdDesc(String shopId, Pageable seite);

    @Query("select coalesce(sum(g.betragCents), 0) from Gutschein g where g.shopId = :shopId and " + OFFENES_GELD)
    long offenVonLaden(@Param("shopId") String shopId);

    @Query("select count(g) from Gutschein g where g.shopId = :shopId and " + OFFENES_GELD)
    long anzahlOffenVonLaden(@Param("shopId") String shopId);

    @Query("select coalesce(sum(g.betragCents), 0) from Gutschein g where g.cardId = :cardId and " + OFFENES_GELD)
    long offenVonKarte(@Param("cardId") String cardId);

    // Verkaufte Gutscheine seit ab, auch schon eingeloeste. Zaehlt der Verkauf, nicht das Einloesen.
    @Query("select coalesce(sum(g.betragCents), 0) from Gutschein g where g.shopId = :shopId "
            + "and g.status <> com.example.stemplekarte.model.GutscheinStatus.STORNIERT and g.createdAt >= :ab")
    long verkauftVonLadenSeit(@Param("shopId") String shopId, @Param("ab") Instant ab);

    // Tagesgrenze: verkaufte Gutscheine je Geraet, ohne stornierte.
    @Query("select g.geraet, sum(g.betragCents) from Gutschein g where g.shopId = :shopId "
            + "and g.status <> com.example.stemplekarte.model.GutscheinStatus.STORNIERT "
            + "and g.createdAt >= :ab group by g.geraet")
    List<Object[]> verkauftJeGeraet(@Param("shopId") String shopId, @Param("ab") Instant ab);

    // GuthabenAuffaellig: stornierte Gutscheine je Geraet, das storniert hat.
    @Query("select g.storniertVon, count(g), sum(g.betragCents) from Gutschein g where g.shopId = :shopId "
            + "and g.storniertAm >= :ab and g.storniertAm < :bis group by g.storniertVon")
    List<Object[]> storniertJeGeraet(@Param("shopId") String shopId, @Param("ab") Instant ab, @Param("bis") Instant bis);

    @Query("select distinct g.shopId from Gutschein g where g.storniertAm >= :ab and g.storniertAm < :bis")
    List<String> ladenMitStorno(@Param("ab") Instant ab, @Param("bis") Instant bis);

    // Karte ersetzen: der Gutschein zeigt auf die neue Karte. Der
    // Wiederhol-Schluessel geht weg - sonst holte sich der Browser, der ihn
    // eingeloest hat, damit die NEUE Adresse.
    @Modifying
    @Query("update versioned Gutschein g set g.customerCardId = :neu, g.wiederholHash = null "
            + "where g.customerCardId = :alt")
    int umziehen(@Param("alt") String alt, @Param("neu") String neu);

    @Query("select g.shopId, sum(g.betragCents) from Gutschein g where " + OFFENES_GELD + " group by g.shopId")
    List<Object[]> offenJeLaden();

    // Kunde loescht seine Daten: der Gutschein bleibt fuer die Zahlen des
    // Ladens, zeigt aber auf keine Karte mehr.
    @Modifying
    @Query("update Gutschein g set g.customerCardId = null where g.customerCardId in :ids")
    int karteVergessen(@Param("ids") Collection<String> customerCardIds);

    @Modifying
    @Query("delete from Gutschein g where g.shopId = :shopId")
    int loescheVonLaden(@Param("shopId") String shopId);
}
