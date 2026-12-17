package com.ledge.ledger;

import com.ledge.ledger.domain.Account;
import com.ledge.ledger.domain.AccountKind;
import com.ledge.ledger.domain.AccountNotFoundException;
import com.ledge.ledger.domain.DuplicateSourceConflictException;
import com.ledge.ledger.domain.InvalidEntryException;
import com.ledge.ledger.domain.JournalEntry;
import com.ledge.ledger.domain.PostingLine;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LedgerService {

    private final LedgerRepository repository;

    public LedgerService(LedgerRepository repository) {
        this.repository = repository;
    }

    /** What happened when an entry was posted. */
    public record PostedEntry(UUID entryId, boolean replayed) {
    }

    /** An account's balance, signed by its normal side (see {@link AccountKind}). */
    public record Balance(Account account, long balance) {
    }

    @Transactional
    public Account createAccount(String ownerType, String ownerId, String name, AccountKind kind, String currency) {
        Account account = new Account(UUID.randomUUID(), ownerType, ownerId, name, kind, currency);
        repository.insertAccount(account);
        return account;
    }

    @Transactional(readOnly = true)
    public Account getAccount(UUID accountId) {
        return repository.findAccount(accountId).orElseThrow(() -> new AccountNotFoundException(accountId));
    }

    @Transactional(readOnly = true)
    public Balance getBalance(UUID accountId) {
        Account account = getAccount(accountId);
        return new Balance(account, account.kind().balanceFrom(repository.debitsMinusCredits(accountId)));
    }

    /**
     * Records a journal entry. The whole thing is one transaction: either the entry
     * and all its postings commit, or nothing does.
     *
     * <p>Posting the same (source_type, source_id) again with identical postings
     * returns the original entry with {@code replayed = true} and writes nothing.
     */
    @Transactional
    public PostedEntry post(JournalEntry entry) {
        // The JournalEntry constructor already proved the entry balances.
        // Here we check the parts that need the database.
        requireAccountsMatch(entry.lines());

        UUID newId = UUID.randomUUID();
        if (repository.insertEntryIfAbsent(newId, entry)) {
            repository.insertPostings(newId, entry.lines());
            return new PostedEntry(newId, false);
        }

        // Someone already posted this business event. Same postings -> safe replay.
        UUID existingId = repository.findEntryIdBySource(entry.sourceType(), entry.sourceId())
                .orElseThrow(() -> new IllegalStateException("entry conflict but no row found"));
        if (!sameMultiset(repository.findPostings(existingId), entry.lines())) {
            throw new DuplicateSourceConflictException(entry.sourceType(), entry.sourceId());
        }
        return new PostedEntry(existingId, true);
    }

    private void requireAccountsMatch(List<PostingLine> lines) {
        Set<UUID> ids = lines.stream().map(PostingLine::accountId).collect(Collectors.toSet());
        Map<UUID, Account> accounts = repository.findAccounts(ids);
        for (PostingLine line : lines) {
            Account account = accounts.get(line.accountId());
            if (account == null) {
                throw new AccountNotFoundException(line.accountId());
            }
            if (!account.currency().equals(line.currency())) {
                throw new InvalidEntryException("posting currency " + line.currency()
                        + " does not match account " + account.id() + " currency " + account.currency());
            }
        }
    }

    /** Same postings, ignoring order (the database does not promise insertion order). */
    private static boolean sameMultiset(List<PostingLine> a, List<PostingLine> b) {
        return a.size() == b.size() && counts(a).equals(counts(b));
    }

    private static Map<PostingLine, Integer> counts(List<PostingLine> lines) {
        Map<PostingLine, Integer> counts = new HashMap<>();
        lines.forEach(line -> counts.merge(line, 1, Integer::sum));
        return counts;
    }
}
