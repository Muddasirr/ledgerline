package io.github.muddasirr.ledgerline;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SecurityTest extends IntegrationTest {

    @Test
    void requiresAToken() throws Exception {
        mvc.perform(get("/api/v1/accounts")).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsTokensFromAnotherIssuerKey() throws Exception {
        mvc.perform(get("/api/v1/accounts").header("Authorization", "Bearer eyJhbGciOiJub25lIn0.e30."))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void readScopeCannotWrite() throws Exception {
        mvc.perform(post("/api/v1/accounts").header("Authorization", token("reader", "ledger:read"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"currency\":\"USD\",\"name\":\"x\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void onlyAdminsCanDeposit() throws Exception {
        String alice = customer();
        UUID a = openAccount(alice, "USD");
        mvc.perform(post("/api/v1/deposits").header("Authorization", alice).header("Idempotency-Key", "d")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountId\":\"%s\",\"amount\":1000000,\"currency\":\"USD\"}".formatted(a)))
                .andExpect(status().isForbidden());
    }

    @Test
    void operationalEndpointsArePublic() throws Exception {
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk());
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isOk());
    }
}
