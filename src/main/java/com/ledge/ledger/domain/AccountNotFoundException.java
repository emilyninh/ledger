package com.ledge.ledger.domain;

import java.util.UUID;

public class AccountNotFoundException extends RuntimeException {
    public AccountNotFoundException(UUID accountId) {
        super("ledger account not found: " + accountId);
    }
}
