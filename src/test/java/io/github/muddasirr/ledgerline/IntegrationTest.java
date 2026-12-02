package io.github.muddasirr.ledgerline;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.muddasirr.ledgerline.security.LocalJwtConfig;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real Postgres, Redis and Kafka via Testcontainers, started once for the whole suite
 * (singleton containers) and shared by every Spring context.
 */
@SpringBootTest(properties = {
        "ledgerline.rate-limit.capacity=100000",
        "ledgerline.rate-limit.refill-per-second=100000",
        "ledgerline.outbox.poll-interval=100ms"})
@AutoConfigureMockMvc
@AutoConfigureObservability
public abstract class IntegrationTest {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka-native:3.8.0");

    static {
        Startables.deepStart(POSTGRES, REDIS, KAFKA).join();
    }

    @DynamicPropertySource
    static void containers(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;
    @Autowired protected JdbcClient jdbc;
    @Autowired private JwtEncoder jwtEncoder;

    protected String token(String subject, String... scopes) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(LocalJwtConfig.ISSUER).subject(subject)
                .issuedAt(now).expiresAt(now.plusSeconds(600))
                .claim("scope", String.join(" ", scopes))
                .build();
        return "Bearer " + jwtEncoder.encode(JwtEncoderParameters.from(claims)).getTokenValue();
    }

    /** A fresh customer with read+write scopes. Each test gets its own so tests don't interfere. */
    protected String customer() {
        return token("user-" + UUID.randomUUID(), "ledger:read", "ledger:write");
    }

    protected String admin() {
        return token("ops-" + UUID.randomUUID(), "ledger:read", "ledger:write", "ledger:admin");
    }

    protected UUID openAccount(String auth, String currency) throws Exception {
        String body = mvc.perform(post("/api/v1/accounts").header("Authorization", auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currency\":\"%s\",\"name\":\"Main\"}".formatted(currency)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(json.readTree(body).get("id").asText());
    }

    protected void deposit(UUID account, long amount, String currency) throws Exception {
        mvc.perform(post("/api/v1/deposits").header("Authorization", admin())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountId\":\"%s\",\"amount\":%d,\"currency\":\"%s\"}"
                                .formatted(account, amount, currency)))
                .andExpect(status().isCreated());
    }

    protected ResultActions transfer(String auth, String key, UUID from, UUID to, long amount, String currency)
            throws Exception {
        return mvc.perform(post("/api/v1/transfers").header("Authorization", auth)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"fromAccountId\":\"%s\",\"toAccountId\":\"%s\",\"amount\":%d,\"currency\":\"%s\"}"
                        .formatted(from, to, amount, currency)));
    }

    protected long balance(UUID account) {
        return jdbc.sql("SELECT balance FROM accounts WHERE id = ?").param(account).query(Long.class).single();
    }

    protected JsonNode getJson(String auth, String url) throws Exception {
        return json.readTree(mvc.perform(get(url).header("Authorization", auth))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    protected List<Long> entryAmountsFor(UUID transactionId) {
        return jdbc.sql("SELECT amount FROM ledger_entries WHERE transaction_id = ? ORDER BY amount")
                .param(transactionId).query(Long.class).list();
    }
}
