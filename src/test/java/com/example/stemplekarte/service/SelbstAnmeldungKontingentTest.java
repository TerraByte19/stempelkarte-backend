package com.example.stemplekarte.service;

import com.example.stemplekarte.repository.SelbstAnmeldungRepository;
import com.example.stemplekarte.repository.ShopRepository;
import com.example.stemplekarte.security.JwtService;
import com.example.stemplekarte.service.SelbstAnmeldungService.AnmeldeFehler;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tageskontingent der Anmelde-Mails. Ist es leer, antwortet das Formular
 * fuer JEDE Adresse gleich (503) - auch fuer eine, die schon einen Laden hat
 * und heute gar keine Mail mehr bekaeme. Sonst verriete der Unterschied, wer
 * Kunde ist. Und es faellt nicht still aus: der Betreiber bekommt einmal am
 * Tag einen Hinweis (vorher stand es nur im Log).
 */
class SelbstAnmeldungKontingentTest {

    private final SelbstAnmeldungRepository anmeldungen = mock(SelbstAnmeldungRepository.class);
    private final ShopRepository shops = mock(ShopRepository.class);
    private final EmailService mail = mock(EmailService.class);
    private final BetreiberHinweisService betreiber = mock(BetreiberHinweisService.class);

    private SelbstAnmeldungService dienst(int proTag) {
        // Ohne gesetzte Fassungen waere die Anmeldung aus (404).
        AgbService agb = mock(AgbService.class);
        when(agb.fassungenGesetzt()).thenReturn(true);
        SelbstAnmeldungService s = new SelbstAnmeldungService(anmeldungen, shops, mock(ShopService.class),
                mock(JwtService.class), mail, agb, Runnable::run, true, "https://app.test", proTag,
                SelbstAnmeldungService.JE_IP_UND_TAG);
        ReflectionTestUtils.setField(s, "betreiber", betreiber);
        return s;
    }

    @Test
    void leeresKontingent_503FuerNeueUndBekannteAdresse_undEinHinweis() {
        when(anmeldungen.findByEmail(anyString())).thenReturn(Optional.empty());
        when(shops.existsByEmail("alt@test.invalid")).thenReturn(true);
        when(mail.sendAnmeldeMail(anyString(), anyString(), any(), anyString(), any(Integer.class))).thenReturn(true);
        SelbstAnmeldungService s = dienst(1);

        s.anmelden("Erster", "neu1@test.invalid", "de", true, "10.0.0.1", Instant.now());
        verify(mail).sendAnmeldeMail(eq("neu1@test.invalid"), anyString(),
                eq(EmailService.AnmeldeMail.BESTAETIGEN), anyString(), eq(48));

        for (String e : new String[]{"neu2@test.invalid", "alt@test.invalid"}) {
            assertThatThrownBy(() -> s.anmelden("Zweiter", e, "de", true, "10.0.0.2", Instant.now()))
                    .isInstanceOfSatisfying(AnmeldeFehler.class, f -> {
                        assertThat(f.status()).isEqualTo(503);
                        assertThat(f.code()).isEqualTo("MAIL");
                    });
        }
        // Der bekannte Laden wurde gar nicht erst angefasst.
        verify(shops, times(0)).anmeldeHinweisVermerken(anyString(), any(), any());
        verify(betreiber, times(1)).melden(eq("ANMELDUNG_KONTINGENT"), eq(null), eq(null), anyString(), anyString());
    }
}
