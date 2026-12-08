package com.example.stemplekarte.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/** ZahlungBuchung.zahlungDerRechnung: Zahlung einer Rechnung in alter und neuer API-Form. */
class RechnungsZahlungTest {

    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, JsonNode> antworten = new HashMap<>();
    private final List<String> gefragt = new ArrayList<>();
    private final Function<String, JsonNode> holen = pfad -> {
        gefragt.add(pfad);
        return antworten.get(pfad);
    };

    private JsonNode node(String text) {
        try {
            return json.readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String zahlung(String status, String intent, Boolean standard) {
        return "{\"status\":\"" + status + "\"" + (standard == null ? "" : ",\"is_default\":" + standard)
                + ",\"payment\":{\"type\":\"payment_intent\",\"payment_intent\":\"" + intent + "\"}}";
    }

    private JsonNode mitZahlungen(String... eintraege) {
        return node("{\"id\":\"in_1\",\"parent\":{},\"payments\":{\"data\":[" + String.join(",", eintraege) + "]}}");
    }

    @Test
    void mehrereOffene_dieStandardZahlungZaehlt() {
        JsonNode r = mitZahlungen(zahlung("open", "pi_alt", false), zahlung("open", "pi_standard", true),
                zahlung("open", "pi_drei", false));
        assertThat(ZahlungBuchung.zahlungDerRechnung(r, "open", holen).vorgang()).isEqualTo("pi_standard");
    }

    @Test
    void mehrereOffeneOhneStandard_dieErsteOffene() {
        JsonNode r = mitZahlungen(zahlung("canceled", "pi_weg", true), zahlung("open", "pi_eins", null),
                zahlung("open", "pi_zwei", null));
        assertThat(ZahlungBuchung.zahlungDerRechnung(r, "open", holen).vorgang()).isEqualTo("pi_eins");
    }

    @Test
    void keineOffene_dieErsteZaehlt() {
        JsonNode r = mitZahlungen(zahlung("canceled", "pi_erste", null), zahlung("paid", "pi_zweite", null));
        assertThat(ZahlungBuchung.zahlungDerRechnung(r, "open", holen).vorgang()).isEqualTo("pi_erste");
    }

    @Test
    void neueForm_ungueltigeOderFehlendeKennung_unlesbar_nichtsGefragt() {
        ZahlungBuchung.RechnungsZahlung ungueltig =
                ZahlungBuchung.zahlungDerRechnung(node("{\"id\":\"in_1/../x\",\"parent\":{}}"), "paid", holen);
        ZahlungBuchung.RechnungsZahlung ohne = ZahlungBuchung.zahlungDerRechnung(node("{\"parent\":{}}"), "paid", holen);
        assertThat(ungueltig.lesbar()).isFalse();
        assertThat(ungueltig.gefunden()).isFalse();
        assertThat(ohne.lesbar()).isFalse();
        assertThat(gefragt).isEmpty();
    }

    @Test
    void neueForm_rechnungBeiStripeUnbekannt_unlesbar() {
        ZahlungBuchung.RechnungsZahlung z =
                ZahlungBuchung.zahlungDerRechnung(node("{\"id\":\"in_9\",\"parent\":{}}"), "paid", holen);
        assertThat(z.lesbar()).isFalse();
        assertThat(gefragt).containsExactly("/v1/invoices/in_9");
    }

    @Test
    void alteFormOhneZahlung_keine_lesbar_nichtsGefragt() {
        ZahlungBuchung.RechnungsZahlung z = ZahlungBuchung.zahlungDerRechnung(node("{\"id\":\"in_1\"}"), "paid", holen);
        assertThat(z.lesbar()).isTrue();
        assertThat(z.gefunden()).isFalse();
        assertThat(gefragt).isEmpty();
    }
}
