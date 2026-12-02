package io.github.muddasirr.ledgerline.web;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import io.github.muddasirr.ledgerline.account.Account;
import io.github.muddasirr.ledgerline.ledger.LedgerTransaction;

/** Request and response bodies. Amounts are integers in minor units (cents), never floating point. */
public final class Dtos {

    private Dtos() {}

    static final long MAX_AMOUNT = 100_000_000_00L;

    public record OpenAccountRequest(@NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
                                     @NotBlank @Size(max = 80) String name) {}

    public record TransferRequest(@NotNull UUID fromAccountId,
                                  @NotNull UUID toAccountId,
                                  @NotNull @Positive @Max(MAX_AMOUNT) Long amount,
                                  @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
                                  @Size(max = 140) String reference) {}

    public record DepositRequest(@NotNull UUID accountId,
                                 @NotNull @Positive @Max(MAX_AMOUNT) Long amount,
                                 @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
                                 @Size(max = 140) String reference) {}

    public record AccountResponse(UUID id, String name, String currency, long balance, String type, Instant createdAt) {
        static AccountResponse of(Account a) {
            return new AccountResponse(a.getId(), a.getName(), a.getCurrency(), a.getBalance(), a.getType().name(),
                    a.getCreatedAt());
        }
    }

    public record TransactionResponse(UUID id, String kind, UUID fromAccountId, UUID toAccountId, long amount,
                                      String currency, String reference, Instant createdAt) {
        static TransactionResponse of(LedgerTransaction t) {
            return new TransactionResponse(t.getId(), t.getKind().name(), t.getFromAccountId(), t.getToAccountId(),
                    t.getAmount(), t.getCurrency(), t.getReference(), t.getCreatedAt());
        }
    }

    public record DailyVolume(LocalDate day, long debits, long credits, int txCount) {}
}
