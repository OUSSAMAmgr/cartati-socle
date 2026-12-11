package com.cartati.commons.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.cartati.commons.testapp.TestApplication;

/**
 * Un service qui dépend de cartati-commons obtient, sans configuration : Jackson strict, X-Transaction-Id
 * dans le MDC, erreurs ProblemDetail avec code stable, logs masqués.
 */
@SpringBootTest(classes = TestApplication.class,
        properties = "cartati.security.public-paths=/payments,/blocked,/transition/**,/boom,/inexistant")
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class CartatiCommonsAutoConfigurationTest {

    private static final String TX = "3f2a9c1e-7b4d-4e8a-9c21-5d6e7f809a1b";

    @Autowired
    private MockMvc mockMvc;

    private org.springframework.test.web.servlet.ResultActions pay(String json) throws Exception {
        return mockMvc.perform(post("/payments").header("X-Transaction-Id", TX)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void integer_amount_in_cents_is_accepted_and_dates_are_iso_utc() throws Exception {
        pay("{\"transactionId\":\"" + TX + "\",\"amount\":1250}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(1250))
                .andExpect(jsonPath("$.status").value("EN_ATTENTE"))
                .andExpect(jsonPath("$.createdAt").value("2026-12-11T10:15:30Z"));
    }

    @Test
    void decimal_amount_is_rejected_with_400_naming_the_field() throws Exception {
        pay("{\"transactionId\":\"" + TX + "\",\"amount\":12.5}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"))
                .andExpect(jsonPath("$.field").value("amount"))
                .andExpect(jsonPath("$.transactionId").value(TX));
    }

    @Test
    void amount_as_string_is_rejected() throws Exception {
        pay("{\"transactionId\":\"" + TX + "\",\"amount\":\"1250\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    void missing_amount_is_a_validation_error() throws Exception {
        pay("{\"transactionId\":\"" + TX + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors.amount").exists());
    }

    @Test
    void unknown_properties_are_tolerated() throws Exception {
        pay("{\"transactionId\":\"" + TX + "\",\"amount\":100,\"nouveauChamp\":true}")
                .andExpect(status().isOk());
    }

    @Test
    void transaction_id_header_goes_to_mdc_and_back_in_response() throws Exception {
        pay("{\"transactionId\":\"" + TX + "\",\"amount\":100}")
                .andExpect(header().string("X-Transaction-Id", TX))
                .andExpect(jsonPath("$.mdcTransactionId").value(TX));
    }

    @Test
    void non_uuid_transaction_id_header_is_ignored() throws Exception {
        mockMvc.perform(post("/payments").header("X-Transaction-Id", "abc FAUX LOG")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"transactionId\":\"" + TX + "\",\"amount\":100}"))
                .andExpect(status().isOk())
                .andExpect(header().doesNotExist("X-Transaction-Id"))
                .andExpect(jsonPath("$.mdcTransactionId").doesNotExist());
    }

    @Test
    void header_with_a_line_break_is_rejected_with_400_by_the_firewall() throws Exception {
        mockMvc.perform(post("/payments").header("X-Transaction-Id", "abc\nFAUX LOG")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"transactionId\":\"" + TX + "\",\"amount\":100}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    void business_exception_becomes_problem_detail_with_stable_code() throws Exception {
        mockMvc.perform(get("/blocked"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CARTE_BLOQUEE"))
                .andExpect(jsonPath("$.title").value("CARTE_BLOQUEE"))
                .andExpect(jsonPath("$.timestamp").exists());
    }

    @Test
    void forbidden_status_transition_is_409() throws Exception {
        mockMvc.perform(get("/transition/REFUSEE/AUTORISEE"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TRANSITION_INTERDITE"));
    }

    @Test
    void unexpected_error_is_500_without_technical_detail() throws Exception {
        mockMvc.perform(get("/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.detail").value("Erreur interne"));
    }

    @Test
    void unknown_route_keeps_404() throws Exception {
        mockMvc.perform(get("/inexistant")).andExpect(status().isNotFound());
    }

    @Test
    void shipped_logback_configuration_masks_pan_and_cvv_and_prints_transaction_id(CapturedOutput output)
            throws Exception {
        pay("{\"transactionId\":\"" + TX + "\",\"amount\":100}").andExpect(status().isOk());
        mockMvc.perform(get("/boom"));

        assertThat(output.getAll())
                .contains("Paiement reçu pan=411111******1111 cvv=***")
                .contains("tx=" + TX)
                .contains("détail technique 411111******1111")
                .doesNotContain("4111111111111111")
                .doesNotContain("cvv=123")
                .doesNotContain("nopex");
    }
}
