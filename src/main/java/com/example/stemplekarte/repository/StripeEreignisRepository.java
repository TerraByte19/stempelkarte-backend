package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.StripeEreignis;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StripeEreignisRepository extends JpaRepository<StripeEreignis, String> {
}
