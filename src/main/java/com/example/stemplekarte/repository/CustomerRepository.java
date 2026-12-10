package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.Customer;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface CustomerRepository extends JpaRepository<Customer, String> {
    Optional<Customer> findByEmail(String email);
    boolean existsByEmail(String email);

    // Für den Bestätigungs-Link (Double-Opt-In)
    Optional<Customer> findByConfirmToken(String confirmToken);

    // Für den endgültigen Lösch-Link (Schritt 2)
    Optional<Customer> findByDeleteToken(String deleteToken);

    // Wie oben, mit Zeilensperre zum Einloesen: beim Doppeltipp wartet der
    // zweite Aufruf und findet den Link dann nicht mehr.
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select c from Customer c where c.deleteToken = :token")
    Optional<Customer> ladeMitSperreZumLoeschLink(@org.springframework.data.repository.query.Param("token") String token);
}