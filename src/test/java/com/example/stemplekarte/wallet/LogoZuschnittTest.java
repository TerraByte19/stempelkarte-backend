package com.example.stemplekarte.wallet;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Zuschnitt des Laden-Logos bei Cloudinary.
 *
 * Vorher legte border("12px_solid_white") einen weissen Ring um jedes Logo -
 * im iPhone-Wallet sichtbar, der Inhaber wollte ihn weg. Rund, 660 x 660,
 * transparent aufgefuellt bleibt alles wie gehabt; nur der Rand faellt weg.
 */
class LogoZuschnittTest {

    private static List<String> teile(CloudinaryService.ImageType typ) {
        return Arrays.asList(CloudinaryService.zuschnitt(typ).generate().split(","));
    }

    @Test
    void logo_ohneWeissenRing() {
        assertThat(teile(CloudinaryService.ImageType.LOGO)).noneMatch(t -> t.startsWith("bo_"));
    }

    @Test
    void logo_sonstWieBisher_rund660Transparent() {
        assertThat(teile(CloudinaryService.ImageType.LOGO)).contains(
                "w_660", "h_660", "c_pad", "b_transparent", "r_max", "q_auto", "f_png");
    }
}
