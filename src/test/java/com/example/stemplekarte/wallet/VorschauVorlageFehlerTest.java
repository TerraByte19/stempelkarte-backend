package com.example.stemplekarte.wallet;

import com.example.stemplekarte.config.AppProperties;
import com.example.stemplekarte.model.Card;
import com.example.stemplekarte.model.Customer;
import com.example.stemplekarte.model.CustomerCard;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.service.RewardService;
import de.brendamour.jpasskit.signing.PKSigningInformation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

/**
 * Bricht der Bau der Vorlage einer Testkarte mittendrin ab, bleibt kein
 * halber VORSCHAU-Ordner liegen (ApplePassService#generateVorschau).
 */
class VorschauVorlageFehlerTest {

    @TempDir Path ordner;

    @Test
    void fehlerBeimVorlagenBau_ordnerTrotzdemWeg() throws Exception {
        RewardService rewards = mock(RewardService.class);
        PassTemplateGenerator vorlagen = spy(new PassTemplateGenerator(rewards));
        ReflectionTestUtils.setField(vorlagen, "uploadPath", ordner.toString());
        AppProperties props = mock(AppProperties.class);
        when(props.apple()).thenReturn(
                new AppProperties.Apple("pass.test.karte", "TEAM", "Org", null, null, null, null, null));
        ApplePassService apple = new ApplePassService(props, vorlagen, rewards);
        apple.signingInfo(mock(PKSigningInformation.class));

        Shop shop = Shop.create("f@test.invalid", "hash", "Laden", 3);
        Card karte = Card.create(shop, "K", "x", 10, "R");
        CustomerCard test = CustomerCard.vorschau(Customer.vorschau("Max", "de"), karte, 3, 0, 0);
        Path halb = Paths.get(vorlagen.vorlagenOrdner(test));
        doAnswer(inv -> {
            Files.createDirectories(halb);
            Files.writeString(halb.resolve("icon.png"), "halb");
            throw new IOException("Platte voll");
        }).when(vorlagen).generateTemplate(any());

        assertThatThrownBy(() -> apple.generateVorschau(test)).isInstanceOf(IOException.class);
        assertThat(halb).doesNotExist();
    }
}
