package com.example.stemplekarte.repository;

import com.example.stemplekarte.model.SentNewsletter;
import com.example.stemplekarte.model.Shop;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SentNewsletterRepository extends JpaRepository<SentNewsletter, String> {

    // Newsletter eines Shops, neueste zuerst, seitenweise (für den Verlauf).
    Page<SentNewsletter> findByShopOrderBySentAtDesc(Shop shop, Pageable pageable);

    // Beim Start: Versände, die ein Neustart mittendrin erwischt hat.
    java.util.List<SentNewsletter> findByStatus(String status);

    // Beim Loeschen eines Ladens (AdminController#deleteShop): der Verlauf
    // haengt per Fremdschluessel am Shop.
    void deleteByShop(Shop shop);

    // Loeschen eines Ladens (LadenLoeschung): Bilder bei Cloudinary.
    @org.springframework.data.jpa.repository.Query("select u from SentNewsletter n join n.imageUrls u where n.shop = :shop")
    java.util.List<String> bildUrlsVonLaden(@org.springframework.data.repository.query.Param("shop") Shop shop);
}
