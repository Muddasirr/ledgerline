package io.github.muddasirr.ledgerline.web;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import io.github.muddasirr.ledgerline.account.Account;
import io.github.muddasirr.ledgerline.account.AccountRepository;
import io.github.muddasirr.ledgerline.account.StatementService;
import io.github.muddasirr.ledgerline.ledger.Caller;
import io.github.muddasirr.ledgerline.web.Dtos.AccountResponse;
import io.github.muddasirr.ledgerline.web.Dtos.DailyVolume;
import io.github.muddasirr.ledgerline.web.Dtos.OpenAccountRequest;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounts")
@Validated
public class AccountController {

    private final AccountRepository accounts;
    private final StatementService statements;
    private final JdbcClient jdbc;
    private final Clock clock;

    public AccountController(AccountRepository accounts, StatementService statements, JdbcClient jdbc, Clock clock) {
        this.accounts = accounts;
        this.statements = statements;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    AccountResponse open(@Valid @RequestBody OpenAccountRequest request, Authentication auth) {
        Account account = Account.open(auth.getName(), request.currency(), request.name(),
                clock.instant().truncatedTo(ChronoUnit.MICROS));
        return AccountResponse.of(accounts.save(account));
    }

    @GetMapping
    List<AccountResponse> mine(Authentication auth) {
        return accounts.findByOwnerIdOrderByCreatedAt(auth.getName()).stream().map(AccountResponse::of).toList();
    }

    @GetMapping("/{id}")
    AccountResponse get(@PathVariable UUID id, Authentication auth) {
        return AccountResponse.of(visible(id, Callers.of(auth)));
    }

    @GetMapping("/{id}/statement")
    StatementService.Page statement(@PathVariable UUID id,
                                    @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                    @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                    @RequestParam(defaultValue = "50") @Min(1) @Max(500) int limit,
                                    @RequestParam(required = false) String cursor,
                                    Authentication auth) {
        visible(id, Callers.of(auth));
        return statements.statement(id, from, to, limit, cursor);
    }

    @GetMapping("/{id}/daily-volumes")
    List<DailyVolume> dailyVolumes(@PathVariable UUID id,
                                   @RequestParam(defaultValue = "30") @Min(1) @Max(366) int days,
                                   Authentication auth) {
        visible(id, Callers.of(auth));
        return jdbc.sql("""
                SELECT day, debits, credits, tx_count FROM daily_volumes
                WHERE account_id = ? AND day > ? ORDER BY day DESC""")
                .params(id, LocalDate.now(clock).minusDays(days))
                .query(DailyVolume.class).list();
    }

    private Account visible(UUID id, Caller caller) {
        return accounts.findById(id)
                .filter(a -> caller.admin() || a.getOwnerId().equals(caller.id()))
                .orElseThrow(() -> LedgerException.notFound("Account " + id));
    }
}
