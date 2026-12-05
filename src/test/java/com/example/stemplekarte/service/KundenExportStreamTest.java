package com.example.stemplekarte.service;

import com.example.stemplekarte.model.CardType;
import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.KundenExportZeile;
import com.example.stemplekarte.repository.ShopOrtRepository;
import org.apache.catalina.connector.ClientAbortException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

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
@ExtendWith(OutputCaptureExtension.class)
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

    /**
     * Download mittendrin abgebrochen (Tab zu): die Antwort ist schon als
     * CSV unterwegs. Weiterwerfen hiesse, dass der GlobalExceptionHandler
     * JSON hinterherschreiben will. Also: aufhoeren, Stream schliessen, eine
     * WARN-Zeile ohne Stacktrace, keine Erfolgsmeldung.
     */
    @Test
    void abgebrochenerDownload_wirdNichtWeitergeworfen(CapturedOutput log) throws Exception {
        AtomicLong geschrieben = new AtomicLong();
        OutputStream bricht = new OutputStream() {
            @Override public void write(int b) throws java.io.IOException { write(new byte[]{(byte) b}, 0, 1); }
            @Override public void write(byte[] b, int off, int len) throws java.io.IOException {
                if (geschrieben.addAndGet(len) > 100_000) throw new ClientAbortException("Verbindung zu");
            }
        };
        AtomicBoolean geschlossen = new AtomicBoolean();
        Stream<KundenExportZeile> quelle = IntStream.range(0, 50_000).mapToObj(KundenExportStreamTest::zeile)
                .onClose(() -> geschlossen.set(true));
        CustomerCardRepository repo = mock(CustomerCardRepository.class);
        Shop shop = mock(Shop.class);
        when(shop.getId()).thenReturn("SHOP-ABBRUCH");
        when(repo.streamExport("SHOP-ABBRUCH")).thenReturn(quelle);

        int n = new KundenExportService(repo, mock(ShopOrtRepository.class)).schreibe(shop, "de", bricht);

        assertThat(n).isBetween(1, 49_999);
        assertThat(geschlossen).isTrue();
        assertThat(log.getOut())
                .contains("WARN")
                .contains("[EXPORT] Laden SHOP-ABBRUCH: Export nach " + n + " Zeilen abgebrochen (ClientAbortException: Verbindung zu)")
                .doesNotContain("hat Kundendaten exportiert")
                .doesNotContain("	at com.example");
    }

    @Test
    void schlichteIOException_beimAbschliessendenFlush() throws Exception {
        // Kleine Datei: alles liegt noch im Puffer, der Fehler kommt erst beim flush().
        OutputStream kaputt = new OutputStream() {
            @Override public void write(int b) throws java.io.IOException { throw new java.io.IOException("Broken pipe"); }
            @Override public void write(byte[] b, int off, int len) throws java.io.IOException { write(0); }
        };
        CustomerCardRepository repo = mock(CustomerCardRepository.class);
        Shop shop = mock(Shop.class);
        when(shop.getId()).thenReturn("SHOP-PIPE");
        when(repo.streamExport("SHOP-PIPE")).thenReturn(Stream.of(zeile(1), zeile(2)));

        int n = new KundenExportService(repo, mock(ShopOrtRepository.class)).schreibe(shop, "de", kaputt);
        assertThat(n).isEqualTo(2);
    }
}
