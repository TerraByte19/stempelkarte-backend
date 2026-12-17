package com.example.stemplekarte.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Im Profil prod startet der Server nicht mit den Geheimnissen, die im
 * Quelltext stehen. Haelt auch fest, dass die Pruefung dieselben Werte kennt
 * wie application.yml: sonst waere sie nach einer Aenderung dort wirkungslos.
 */
class GeheimnisPruefungTest {

    private static final String JWT = "ein-eigener-schluessel-mit-mehr-als-32-zeichen";
    private static final String ADMIN = "eigenes-admin-geheimnis";

    private static ApplicationContextRunner server(String profil, String jwt, String admin) {
        return new ApplicationContextRunner().withUserConfiguration(GeheimnisPruefung.class)
                .withPropertyValues("spring.profiles.active=" + profil, "stempelkarte.jwt-secret=" + jwt,
                        "stempelkarte.admin-secret=" + admin);
    }

    private static void startetNicht(String jwt, String admin, String variable) {
        server("prod", jwt, admin).run(c -> {
            assertThat(c).hasFailed();
            StringBuilder alles = new StringBuilder();
            for (Throwable t = c.getStartupFailure(); t != null; t = t.getCause()) alles.append(t.getMessage()).append('\n');
            assertThat(alles.toString()).contains(variable)
                    .doesNotContain(GeheimnisPruefung.JWT_STANDARD, GeheimnisPruefung.ADMIN_STANDARD, JWT, ADMIN);
        });
    }

    @Test
    void prod_mitStandardwertOderLeer_startetNicht_ohneDenWertZuNennen() {
        startetNicht(GeheimnisPruefung.JWT_STANDARD, ADMIN, "JWT_SECRET");
        startetNicht("", ADMIN, "JWT_SECRET");
        startetNicht(JWT, GeheimnisPruefung.ADMIN_STANDARD, "ADMIN_SECRET");
        startetNicht(JWT, "", "ADMIN_SECRET");
        server("prod", JWT, ADMIN).run(c -> assertThat(c).hasNotFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "test"})
    void andereProfile_startenWieBisher(String profil) {
        server(profil, GeheimnisPruefung.JWT_STANDARD, GeheimnisPruefung.ADMIN_STANDARD).run(c -> assertThat(c).hasNotFailed());
    }

    @Test
    void standardwerteStehenSoInDerApplicationYml() throws Exception {
        String yml = new ClassPathResource("application.yml").getContentAsString(StandardCharsets.UTF_8);
        assertThat(yml).contains("${JWT_SECRET:" + GeheimnisPruefung.JWT_STANDARD + "}")
                .contains("${ADMIN_SECRET:" + GeheimnisPruefung.ADMIN_STANDARD + "}");
    }
}
