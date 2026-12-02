package io.github.muddasirr.ledgerline.ledger;

/** The authenticated API client (JWT subject) and whether it holds the admin scope. */
public record Caller(String id, boolean admin) {}
