package com.ledge.ledger;

import com.ledge.ledger.LedgerRepository.AccountRow;
import com.ledge.ledger.domain.Account;
import com.ledge.ledger.domain.AccountKind;
import com.ledge.ledger.domain.AccountNotFoundException;
import com.ledge.ledger.domain.DuplicateSourceConflictException;
import com.ledge.ledger.domain.InsufficientFundsException;
import com.ledge.ledger.domain.InvalidEntryException;
import com.ledge.ledger.domain.JournalEntry;
import com.ledge.ledger.domain.PostingLine;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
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
        return createAccount(ownerType, ownerId, name, kind, currency, false);
    }

    @Transactional
    public Account createAccount(String ownerType, String ownerId, String name, AccountKind kind,
                                 String currency, boolean overdraftAllowed) {
        Account account = new Account(UUID.randomUUID(), ownerType, ownerId, name, kind, currency, overdraftAllowed);
        repository.insertAccount(account);
        return account;
    }

    @Transactional(readOnly = true)
    public Account getAccount(UUID accountId) {
        return getRow(accountId).account();
    }

    /** O(1): reads the cached running total, not SUM(postings). */
    @Transactional(readOnly = true)
    public Balance getBalance(UUID accountId) {
        AccountRow row = getRow(accountId);
        return new Balance(row.account(), row.balance());
    }

    /**
     * Records a journal entry. One transaction: the entry, its postings and the cached
     * balances all commit together, or nothing does.
     *
     * <pre>
     *   1. lock every account in the entry, in account_id order   (no deadlocks)
     *   2. insert the entry row, ON CONFLICT DO NOTHING            (idempotent by source)
     *        already there? → replay (same postings) or 409 (different)
     *   3. check no overdraft-protected account goes below zero    (on the locked, fresh balance)
     *   4. insert postings, move cached balances
     *   COMMIT → DB re-checks: entry balances (trigger), no overdraft (CHECK)
     * </pre>
     *
     * <p>Why lock before step 2? Every write path takes locks in the same order
     * (accounts, then the entry's unique key), so two transactions never wait on each other in a cycle.
     */
    @Transactional
    public PostedEntry post(JournalEntry entry) {
        // 1. Lock. The JournalEntry constructor already proved the entry balances.
        Map<UUID, AccountRow> accounts = lockAndValidate(entry.lines());

        // 2. Claim the business event.
        UUID newId = UUID.randomUUID();
        if (!repository.insertEntryIfAbsent(newId, entry)) {
            return replayOrConflict(entry);
        }

        // 3. Overdraft check. Must come after step 2: a replay must not fail just because
        //    the balance has changed since the original post.
        Map<UUID, Long> deltas = netDeltaPerAccount(entry.lines());
        deltas.forEach((accountId, delta) -> requireNoOverdraft(accounts.get(accountId), delta));

        // 4. Write.
        repository.insertPostings(newId, entry.lines());
        deltas.forEach(repository::applyDelta);
        return new PostedEntry(newId, false);
    }

    private Map<UUID, AccountRow> lockAndValidate(List<PostingLine> lines) {
        Set<UUID> ids = lines.stream().map(PostingLine::accountId).collect(Collectors.toSet());
        Map<UUID, AccountRow> accounts = repository.lockAccounts(ids);
        for (PostingLine line : lines) {
            AccountRow row = accounts.get(line.accountId());
            if (row == null) {
                throw new AccountNotFoundException(line.accountId());
            }
            if (!row.account().currency().equals(line.currency())) {
                throw new InvalidEntryException("posting currency " + line.currency()
                        + " does not match account " + line.accountId() + " currency " + row.account().currency());
            }
        }
        return accounts;
    }

    private PostedEntry replayOrConflict(JournalEntry entry) {
        UUID existingId = repository.findEntryIdBySource(entry.sourceType(), entry.sourceId())
                .orElseThrow(() -> new IllegalStateException("entry conflict but no row found"));
        if (!sameMultiset(repository.findPostings(existingId), entry.lines())) {
            throw new DuplicateSourceConflictException(entry.sourceType(), entry.sourceId());
        }
        return new PostedEntry(existingId, true);
    }

    private static void requireNoOverdraft(AccountRow row, long delta) {
        Account account = row.account();
        if (account.overdraftAllowed()) {
            return;
        }
        long balanceAfter = account.kind().balanceFrom(Math.addExact(row.debitsMinusCredits(), delta));
        if (balanceAfter < 0) {
            throw new InsufficientFundsException(account.id(), row.balance(), balanceAfter);
        }
    }

    /** account -> net (debits - credits) this entry applies to it. */
    private static Map<UUID, Long> netDeltaPerAccount(List<PostingLine> lines) {
        Map<UUID, Long> deltas = new TreeMap<>();
        lines.forEach(line -> deltas.merge(line.accountId(), line.signedAmount(), Math::addExact));
        return deltas;
    }

    private AccountRow getRow(UUID accountId) {
        return repository.findAccount(accountId).orElseThrow(() -> new AccountNotFoundException(accountId));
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
