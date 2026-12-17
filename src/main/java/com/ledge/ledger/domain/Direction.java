package com.ledge.ledger.domain;

/**
 * Which side of the ledger a posting is on.
 *
 * <p>Amounts are always positive; the direction carries the meaning (ADR 0001).
 * Only {@link #sign()} turns that into a signed number, for arithmetic.
 */
public enum Direction {
    DEBIT,
    CREDIT;

    /** +1 for DEBIT, -1 for CREDIT. Used for "debits minus credits" sums. */
    public long sign() {
        return this == DEBIT ? 1 : -1;
    }

    public Direction opposite() {
        return this == DEBIT ? CREDIT : DEBIT;
    }
}
