package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.SelbstAnmeldung;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

public interface SelbstAnmeldungRepository extends JpaRepository<SelbstAnmeldung, String> {

    Optional<SelbstAnmeldung> findByEmail(String email);

    Optional<SelbstAnmeldung> findByTokenHash(String tokenHash);

    /** Alles, dessen Link vor grenze ablief - bestaetigt oder nicht. Gibt die Anzahl zurueck. */
    // Eigene Transaktion: der geplante Lauf ruft ohne eine.
    @Transactional
    @Modifying
    @Query("delete from SelbstAnmeldung a where a.gueltigBis < :grenze")
    int loescheAelterAls(@Param("grenze") Instant grenze);
}
