package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.BetreiberHinweis;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BetreiberHinweisRepository extends JpaRepository<BetreiberHinweis, String> {

    List<BetreiberHinweis> findTop100ByOrderByErstelltAmDescIdDesc();

    List<BetreiberHinweis> findByGelesenFalse();

    long countByGelesenFalse();
}
