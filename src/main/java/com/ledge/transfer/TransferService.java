package com.ledge.transfer;

import com.ledge.ledger.LedgerService;
import com.ledge.ledger.LedgerService.PostedEntry;
import com.ledge.ledger.domain.Account;
import com.ledge.ledger.domain.Direction;
import com.ledge.ledger.domain.InvalidEntryException;
import com.ledge.ledger.domain.JournalEntry;
import com.ledge.ledger.domain.PostingLine;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves money between two accounts of the same kind, e.g. wallet to wallet.
 *
 * <p>A transfer is just a two-posting journal entry. All the hard parts (locking,
 * overdraft, cached balances) live in {@link LedgerService#post}, so a journal entry
 * posted any other way gets exactly the same protection.
 */
@Service
public class TransferService {

    public static final String SOURCE_TYPE = "transfer";

    private final LedgerService ledger;

    public TransferService(LedgerService ledger) {
        this.ledger = ledger;
    }

    public record Transfer(UUID id, UUID fromAccountId, UUID toAccountId, long amount, String currency,
                           String description, UUID entryId) {
    }

    @Transactional
    public Transfer transfer(UUID fromAccountId, UUID toAccountId, long amount, String currency, String description) {
        if (fromAccountId.equals(toAccountId)) {
            throw new InvalidEntryException("cannot transfer from an account to itself");
        }
        Account from = ledger.getAccount(fromAccountId);
        Account to = ledger.getAccount(toAccountId);

        // "Decrease from, increase to" is only one debit + one credit when both accounts are
        // on the same normal side. Wallet (liability) → wallet: DEBIT from, CREDIT to.
        // Cash (asset) → cash: CREDIT from, DEBIT to. Mixed kinds are not a transfer.
        Direction normal = from.kind().normalBalance();
        if (normal != to.kind().normalBalance()) {
            throw new InvalidEntryException("transfer accounts must have the same normal balance side: "
                    + from.kind() + " → " + to.kind());
        }
        Direction decrease = normal.opposite();

        // The transfer id is new every call, so this method on its own is NOT idempotent.
        // Retries are made safe one layer up by the Idempotency-Key header (ADR 0007).
        UUID transferId = UUID.randomUUID();
        JournalEntry entry = new JournalEntry(SOURCE_TYPE, transferId.toString(), description, List.of(
                new PostingLine(fromAccountId, decrease, amount, currency),
                new PostingLine(toAccountId, decrease.opposite(), amount, currency)));

        PostedEntry posted = ledger.post(entry);
        return new Transfer(transferId, fromAccountId, toAccountId, amount, currency, description, posted.entryId());
    }
}
