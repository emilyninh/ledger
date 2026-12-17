package com.ledge.ledger.domain;

/** The request breaks a ledger rule (unbalanced, non-positive amount, bad currency...). */
public class InvalidEntryException extends RuntimeException {
    public InvalidEntryException(String message) {
        super(message);
    }
}
