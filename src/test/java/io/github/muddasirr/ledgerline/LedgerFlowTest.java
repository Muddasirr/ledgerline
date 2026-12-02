package io.github.muddasirr.ledgerline;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LedgerFlowTest extends IntegrationTest {

    @Test
    void transferMovesMoneyWithBalancedEntries() throws Exception {
        String alice = customer();
        String bob = customer();
        UUID a = openAccount(alice, "USD");
        UUID b = openAccount(bob, "USD");
        deposit(a, 10_000, "USD");

        String body = transfer(alice, "t-1", a, b, 2_500, "USD")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.kind").value("TRANSFER"))
                .andReturn().getResponse().getContentAsString();
        UUID txId = UUID.fromString(json.readTree(body).get("id").asText());

        assertThat(balance(a)).isEqualTo(7_500);
        assertThat(balance(b)).isEqualTo(2_500);
        assertThat(entryAmountsFor(txId)).containsExactly(-2_500L, 2_500L);
        assertThat(getJson(alice, "/api/v1/accounts/" + a).get("balance").asLong()).isEqualTo(7_500);
    }

    @Test
    void rejectsOverdraftAndLeavesBalancesUntouched() throws Exception {
        String alice = customer();
        UUID a = openAccount(alice, "USD");
        UUID b = openAccount(customer(), "USD");
        deposit(a, 100, "USD");

        transfer(alice, "t-1", a, b, 101, "USD")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_FUNDS"));
        assertThat(balance(a)).isEqualTo(100);
        assertThat(balance(b)).isZero();
    }

    @Test
    void rejectsCurrencyMismatch() throws Exception {
        String alice = customer();
        UUID usd = openAccount(alice, "USD");
        UUID eur = openAccount(customer(), "EUR");
        deposit(usd, 1_000, "USD");

        transfer(alice, "t-1", usd, eur, 10, "USD")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CURRENCY_MISMATCH"));
    }

    @Test
    void cannotSpendFromSomeoneElsesAccount() throws Exception {
        UUID victim = openAccount(customer(), "USD");
        deposit(victim, 1_000, "USD");
        String mallory = customer();
        UUID mine = openAccount(mallory, "USD");

        transfer(mallory, "steal", victim, mine, 500, "USD").andExpect(status().isNotFound());
        assertThat(balance(victim)).isEqualTo(1_000);
    }

    @Test
    void retryWithSameKeyIsReplayedNotRepeated() throws Exception {
        String alice = customer();
        UUID a = openAccount(alice, "USD");
        UUID b = openAccount(customer(), "USD");
        deposit(a, 1_000, "USD");

        String first = transfer(alice, "order-42", a, b, 300, "USD")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String second = transfer(alice, "order-42", a, b, 300, "USD")
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andReturn().getResponse().getContentAsString();

        assertThat(json.readTree(second)).isEqualTo(json.readTree(first));
        assertThat(balance(a)).isEqualTo(700);
    }

    @Test
    void reusingKeyForADifferentRequestIsRejected() throws Exception {
        String alice = customer();
        UUID a = openAccount(alice, "USD");
        UUID b = openAccount(customer(), "USD");
        deposit(a, 1_000, "USD");

        transfer(alice, "k", a, b, 300, "USD").andExpect(status().isCreated());
        transfer(alice, "k", a, b, 999, "USD")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        assertThat(balance(a)).isEqualTo(700);
    }

    @Test
    void idempotencyKeyIsRequiredAndBodyIsValidated() throws Exception {
        String alice = customer();
        UUID a = openAccount(alice, "USD");
        UUID b = openAccount(customer(), "USD");

        mvc.perform(post("/api/v1/transfers").header("Authorization", alice)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":\"%s\",\"toAccountId\":\"%s\",\"amount\":5,\"currency\":\"USD\"}"
                                .formatted(a, b)))
                .andExpect(status().isBadRequest());
        transfer(alice, "neg", a, b, -5, "USD").andExpect(status().isBadRequest());
    }

    @Test
    void statementPagesThroughEntriesWithCursor() throws Exception {
        String alice = customer();
        UUID a = openAccount(alice, "USD");
        UUID b = openAccount(customer(), "USD");
        deposit(a, 1_000, "USD");
        for (int i = 0; i < 4; i++) {
            transfer(alice, "s-" + i, a, b, 10, "USD").andExpect(status().isCreated());
        }
        String base = "/api/v1/accounts/" + a + "/statement?from=2000-01-01T00:00:00Z&to=2100-01-01T00:00:00Z&limit=2";

        var page1 = getJson(alice, base);
        var page2 = getJson(alice, base + "&cursor=" + page1.get("nextCursor").asText());
        var page3 = getJson(alice, base + "&cursor=" + page2.get("nextCursor").asText());

        assertThat(page1.get("lines")).hasSize(2);
        assertThat(page1.get("lines").get(0).get("amount").asLong()).isEqualTo(1_000);
        assertThat(page2.get("lines")).hasSize(2);
        assertThat(page3.get("lines")).hasSize(1);
        assertThat(page3.get("nextCursor").isNull()).isTrue();
        assertThat(page3.get("lines").get(0).get("balanceAfter").asLong()).isEqualTo(960);
    }
}
