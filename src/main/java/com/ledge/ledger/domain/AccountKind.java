package com.ledge.ledger.domain;

/**
 * The accounting type of an account, which decides its "normal balance".
 *
 * <pre>
 *   kind       normal side   a DEBIT ...   a CREDIT ...   example
 *   ASSET      DEBIT         increases     decreases      cash, card network receivable
 *   EXPENSE    DEBIT         increases     decreases      processor fees we pay
 *   LIABILITY  CREDIT        decreases     increases      merchant payable (we owe them)
 *   REVENUE    CREDIT        decreases     increases      our fee revenue
 * </pre>
 */
public enum AccountKind {
    ASSET(Direction.DEBIT),
    EXPENSE(Direction.DEBIT),
    LIABILITY(Direction.CREDIT),
    REVENUE(Direction.CREDIT);

    private final Direction normalBalance;

    AccountKind(Direction normalBalance) {
        this.normalBalance = normalBalance;
    }

    public Direction normalBalance() {
        return normalBalance;
    }

    /**
     * Converts a raw "debits minus credits" total into the balance a human
     * expects to see: positive when the account holds what it normally holds.
     */
    public long balanceFrom(long debitsMinusCredits) {
        return normalBalance == Direction.DEBIT ? debitsMinusCredits : Math.negateExact(debitsMinusCredits);
    }
}
