package io.github.muddasirr.ledgerline.account;

public enum AccountType {
    /** Customer account. Can never go below zero. */
    USER,
    /** Per-currency funding account: the other side of every deposit, so it goes negative by design. */
    SYSTEM
}
