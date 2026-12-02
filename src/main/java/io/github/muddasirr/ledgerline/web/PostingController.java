package io.github.muddasirr.ledgerline.web;

import jakarta.validation.Valid;

import io.github.muddasirr.ledgerline.idempotency.IdempotentPoster;
import io.github.muddasirr.ledgerline.ledger.Kind;
import io.github.muddasirr.ledgerline.ledger.Posting;
import io.github.muddasirr.ledgerline.ledger.PostingCommand;
import io.github.muddasirr.ledgerline.web.Dtos.DepositRequest;
import io.github.muddasirr.ledgerline.web.Dtos.TransactionResponse;
import io.github.muddasirr.ledgerline.web.Dtos.TransferRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Money movement. Both endpoints require an {@code Idempotency-Key} header: retrying with the
 * same key returns the original result (200 + {@code Idempotent-Replayed: true}) instead of
 * moving money twice.
 */
@RestController
@RequestMapping("/api/v1")
public class PostingController {

    private final IdempotentPoster poster;

    public PostingController(IdempotentPoster poster) {
        this.poster = poster;
    }

    @PostMapping("/transfers")
    ResponseEntity<TransactionResponse> transfer(@RequestHeader("Idempotency-Key") String key,
                                                 @Valid @RequestBody TransferRequest r, Authentication auth) {
        var cmd = new PostingCommand(Kind.TRANSFER, r.fromAccountId(), r.toAccountId(), r.amount(), r.currency(),
                r.reference());
        return respond(poster.post(cmd, Callers.of(auth), key));
    }

    @PostMapping("/deposits")
    ResponseEntity<TransactionResponse> deposit(@RequestHeader("Idempotency-Key") String key,
                                                @Valid @RequestBody DepositRequest r, Authentication auth) {
        var cmd = new PostingCommand(Kind.DEPOSIT, null, r.accountId(), r.amount(), r.currency(), r.reference());
        return respond(poster.post(cmd, Callers.of(auth), key));
    }

    private static ResponseEntity<TransactionResponse> respond(Posting posting) {
        var body = TransactionResponse.of(posting.transaction());
        if (posting.replayed()) {
            return ResponseEntity.ok().header("Idempotent-Replayed", "true").body(body);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }
}
