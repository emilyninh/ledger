package com.ledge.ledger;

import static com.ledge.ledger.LedgerServiceIntegrationTest.unique;
import static com.ledge.ledger.domain.PostingLine.credit;
import static com.ledge.ledger.domain.PostingLine.debit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ledge.IntegrationTest;
import com.ledge.ledger.LedgerService.PostedEntry;
import com.ledge.ledger.domain.Account;
import com.ledge.ledger.domain.AccountKind;
import com.ledge.ledger.domain.JournalEntry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * These tests bypass the Java domain on purpose and write raw SQL, the way a buggy
 * service or a person in psql might. The database must still refuse to corrupt the ledger.
 */
@IntegrationTest
class LedgerDatabaseGuardsIntegrationTest {

    @Autowired
    LedgerService ledger;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    LedgerRepository repository;

    Account cash;
    Account payable;

    @BeforeEach
    void accounts() {
        String owner = unique("guard");
        cash = ledger.createAccount("PLATFORM", owner, "cash", AccountKind.ASSET, "USD");
        payable = ledger.createAccount("MERCHANT", owner, "payable", AccountKind.LIABILITY, "USD");
    }

    @Test
    void postingsCannotBeUpdated() {
        PostedEntry posted = postValidEntry();

        assertThatThrownBy(() -> jdbc.sql("UPDATE ledger_postings SET amount = 1 WHERE entry_id = :id")
                .param("id", posted.entryId()).update())
                .hasStackTraceContaining("append-only");
    }

    @Test
    void postingsCannotBeDeleted() {
        PostedEntry posted = postValidEntry();

        assertThatThrownBy(() -> jdbc.sql("DELETE FROM ledger_postings WHERE entry_id = :id")
                .param("id", posted.entryId()).update())
                .hasStackTraceContaining("append-only");
    }

    @Test
    void entriesCannotBeDeletedOrTruncated() {
        PostedEntry posted = postValidEntry();

        assertThatThrownBy(() -> jdbc.sql("DELETE FROM journal_entries WHERE entry_id = :id")
                .param("id", posted.entryId()).update())
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE ledger_postings CASCADE").update())
                .hasStackTraceContaining("append-only");
    }

    @Test
    void unbalancedPostingsAreRejectedAtCommit() {
        UUID entryId = UUID.randomUUID();

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            insertEntry(entryId);
            insertPosting(entryId, cash.id(), "DEBIT", 100);
            insertPosting(entryId, payable.id(), "CREDIT", 99);
        })).hasStackTraceContaining("unbalanced");

        assertThat(countPostings(entryId)).isZero(); // whole transaction rolled back
    }

    @Test
    void entryWithNoPostingsIsRejectedAtCommit() {
        UUID entryId = UUID.randomUUID();

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> insertEntry(entryId)))
                .hasStackTraceContaining("unbalanced");
    }

    @Test
    void addingAPostingToAnAlreadyCommittedEntryIsRejected() {
        PostedEntry posted = postValidEntry();

        assertThatThrownBy(() -> tx.executeWithoutResult(status ->
                insertPosting(posted.entryId(), cash.id(), "DEBIT", 1)))
                .hasStackTraceContaining("unbalanced");
    }

    @Test
    void postingCurrencyMustMatchAccountCurrency() {
        UUID entryId = UUID.randomUUID();

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            insertEntry(entryId);
            jdbc.sql("""
                    INSERT INTO ledger_postings (entry_id, account_id, direction, amount, currency)
                    VALUES (:e, :a, 'DEBIT', 100, 'EUR')
                    """).param("e", entryId).param("a", cash.id()).update();
        })).hasStackTraceContaining("foreign key");
    }

    @Test
    void nonPositiveAmountsAreRejected() {
        UUID entryId = UUID.randomUUID();

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            insertEntry(entryId);
            insertPosting(entryId, cash.id(), "DEBIT", 0);
        })).hasStackTraceContaining("amount_check");
    }

    @Test
    void databaseRejectsANegativeBalanceEvenIfJavaIsBypassed() {
        // cash is an ASSET without overdraft: debits - credits must stay >= 0.
        assertThatThrownBy(() -> jdbc.sql(
                "UPDATE ledger_accounts SET debits_minus_credits = -1 WHERE account_id = :id")
                .param("id", cash.id()).update())
                .hasStackTraceContaining("ledger_accounts_no_overdraft");
    }

    @Test
    void driftAuditCatchesACachedBalanceThatDisagreesWithPostings() {
        postValidEntry(); // cash: +100 in both postings and cache
        // Simulate a buggy write path that moves the cache without a posting.
        jdbc.sql("UPDATE ledger_accounts SET debits_minus_credits = debits_minus_credits + 5 WHERE account_id = :id")
                .param("id", cash.id()).update();

        assertThat(repository.findBalanceDrift()).contains(cash.id());

        // Put it back so other tests' whole-ledger audits stay clean.
        jdbc.sql("UPDATE ledger_accounts SET debits_minus_credits = debits_minus_credits - 5 WHERE account_id = :id")
                .param("id", cash.id()).update();
        assertThat(repository.findBalanceDrift()).doesNotContain(cash.id());
    }

    // ------------------------------------------------------------- helpers

    private PostedEntry postValidEntry() {
        return ledger.post(new JournalEntry("guard_test", unique("src"), null,
                List.of(debit(cash.id(), 100, "USD"), credit(payable.id(), 100, "USD"))));
    }

    private void insertEntry(UUID entryId) {
        jdbc.sql("INSERT INTO journal_entries (entry_id, source_type, source_id) VALUES (:id, 'raw', :s)")
                .param("id", entryId).param("s", unique("raw")).update();
    }

    private void insertPosting(UUID entryId, UUID accountId, String direction, long amount) {
        jdbc.sql("""
                INSERT INTO ledger_postings (entry_id, account_id, direction, amount, currency)
                VALUES (:e, :a, :d, :amt, 'USD')
                """)
                .param("e", entryId).param("a", accountId).param("d", direction).param("amt", amount)
                .update();
    }

    private long countPostings(UUID entryId) {
        return jdbc.sql("SELECT count(*) FROM ledger_postings WHERE entry_id = :e")
                .param("e", entryId).query(Long.class).single();
    }
}
