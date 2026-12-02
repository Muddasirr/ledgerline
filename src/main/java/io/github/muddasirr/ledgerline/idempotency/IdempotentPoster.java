package io.github.muddasirr.ledgerline.idempotency;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import io.github.muddasirr.ledgerline.ledger.Caller;
import io.github.muddasirr.ledgerline.ledger.LedgerService;
import io.github.muddasirr.ledgerline.ledger.Posting;
import io.github.muddasirr.ledgerline.ledger.PostingCommand;
import io.github.muddasirr.ledgerline.web.LedgerException;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

/**
 * Idempotency in two layers.
 * <ol>
 *   <li>Redis lock per (client, key): concurrent duplicates get 409 straight away instead of
 *       queueing on row locks. The lock is released with compare-and-delete, so a slow request
 *       can never release a lock that a later request took after expiry.</li>
 *   <li>The database is the source of truth: UNIQUE (client_id, idempotency_key) plus a request
 *       hash. Completed requests are replayed from there, even if Redis was flushed.</li>
 * </ol>
 */
@Service
public class IdempotentPoster {

    private static final Duration LOCK_TTL = Duration.ofSeconds(30);
    private static final RedisScript<Long> RELEASE = RedisScript.of(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final LedgerService ledger;

    public IdempotentPoster(StringRedisTemplate redis, LedgerService ledger) {
        this.redis = redis;
        this.ledger = ledger;
    }

    public Posting post(PostingCommand cmd, Caller caller, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 255) {
            throw LedgerException.badRequest("IDEMPOTENCY_KEY_INVALID", "Idempotency-Key must be 1-255 characters");
        }
        String lockKey = "idem:" + caller.id() + ":" + idempotencyKey;
        String token = UUID.randomUUID().toString();
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(lockKey, token, LOCK_TTL))) {
            throw LedgerException.conflict("IDEMPOTENCY_IN_PROGRESS",
                    "A request with this Idempotency-Key is still being processed");
        }
        try {
            return ledger.post(cmd, caller, idempotencyKey);
        } catch (DataIntegrityViolationException e) {
            if (e.getMessage() != null && e.getMessage().contains("idempotency_unique")) {
                return ledger.replay(caller, idempotencyKey, cmd.fingerprint());
            }
            throw e;
        } finally {
            redis.execute(RELEASE, List.of(lockKey), token);
        }
    }
}
