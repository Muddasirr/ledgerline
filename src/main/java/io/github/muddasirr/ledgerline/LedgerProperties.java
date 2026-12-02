package io.github.muddasirr.ledgerline;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "ledgerline")
public record LedgerProperties(
        @DefaultValue Kafka kafka,
        @DefaultValue RateLimit rateLimit,
        @DefaultValue Partitions partitions,
        @DefaultValue Security security) {

    public record Kafka(@DefaultValue("ledger.transactions") String topic, @DefaultValue("3") int partitions) {}

    /** Token bucket per API client: {@code capacity} burst, refilled at {@code refillPerSecond}. */
    public record RateLimit(@DefaultValue("true") boolean enabled,
                            @DefaultValue("40") int capacity,
                            @DefaultValue("20") double refillPerSecond) {}

    /** How many future monthly partitions to keep created ahead of time. */
    public record Partitions(@DefaultValue("3") int monthsAhead) {}

    public record Security(@DefaultValue("false") boolean devTokens,
                           @DefaultValue("1h") Duration devTokenTtl) {}
}
