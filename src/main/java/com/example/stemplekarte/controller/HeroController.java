package com.example.stemplekarte.controller;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtAuthFilter;
import com.example.stemplekarte.wallet.CloudinaryService;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

@Tag(name = "Hero", description = "Hero-Image-Upload fuer Laden")
@RestController
@RequestMapping("/api/shop")
public class HeroController {

    private final ShopRepository shopRepo;
    private final CloudinaryService cloudinary;

    public HeroController(ShopRepository shopRepo, CloudinaryService cloudinary) {
        this.shopRepo = shopRepo;
        this.cloudinary = cloudinary;
    }

    // Optional, damit Tests den Controller ohne diesen Teil bauen koennen.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.example.stemplekarte.service.OriginalBilder originalBilder;

    /** Nach dem Speichern: das vorige Original loeschen, wenn es keiner mehr braucht. */
    private void altesOriginalWeg(Shop shop, String frueher) {
        if (originalBilder != null) originalBilder.aufraeumen(shop, frueher);
    }

    public record HeroUploadRequest(String base64, String extension, String originalBase64,
                                    String originalUrl) {}

    @PostMapping("/hero")
    public Map<String, String> uploadHero(@RequestBody HeroUploadRequest req,
                                          Authentication auth) {
        Shop shop = ((JwtAuthFilter.ShopPrincipal) auth.getPrincipal()).shop();

        String url = cloudinary.upload(req.base64(), "hero-" + shop.getId(),
                CloudinaryService.ImageType.HERO);
        shop.setHeroImageUrl(url);

        Map<String, String> out = new HashMap<>();
        out.put("heroImageUrl", url);
        String origAlt = shop.getHeroOriginalUrl();
        String orig = BildOriginal.zumNeuenBild(cloudinary, req.originalBase64(), req.originalUrl(),
                origAlt, "hero-orig-" + shop.getId());
        shop.setHeroOriginalUrl(orig);
        out.put("heroOriginalUrl", orig != null ? orig : "");
        shopRepo.save(shop);
        altesOriginalWeg(shop, origAlt);
        return out;
    }
}