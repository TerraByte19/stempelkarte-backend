package com.example.stemplekarte.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Stripe ueber HTTP. Der Geheimschluessel kommt aus STRIPE_SECRET_KEY und
 * wird nie geloggt.
 */
@Component
public class StripeHttpApi implements StripeApi {

    private final String key;
    private final RestClient http;
    private final ObjectMapper json;

    public StripeHttpApi(@Value("${stempelkarte.stripe.secret-key:}") String key,
                         @Value("${stempelkarte.stripe.api-version:}") String version,
                         ObjectMapper json) {
        this.key = key == null ? "" : key.strip();
        this.json = json;
        JdkClientHttpRequestFactory fabrik = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        fabrik.setReadTimeout(Duration.ofSeconds(30));
        RestClient.Builder b = RestClient.builder()
                .requestFactory(fabrik)
                .baseUrl("https://api.stripe.com")
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + this.key);
        if (version != null && !version.isBlank()) {
            b.defaultHeader("Stripe-Version", version.strip());
        }
        this.http = b.build();
    }

    @Override
    public boolean bereit() { return !key.isEmpty(); }

    @Override
    public boolean live() { return key.startsWith("sk_live_") || key.startsWith("rk_live_"); }

    @Override
    public JsonNode get(String pfad) {
        return rufe(() -> http.get().uri(pfad).retrieve().body(JsonNode.class));
    }

    @Override
    public JsonNode post(String pfad, Map<String, String> felder) {
        String body = formular(felder);
        return rufe(() -> http.post().uri(pfad)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(body)
                .retrieve().body(JsonNode.class));
    }

    @Override
    public JsonNode post(String pfad, Map<String, String> felder, String idempotenz) {
        if (idempotenz == null || idempotenz.isBlank()) return post(pfad, felder);
        String body = formular(felder);
        return rufe(() -> http.post().uri(pfad)
                .header("Idempotency-Key", idempotenz)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(body)
                .retrieve().body(JsonNode.class));
    }

    @Override
    public JsonNode delete(String pfad) {
        return rufe(() -> http.delete().uri(pfad).retrieve().body(JsonNode.class));
    }

    private JsonNode rufe(java.util.function.Supplier<JsonNode> anfrage) {
        if (!bereit()) throw new StripeFehler(0, "kein_schluessel", "Stripe ist nicht eingerichtet");
        try {
            return anfrage.get();
        } catch (RestClientResponseException e) {
            String code = null;
            String meldung = "Stripe-Fehler " + e.getStatusCode().value();
            try {
                JsonNode fehler = json.readTree(e.getResponseBodyAsString()).path("error");
                if (fehler.hasNonNull("code")) code = fehler.get("code").asText();
                if (fehler.hasNonNull("message")) meldung = fehler.get("message").asText();
            } catch (Exception ignoriert) {
                // Antwort war kein JSON - die allgemeine Meldung reicht.
            }
            throw new StripeFehler(e.getStatusCode().value(), code, meldung);
        } catch (ResourceAccessException e) {
            throw new StripeFehler(0, "nicht_erreichbar", "Stripe ist nicht erreichbar");
        }
    }

    static String formular(Map<String, String> felder) {
        StringJoiner j = new StringJoiner("&");
        for (Map.Entry<String, String> f : felder.entrySet()) {
            j.add(URLEncoder.encode(f.getKey(), StandardCharsets.UTF_8) + "="
                    + URLEncoder.encode(f.getValue(), StandardCharsets.UTF_8));
        }
        return j.toString();
    }
}
