package com.example.stemplekarte.config;

import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.wallet.GoogleWalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Testlaeufe erreichen Google und Cloudinary nicht, auch auf dem Rechner mit
 * der echten Schluesseldatei (src/test/resources/config/application.yml).
 * Der Rest der application.yml gilt weiter.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:keinedienste;DB_CLOSE_DELAY=-1")
class KeineEchtenDiensteTest {

    @Autowired private AppProperties props;
    @Autowired private GoogleWalletService google;
    @Value("${cloudinary.api-secret}") private String cloudinarySecret;

    @Test
    void keinSchluesselFuerGoogleUndCloudinary() {
        assertThat(props.google().serviceAccountPath()).isEmpty();
        assertThat(cloudinarySecret).isEmpty();
        Card karte = Card.create(Shop.create("g@test.invalid", "hash", "Laden", 3), "Karte", "x", 10, "Kaffee");
        CustomerCard cc = CustomerCard.create(Customer.create("Kunde", "k@test.invalid"), karte);
        assertThatThrownBy(() -> google.generateSaveUrl(cc))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("nicht konfiguriert");
    }

    @Test
    void uebrigeEinstellungenGeltenWeiter() {
        assertThat(props.google().issuerId()).isEqualTo("3388000000023146979");
        assertThat(props.google().classSuffix()).isEqualTo("stempelkarte_class_v1");
        assertThat(props.rewardThreshold()).isEqualTo(10);
    }
}
