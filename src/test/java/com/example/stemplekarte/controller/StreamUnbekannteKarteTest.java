package com.example.stemplekarte.controller;

import com.example.stemplekarte.service.CardService;
import com.example.stemplekarte.service.CustomerService;
import com.example.stemplekarte.service.RewardService;
import com.example.stemplekarte.wallet.ApplePassService;
import com.example.stemplekarte.wallet.GoogleWalletService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.NoSuchElementException;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Live-Fund 12.12.: eine offene Kartenseite einer geloeschten Karte rief den
 * SSE-Stream. Die NoSuchElementException ging an den allgemeinen Handler,
 * der JSON schreiben wollte - zu text/event-stream passt das nicht, im Log
 * landete HttpMediaTypeNotAcceptableException mit Stacktrace. Jetzt: 404
 * ohne Rumpf, direkt aus dem Controller.
 */
class StreamUnbekannteKarteTest {

    @Test
    void unbekannteKarte_schlichtes404() throws Exception {
        CustomerService kunden = mock(CustomerService.class);
        when(kunden.getOrCreateCustomerCard("CUST-X", "CARD-X"))
                .thenThrow(new NoSuchElementException("Karte nicht gefunden"));
        CustomerController c = new CustomerController(kunden, mock(CardService.class),
                mock(GoogleWalletService.class), mock(ApplePassService.class),
                mock(com.example.stemplekarte.service.CardEventHub.class), mock(RewardService.class));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(c)
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        mvc.perform(get("/api/customer/CUST-X/card/CARD-X/stream").accept("text/event-stream"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(""));
    }
}
