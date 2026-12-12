package com.example.stemplekarte.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Live-Pruefung 12.12.: /v3/api-docs und /swagger-ui waren in Produktion
 * offen und listeten jeden Endpunkt samt Feldern. Jetzt Standard aus
 * (SWAGGER_AKTIV), nur das Profil dev schaltet sie lokal an. Produktion
 * laeuft mit Profil prod (Dockerfile), das dev nicht liest.
 */
class SwaggerAusTest {

    private static Properties yaml(String datei) {
        YamlPropertiesFactoryBean f = new YamlPropertiesFactoryBean();
        f.setResources(new ClassPathResource(datei));
        return f.getObject();
    }

    @Test
    void standard_aus() {
        Properties p = yaml("application.yml");
        assertThat(p.getProperty("springdoc.api-docs.enabled")).isEqualTo("${SWAGGER_AKTIV:false}");
        assertThat(p.getProperty("springdoc.swagger-ui.enabled")).isEqualTo("${SWAGGER_AKTIV:false}");
    }

    @Test
    void prod_schaltetNichtsAn_devSchon() {
        Properties prod = yaml("application-prod.yml");
        assertThat(prod.getProperty("springdoc.api-docs.enabled")).isNull();
        assertThat(prod.getProperty("springdoc.swagger-ui.enabled")).isNull();
        Properties dev = yaml("application-dev.yml");
        assertThat(dev.getProperty("springdoc.api-docs.enabled")).isEqualTo("${SWAGGER_AKTIV:true}");
    }
}
