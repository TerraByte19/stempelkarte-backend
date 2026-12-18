package com.example.stemplekarte.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

import java.time.Instant;

/**
 * Schon verarbeitete Rueckmeldung von Google Wallet (wallet.GoogleRueckmeldung).
 * Google stellt eine Nachricht bei Stoerungen mehrmals zu und gibt jeder eine
 * nonce mit; die zweite wird hier erkannt und verworfen. Gespeichert wird nur
 * der SHA-256 der nonce und ihre Ablaufzeit - nach dem Ablauf lehnt die
 * Pruefung die Nachricht ohnehin ab, dann wird die Zeile geloescht.
 */
@Entity
@Table(name = "google_rueckmeldung_nonces")
public class GoogleRueckmeldungNonce implements Persistable<String> {

    @Id
    @Column(name = "nonce_hash", length = 64)
    private String nonceHash;

    @Column(name = "ablauf", nullable = false)
    private Instant ablauf;

    // Immer neu: ein save() soll einfuegen (und bei einer doppelten nonce am
    // Primaerschluessel scheitern), nie still eine vorhandene Zeile ueberschreiben.
    @Transient
    private boolean neu = true;

    protected GoogleRueckmeldungNonce() {}

    public GoogleRueckmeldungNonce(String nonceHash, Instant ablauf) {
        this.nonceHash = nonceHash;
        this.ablauf = ablauf;
    }

    @Override
    public String getId() { return nonceHash; }

    @Override
    public boolean isNew() { return neu; }

    @jakarta.persistence.PostLoad
    @jakarta.persistence.PostPersist
    void nichtMehrNeu() { neu = false; }

    public Instant getAblauf() { return ablauf; }
}
