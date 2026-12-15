package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.ZustimmungNachweis;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ZustimmungNachweisRepository extends JpaRepository<ZustimmungNachweis, String> {

    List<ZustimmungNachweis> findByShopIdOrderByZeitpunktAsc(String shopId);
}
