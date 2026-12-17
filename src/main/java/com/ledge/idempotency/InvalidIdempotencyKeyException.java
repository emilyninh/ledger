package com.ledge.idempotency;

/** Missing/oversized key, or a key reused with a different request body. */
public class InvalidIdempotencyKeyException extends RuntimeException {
    public InvalidIdempotencyKeyException(String message) {
        super(message);
    }
}
