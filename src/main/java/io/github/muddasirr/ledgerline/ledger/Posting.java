package io.github.muddasirr.ledgerline.ledger;

/** Result of a posting attempt; {@code replayed} means an earlier request with the same key already did it. */
public record Posting(LedgerTransaction transaction, boolean replayed) {}
