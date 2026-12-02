package io.github.muddasirr.ledgerline.web;

import org.springframework.http.HttpStatus;

/** A business-rule failure with a stable machine-readable code, rendered as RFC 9457 problem details. */
public class LedgerException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public LedgerException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() { return status; }

    public String code() { return code; }

    public static LedgerException notFound(String what) {
        return new LedgerException(HttpStatus.NOT_FOUND, "NOT_FOUND", what + " not found");
    }

    public static LedgerException unprocessable(String code, String message) {
        return new LedgerException(HttpStatus.UNPROCESSABLE_ENTITY, code, message);
    }

    public static LedgerException conflict(String code, String message) {
        return new LedgerException(HttpStatus.CONFLICT, code, message);
    }

    public static LedgerException badRequest(String code, String message) {
        return new LedgerException(HttpStatus.BAD_REQUEST, code, message);
    }
}
