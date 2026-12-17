package com.ledge.ledger.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * One line of a journal entry: move {@code amount} minor units on one side of one account.
 *
 * @param amount positive, in the currency's smallest unit (cents for USD). Never a float.
 */
public record PostingLine(UUID accountId, Direction direction, long amount, String currency) {
    public PostingLine {
        Objects.requireNonNull(accountId, "account_id");
        Objects.requireNonNull(direction, "direction");
        if (amount <= 0) {
            throw new InvalidEntryException("posting amount must be positive, got " + amount);
        }
        Currency.requireValid(currency);
    }

    public static PostingLine debit(UUID accountId, long amount, String currency) {
        return new PostingLine(accountId, Direction.DEBIT, amount, currency);
    }

    public static PostingLine credit(UUID accountId, long amount, String currency) {
        return new PostingLine(accountId, Direction.CREDIT, amount, currency);
    }

    /** +amount for a debit, -amount for a credit. */
    public long signedAmount() {
        return direction.sign() * amount;
    }

    /** The same line on the other side. Reversing every line of an entry undoes it. */
    public PostingLine reversed() {
        return new PostingLine(accountId, direction.opposite(), amount, currency);
    }
}
