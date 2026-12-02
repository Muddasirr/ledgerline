package io.github.muddasirr.ledgerline.web;

import io.github.muddasirr.ledgerline.ledger.Caller;

import org.springframework.security.core.Authentication;

final class Callers {

    private Callers() {}

    static Caller of(Authentication auth) {
        boolean admin = auth.getAuthorities().stream().anyMatch(a -> "SCOPE_ledger:admin".equals(a.getAuthority()));
        return new Caller(auth.getName(), admin);
    }
}
