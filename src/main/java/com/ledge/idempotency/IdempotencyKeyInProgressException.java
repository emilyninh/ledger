package com.ledge.idempotency;

public class IdempotencyKeyInProgressException extends RuntimeException {
    public IdempotencyKeyInProgressException(String key) {
        super("a request with Idempotency-Key " + key + " is still in progress; retry later");
    }
}
