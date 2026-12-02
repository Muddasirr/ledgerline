package io.github.muddasirr.ledgerline.ledger;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/** A request to move money. For deposits {@code from} is null: the currency's system account pays. */
public record PostingCommand(Kind kind, UUID from, UUID to, long amount, String currency, String reference) {

    /** Stable hash of the request body, so a reused idempotency key with a different body is rejected. */
    public String fingerprint() {
        String canonical = String.join("|", kind.name(), String.valueOf(from), String.valueOf(to),
                Long.toString(amount), currency, reference == null ? "" : reference);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
