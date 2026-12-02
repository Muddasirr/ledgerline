package io.github.muddasirr.ledgerline;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestPropertySource(properties = {"ledgerline.rate-limit.capacity=3", "ledgerline.rate-limit.refill-per-second=0.01"})
class RateLimitTest extends IntegrationTest {

    @Test
    void throttlesPerClientWithRetryAfter() throws Exception {
        String alice = customer();
        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/api/v1/accounts").header("Authorization", alice)).andExpect(status().isOk());
        }
        mvc.perform(get("/api/v1/accounts").header("Authorization", alice))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
        // a different client has its own bucket
        mvc.perform(get("/api/v1/accounts").header("Authorization", customer())).andExpect(status().isOk());
    }
}
