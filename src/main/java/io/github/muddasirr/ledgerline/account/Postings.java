package io.github.muddasirr.ledgerline.account;

/** The only way balances change: package-private mutators exposed to the ledger as a pair. */
public final class Postings {

    private Postings() {}

    public static void move(Account from, Account to, long amount) {
        from.debit(amount);
        to.credit(amount);
    }
}
