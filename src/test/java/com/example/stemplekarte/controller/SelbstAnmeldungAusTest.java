package com.example.stemplekarte.controller;

import com.example.stemplekarte.service.EmailService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Schalter SELBST_ANMELDUNG_AKTIV steht ab Werk auf aus. Dann darf sich
 * niemand selbst anmelden - auch nicht mit einem Link aus einer Mail von
 * vorher, und auch ein Bot ueber den Honigtopf bekommt kein "ok". Die
 * Website fragt GET und blendet den Anmelde-Weg aus.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SelbstAnmeldungAusTest {

    @Autowired private MockMvc mvc;
    @MockitoBean private EmailService mail;

    @Test
    void ausHeisstAktivFalseUnd404() throws Exception {
        mvc.perform(get("/api/public/anmeldung")).andExpect(status().isOk())
                .andExpect(jsonPath("$.aktiv").value(false));
        mvc.perform(post("/api/public/anmeldung").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Laden\",\"email\":\"aus@test.invalid\",\"password\":\"geheim123\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/public/anmeldung").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Bot\",\"email\":\"aus@test.invalid\",\"password\":\"geheim123\",\"website\":\"x\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/public/anmeldung/erneut").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"aus@test.invalid\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/public/anmeldung/bestaetigen").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"irgendwas\"}"))
                .andExpect(status().isNotFound());
        verify(mail, never()).sendAnmeldeMail(anyString(), anyString(), any(), any(), anyString(), anyInt());
    }
}
