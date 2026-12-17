package com.ledge.ledger;

import com.ledge.ledger.domain.Account;
import com.ledge.ledger.domain.AccountKind;
import com.ledge.ledger.domain.Direction;
import com.ledge.ledger.domain.JournalEntry;
import com.ledge.ledger.domain.PostingLine;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * All SQL for the ledger lives here. Postings and entries are only ever INSERTed;
 * the database rejects UPDATE/DELETE on them (V1__ledger_core.sql).
 */
@Repository
public class LedgerRepository {

    private final JdbcClient jdbc;

    public LedgerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- accounts

    public void insertAccount(Account account) {
        jdbc.sql("""
                INSERT INTO ledger_accounts (account_id, owner_type, owner_id, name, kind, currency)
                VALUES (:id, :ownerType, :ownerId, :name, :kind, :currency)
                """)
                .param("id", account.id())
                .param("ownerType", account.ownerType())
                .param("ownerId", account.ownerId())
                .param("name", account.name())
                .param("kind", account.kind().name())
                .param("currency", account.currency())
                .update();
    }

    public Optional<Account> findAccount(UUID accountId) {
        return jdbc.sql("SELECT * FROM ledger_accounts WHERE account_id = :id")
                .param("id", accountId)
                .query(LedgerRepository::mapAccount)
                .optional();
    }

    public Map<UUID, Account> findAccounts(Collection<UUID> accountIds) {
        if (accountIds.isEmpty()) {
            return Map.of();
        }
        return jdbc.sql("SELECT * FROM ledger_accounts WHERE account_id IN (:ids)")
                .param("ids", accountIds)
                .query(LedgerRepository::mapAccount)
                .list().stream()
                .collect(Collectors.toMap(Account::id, Function.identity()));
    }

    // ---------------------------------------------------------------- entries

    /**
     * Inserts the entry row unless one already exists for (source_type, source_id).
     *
     * <p>ON CONFLICT DO NOTHING is what makes posting idempotent under concurrency:
     * if two transactions race on the same source, the second one waits for the
     * first to commit, then inserts nothing and gets an empty result.
     *
     * @return true if this call inserted the row, false if it already existed
     */
    public boolean insertEntryIfAbsent(UUID entryId, JournalEntry entry) {
        int inserted = jdbc.sql("""
                INSERT INTO journal_entries (entry_id, source_type, source_id, description)
                VALUES (:id, :sourceType, :sourceId, :description)
                ON CONFLICT (source_type, source_id) DO NOTHING
                """)
                .param("id", entryId)
                .param("sourceType", entry.sourceType())
                .param("sourceId", entry.sourceId())
                .param("description", entry.description())
                .update();
        return inserted == 1;
    }

    public Optional<UUID> findEntryIdBySource(String sourceType, String sourceId) {
        return jdbc.sql("SELECT entry_id FROM journal_entries WHERE source_type = :t AND source_id = :s")
                .param("t", sourceType)
                .param("s", sourceId)
                .query(UUID.class)
                .optional();
    }

    public void insertPostings(UUID entryId, List<PostingLine> lines) {
        for (PostingLine line : lines) {
            jdbc.sql("""
                    INSERT INTO ledger_postings (entry_id, account_id, direction, amount, currency)
                    VALUES (:entryId, :accountId, :direction, :amount, :currency)
                    """)
                    .param("entryId", entryId)
                    .param("accountId", line.accountId())
                    .param("direction", line.direction().name())
                    .param("amount", line.amount())
                    .param("currency", line.currency())
                    .update();
        }
    }

    public List<PostingLine> findPostings(UUID entryId) {
        return jdbc.sql("""
                SELECT account_id, direction, amount, currency
                FROM ledger_postings WHERE entry_id = :id ORDER BY posting_id
                """)
                .param("id", entryId)
                .query((rs, n) -> new PostingLine(
                        rs.getObject("account_id", UUID.class),
                        Direction.valueOf(rs.getString("direction")),
                        rs.getLong("amount"),
                        rs.getString("currency")))
                .list();
    }

    // ---------------------------------------------------------------- balances

    /** Sum of debits minus sum of credits for one account. 0 if it has no postings. */
    public long debitsMinusCredits(UUID accountId) {
        return jdbc.sql("""
                SELECT COALESCE(SUM(CASE WHEN direction = 'DEBIT' THEN amount ELSE -amount END), 0)
                FROM ledger_postings WHERE account_id = :id
                """)
                .param("id", accountId)
                .query(Long.class)
                .single();
    }

    /**
     * Whole-ledger audit: ids of entries whose debits and credits differ in some
     * currency. Should always be empty; the nightly invariant check (week 3) runs this.
     */
    public List<UUID> findUnbalancedEntryIds() {
        return jdbc.sql("""
                SELECT DISTINCT entry_id FROM (
                    SELECT entry_id, currency
                    FROM ledger_postings
                    GROUP BY entry_id, currency
                    HAVING SUM(CASE WHEN direction = 'DEBIT' THEN amount ELSE -amount END) <> 0
                ) unbalanced
                """)
                .query(UUID.class)
                .list();
    }

    private static Account mapAccount(ResultSet rs, int rowNum) throws SQLException {
        return new Account(
                rs.getObject("account_id", UUID.class),
                rs.getString("owner_type"),
                rs.getString("owner_id"),
                rs.getString("name"),
                AccountKind.valueOf(rs.getString("kind")),
                rs.getString("currency"));
    }
}
