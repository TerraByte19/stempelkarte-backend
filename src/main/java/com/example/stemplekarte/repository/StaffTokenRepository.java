package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.StaffToken;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface StaffTokenRepository extends JpaRepository<StaffToken, String> {
    List<StaffToken> findByShop(Shop shop);

    /**
     * Laedt den Token MIT seinem Laden.
     *
     * <p>Der StaffTokenFilter laeuft ausserhalb jeder Transaktion und
     * open-in-view ist aus: ein LAZY geladener Laden waere danach ein Proxy
     * ohne Sitzung, und jeder Zugriff auf eines seiner Felder wuerfe. Genau
     * daran ist die Geo-Pruefung still gescheitert.
     */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = "shop")
    java.util.Optional<StaffToken> findWithShopByToken(String token);

    /**
     * "Zuletzt benutzt" (StaffTokenFilter). Nur diese eine Spalte: der Filter
     * hat die Zeile vorher ohne Transaktion geladen. Ein save() davon legte
     * ein inzwischen abgemeldetes Geraet samt altem Schluessel neu an und
     * schriebe eine gerade geaenderte Rolle zurueck.
     */
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update StaffToken t set t.lastUsedAt = :jetzt where t.token = :token")
    int benutzt(@org.springframework.data.repository.query.Param("token") String token,
                @org.springframework.data.repository.query.Param("jetzt") java.time.Instant jetzt);

    /** Tagesgrenze erreicht: 1 = heute noch keine Mail, jetzt vorgemerkt. Von zwei gleichzeitigen gewinnt eine. */
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("update StaffToken t set t.grenzMailAm = :heute "
            + "where t.token = :token and (t.grenzMailAm is null or t.grenzMailAm <> :heute)")
    int grenzMailAm(@org.springframework.data.repository.query.Param("token") String token,
                    @org.springframework.data.repository.query.Param("heute") java.time.LocalDate heute);
}