package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.StripeGebuehr;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StripeGebuehrRepository extends JpaRepository<StripeGebuehr, String> {
}
