package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.GoogleRueckmeldungNonce;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

public interface GoogleRueckmeldungNonceRepository extends JpaRepository<GoogleRueckmeldungNonce, String> {

    // Aufraeumen (GoogleRueckmeldung#aufraeumen): abgelaufene Nachrichten
    // werden ohnehin abgelehnt, ihre nonce braucht niemand mehr.
    @Modifying
    @Transactional
    @Query("delete from GoogleRueckmeldungNonce n where n.ablauf < :grenze")
    int loescheAbgelaufene(@Param("grenze") Instant grenze);
}
