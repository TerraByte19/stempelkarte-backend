package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.ShopPayment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ShopPaymentRepository extends JpaRepository<ShopPayment, String> {
    Optional<ShopPayment> findByReference(String reference);
}
