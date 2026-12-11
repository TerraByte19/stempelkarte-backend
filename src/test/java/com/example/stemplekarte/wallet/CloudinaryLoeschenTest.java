package com.example.stemplekarte.wallet;

import com.cloudinary.Cloudinary;
import com.cloudinary.Uploader;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Bilder loeschen: nur eigene (Ordner stampit/), nie fremde Adressen. */
class CloudinaryLoeschenTest {

    @Test
    void publicId_nurAusEigenenAdressen() {
        assertThat(CloudinaryService.publicIdAus(
                "https://res.cloudinary.com/dzu/image/upload/v1712345/stampit/logos/logo-SHOP-AB12CD34.png"))
                .isEqualTo("stampit/logos/logo-SHOP-AB12CD34");
        assertThat(CloudinaryService.publicIdAus(
                "https://res.cloudinary.com/dzu/image/upload/c_fill,w_100/v1/stampit/heroes/hero-SHOP-1.png"))
                .isEqualTo("stampit/heroes/hero-SHOP-1");
        assertThat(CloudinaryService.publicIdAus("https://example.com/v1/stampit/logos/x.png")).isNull();
        assertThat(CloudinaryService.publicIdAus(
                "https://res.cloudinary.com/dzu/image/upload/v1/anderes/logo.png")).isNull();
        assertThat(CloudinaryService.publicIdAus("http://res.cloudinary.com/dzu/image/upload/v1/stampit/a.png")).isNull();
        assertThat(CloudinaryService.publicIdAus(null)).isNull();
        assertThat(CloudinaryService.publicIdAus("")).isNull();
    }

    @Test
    void loesche_ruftDestroy_wirftNie() throws Exception {
        Cloudinary cloudinary = mock(Cloudinary.class);
        Uploader uploader = mock(Uploader.class);
        when(cloudinary.uploader()).thenReturn(uploader);
        when(uploader.destroy(eq("stampit/logos/logo-SHOP-1"), anyMap())).thenReturn(Map.of("result", "ok"));
        when(uploader.destroy(eq("stampit/logos/logo-SHOP-2"), anyMap())).thenThrow(new RuntimeException("Netz"));
        CloudinaryService s = new CloudinaryService(cloudinary);

        assertThat(s.loesche("https://res.cloudinary.com/d/image/upload/v1/stampit/logos/logo-SHOP-1.png")).isTrue();
        assertThat(s.loesche("https://res.cloudinary.com/d/image/upload/v1/stampit/logos/logo-SHOP-2.png")).isFalse();
        assertThat(s.loesche("https://example.com/fremd.png")).isFalse();
        verify(uploader, never()).destroy(eq("fremd"), any());
    }

    @Test
    void loescheDatei_nurEigenerOrdner_undNurMitSchluessel() throws Exception {
        Cloudinary mit = new Cloudinary(Map.of("cloud_name", "d", "api_key", "k", "api_secret", "s"));
        Cloudinary ohne = new Cloudinary(Map.of("cloud_name", "d", "api_key", "k", "api_secret", ""));
        for (Cloudinary c : new Cloudinary[]{mit, ohne}) {
            Cloudinary spion = org.mockito.Mockito.spy(c);
            Uploader uploader = mock(Uploader.class);
            org.mockito.Mockito.doReturn(uploader).when(spion).uploader();
            when(uploader.destroy(any(), anyMap())).thenReturn(Map.of("result", "not found"));
            CloudinaryService s = new CloudinaryService(spion);

            assertThat(s.loescheDatei("stampit/originals/logo-orig-SHOP-1")).isEqualTo(c == mit);
            assertThat(s.loescheDatei("fremd/logo")).isFalse();
            assertThat(s.loescheDatei(null)).isFalse();
            verify(uploader, never()).destroy(eq("fremd/logo"), any());
            if (c == ohne) verify(uploader, never()).destroy(any(), any());
        }
    }
}
