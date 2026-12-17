package com.ledge.transfer;

import static com.ledge.ledger.domain.PostingLine.credit;
import static com.ledge.ledger.domain.PostingLine.debit;

import com.ledge.ledger.LedgerService;
import com.ledge.ledger.domain.Account;
import com.ledge.ledger.domain.AccountKind;
import com.ledge.ledger.domain.JournalEntry;
import java.util.List;
import java.util.UUID;

/** Test fixture: customer wallets (LIABILITY, no overdraft) funded from platform cash. */
public final class Wallets {

    private final LedgerService ledger;
    private final Account cash;

    public Wallets(LedgerService ledger) {
        this.ledger = ledger;
        this.cash = ledger.createAccount("PLATFORM", "test-" + UUID.randomUUID(), "cash", AccountKind.ASSET, "USD");
    }

    public Account open(long initialBalance) {
        Account wallet = ledger.createAccount("CUSTOMER", "cust-" + UUID.randomUUID(), "wallet",
                AccountKind.LIABILITY, "USD");
        if (initialBalance > 0) {
            // Customer deposits money: we hold more cash (asset up), and owe them more (liability up).
            ledger.post(new JournalEntry("deposit", UUID.randomUUID().toString(), null, List.of(
                    debit(cash.id(), initialBalance, "USD"),
                    credit(wallet.id(), initialBalance, "USD"))));
        }
        return wallet;
    }

    public long balance(Account account) {
        return ledger.getBalance(account.id()).balance();
    }
}
