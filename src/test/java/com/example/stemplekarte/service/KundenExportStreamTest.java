package com.example.stemplekarte.service;

import com.example.stemplekarte.model.CardType;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.KundenExportZeile;
import com.example.stemplekarte.repository.ShopOrtRepository;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Der Export schreibt, WAEHREND er die Datenbank liest - er sammelt nicht
 * erst alles ein. Vorher wurde die ganze Datei als String und byte[] gebaut,
 * plus alle Kundenkarten als Entities: bei 50.000 Karten ein Vielfaches
 * des Heaps auf Render (rund 128 MB).
 *
 * Geprueft mit einem Stream, der bei Zeile 100.000 nachsieht, ob schon
 * Bytes in der Antwort angekommen sind. Und der Stream wird geschlossen
 * (sonst bliebe der Datenbank-Cursor offen).
 */
class KundenExportStreamTest {

    private static KundenExportZeile zeile(int i) {
        return new KundenExportZeile("Kunde " + i, "k" + i + "@test.de", true, null, null, "Kaffee",
                CardType.STAMP, true, i % 10, 0, null, 0, Instant.EPOCH, null, false, null, "de");
    }

    @Test
    void schreibtWaehrendErLiest_undSchliesstDenStream() throws Exception {
        AtomicLong geschrieben = new AtomicLong();
        OutputStream zaehler = new OutputStream() {
            @Override public void write(int b) { geschrieben.incrementAndGet(); }
            @Override public void write(byte[] b, int off, int len) { geschrieben.addAndGet(len); }
        };
        AtomicLong mittendrin = new AtomicLong(-1);
        AtomicBoolean geschlossen = new AtomicBoolean();
        int anzahl = 200_000;
        Stream<KundenExportZeile> quelle = IntStream.range(0, anzahl).mapToObj(i -> {
            if (i == 100_000) mittendrin.set(geschrieben.get());
            return zeile(i);
        }).onClose(() -> geschlossen.set(true));

        CustomerCardRepository repo = mock(CustomerCardRepository.class);
        Shop shop = mock(Shop.class);
        when(shop.getId()).thenReturn("SHOP-STREAM");
        when(repo.streamExport("SHOP-STREAM")).thenReturn(quelle);

        int n = new KundenExportService(repo, mock(ShopOrtRepository.class)).schreibe(shop, "de", zaehler);

        assertThat(n).isEqualTo(anzahl);
        assertThat(mittendrin.get()).as("Bytes in der Antwort bei Zeile 100.000").isGreaterThan(1_000_000);
        assertThat(geschlossen).isTrue();
    }
}
