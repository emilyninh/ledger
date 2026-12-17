package com.ledge.ledger.domain;

import java.util.UUID;

/** Posting would take an account without overdraft below zero. */
public class InsufficientFundsException extends RuntimeException {
    private final UUID accountId;

    public InsufficientFundsException(UUID accountId, long available, long balanceAfter) {
        super("insufficient funds in account " + accountId + ": available " + available
                + ", balance after posting would be " + balanceAfter);
        this.accountId = accountId;
    }

    public UUID accountId() {
        return accountId;
    }
}
