package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.SelbstAnmeldung;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

public interface SelbstAnmeldungRepository extends JpaRepository<SelbstAnmeldung, String> {

    Optional<SelbstAnmeldung> findByEmail(String email);

    Optional<SelbstAnmeldung> findByTokenHash(String tokenHash);

    /**
     * Wie findByTokenHash, aber mit Zeilensperre (Bestaetigen). Zwei Tabs, die
     * gleichzeitig bestaetigen, laufen so nacheinander: der zweite wartet und
     * sieht danach "schon bestaetigt" statt mit einem doppelten Laden an der
     * Eindeutigkeit der E-Mail zu scheitern (500).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from SelbstAnmeldung a where a.tokenHash = :hash")
    Optional<SelbstAnmeldung> sperreNachTokenHash(@Param("hash") String tokenHash);

    /** Alles, dessen Link vor grenze ablief - bestaetigt oder nicht. Gibt die Anzahl zurueck. */
    // Eigene Transaktion: der geplante Lauf ruft ohne eine.
    @Transactional
    @Modifying
    @Query("delete from SelbstAnmeldung a where a.gueltigBis < :grenze")
    int loescheAelterAls(@Param("grenze") Instant grenze);
}
