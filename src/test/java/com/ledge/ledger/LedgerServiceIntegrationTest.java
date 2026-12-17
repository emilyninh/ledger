package com.ledge.ledger;

import static com.ledge.ledger.domain.PostingLine.credit;
import static com.ledge.ledger.domain.PostingLine.debit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ledge.IntegrationTest;
import com.ledge.ledger.LedgerService.PostedEntry;
import com.ledge.ledger.domain.Account;
import com.ledge.ledger.domain.AccountKind;
import com.ledge.ledger.domain.AccountNotFoundException;
import com.ledge.ledger.domain.DuplicateSourceConflictException;
import com.ledge.ledger.domain.InsufficientFundsException;
import com.ledge.ledger.domain.InvalidEntryException;
import com.ledge.ledger.domain.JournalEntry;
import com.ledge.ledger.domain.PostingLine;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

@IntegrationTest
class LedgerServiceIntegrationTest {

    @Autowired
    LedgerService ledger;

    @Autowired
    LedgerRepository repository;

    @Autowired
    JdbcClient jdbc;

    /**
     * The worked example from payment-system-breakdown.md §5, end to end:
     * $100 charge with a $3 fee, Visa settles, $25 partial refund, payout of the rest.
     */
    @Test
    void designDocWorkedExampleEndsWithTheExpectedBalances() {
        String m = unique("merchant");
        Account cash = account("PLATFORM", m, "cash", AccountKind.ASSET);
        Account receivable = account("PLATFORM", m, "card_receivable", AccountKind.ASSET);
        Account feeRevenue = account("PLATFORM", m, "fee_revenue", AccountKind.REVENUE);
        Account payable = account("MERCHANT", m, "payable", AccountKind.LIABILITY);

        post("capture", debit(receivable.id(), 10_000, "USD"),
                credit(payable.id(), 9_700, "USD"),
                credit(feeRevenue.id(), 300, "USD"));
        post("settle", debit(cash.id(), 10_000, "USD"), credit(receivable.id(), 10_000, "USD"));
        post("refund", debit(payable.id(), 2_500, "USD"), credit(cash.id(), 2_500, "USD"));
        post("payout", debit(payable.id(), 7_200, "USD"), credit(cash.id(), 7_200, "USD"));

        assertThat(balance(receivable)).isZero();
        assertThat(balance(payable)).isZero();
        assertThat(balance(cash)).isEqualTo(300);       // what we kept...
        assertThat(balance(feeRevenue)).isEqualTo(300); // ...equals what we earned
    }

    @Test
    void liabilityBalanceIsPositiveWhenWeOweTheMerchant() {
        String m = unique("merchant");
        Account receivable = account("PLATFORM", m, "card_receivable", AccountKind.ASSET);
        Account payable = account("MERCHANT", m, "payable", AccountKind.LIABILITY);

        post("capture", debit(receivable.id(), 500, "USD"), credit(payable.id(), 500, "USD"));

        assertThat(balance(receivable)).isEqualTo(500);
        assertThat(balance(payable)).isEqualTo(500); // not -500: shown on its normal (credit) side
    }

    @Test
    void replayingTheSameSourceReturnsTheOriginalEntryAndWritesNothing() {
        Account a = account("PLATFORM", unique("p"), "cash", AccountKind.ASSET);
        Account b = account("PLATFORM", unique("p"), "payable", AccountKind.LIABILITY);
        JournalEntry entry = entry("capture", unique("pay"), debit(a.id(), 100, "USD"), credit(b.id(), 100, "USD"));

        PostedEntry first = ledger.post(entry);
        PostedEntry second = ledger.post(entry);

        assertThat(first.replayed()).isFalse();
        assertThat(second.replayed()).isTrue();
        assertThat(second.entryId()).isEqualTo(first.entryId());
        assertThat(balance(a)).isEqualTo(100); // not 200
    }

    @Test
    void replayWithPostingsInADifferentOrderIsStillAReplay() {
        Account a = account("PLATFORM", unique("p"), "cash", AccountKind.ASSET);
        Account b = account("PLATFORM", unique("p"), "payable", AccountKind.LIABILITY);
        String source = unique("pay");
        PostingLine d = debit(a.id(), 100, "USD");
        PostingLine c = credit(b.id(), 100, "USD");

        PostedEntry first = ledger.post(entry("capture", source, d, c));
        PostedEntry second = ledger.post(entry("capture", source, c, d));

        assertThat(second.replayed()).isTrue();
        assertThat(second.entryId()).isEqualTo(first.entryId());
    }

    @Test
    void sameSourceWithDifferentPostingsIsAConflictNotASilentReplay() {
        Account a = account("PLATFORM", unique("p"), "cash", AccountKind.ASSET);
        Account b = account("PLATFORM", unique("p"), "payable", AccountKind.LIABILITY);
        String source = unique("pay");

        ledger.post(entry("capture", source, debit(a.id(), 100, "USD"), credit(b.id(), 100, "USD")));

        assertThatThrownBy(() -> ledger.post(
                entry("capture", source, debit(a.id(), 999, "USD"), credit(b.id(), 999, "USD"))))
                .isInstanceOf(DuplicateSourceConflictException.class);
        assertThat(balance(a)).isEqualTo(100);
    }

    @Test
    void postingToAnUnknownAccountFailsAndWritesNothing() {
        Account a = account("PLATFORM", unique("p"), "cash", AccountKind.ASSET);
        String source = unique("pay");

        assertThatThrownBy(() -> ledger.post(entry("capture", source,
                debit(a.id(), 100, "USD"), credit(UUID.randomUUID(), 100, "USD"))))
                .isInstanceOf(AccountNotFoundException.class);

        assertThat(repository.findEntryIdBySource("capture", source)).isEmpty();
        assertThat(balance(a)).isZero();
    }

    @Test
    void postingCurrencyMustMatchAccountCurrency() {
        Account usd = account("PLATFORM", unique("p"), "cash", AccountKind.ASSET);
        Account eur = ledger.createAccount("PLATFORM", unique("p"), "payable", AccountKind.LIABILITY, "EUR");

        // Balanced as far as the entry knows (both lines say EUR), but the debit account is USD.
        assertThatThrownBy(() -> ledger.post(entry("capture", unique("pay"),
                debit(usd.id(), 100, "EUR"), credit(eur.id(), 100, "EUR"))))
                .isInstanceOf(InvalidEntryException.class)
                .hasMessageContaining("does not match");
    }

    @Test
    void anyJournalEntryIsSubjectToTheOverdraftRuleNotOnlyTransfers() {
        Account cash = account("PLATFORM", unique("p"), "cash", AccountKind.ASSET);
        Account payable = account("MERCHANT", unique("m"), "payable", AccountKind.LIABILITY);

        // Paying out a merchant we owe nothing would take payable below zero.
        assertThatThrownBy(() -> post("payout", debit(payable.id(), 100, "USD"), credit(cash.id(), 100, "USD")))
                .isInstanceOf(InsufficientFundsException.class);
    }

    @Test
    void replayIsNotBlockedByABalanceThatChangedSinceTheOriginalPost() {
        Account cash = account("PLATFORM", unique("p"), "cash", AccountKind.ASSET);
        Account payable = account("MERCHANT", unique("m"), "payable", AccountKind.LIABILITY);
        post("capture", debit(cash.id(), 100, "USD"), credit(payable.id(), 100, "USD"));

        JournalEntry payout = entry("payout", unique("po"), debit(payable.id(), 100, "USD"), credit(cash.id(), 100, "USD"));
        ledger.post(payout); // payable is now 0

        // Retrying the payout must be a replay, not "insufficient funds".
        assertThat(ledger.post(payout).replayed()).isTrue();
    }

    @Test
    void cachedBalanceAlwaysEqualsSumOfPostings() {
        String m = unique("merchant");
        Account cash = account("PLATFORM", m, "cash", AccountKind.ASSET);
        Account payable = account("MERCHANT", m, "payable", AccountKind.LIABILITY);
        post("capture", debit(cash.id(), 700, "USD"), credit(payable.id(), 700, "USD"));
        post("refund", debit(payable.id(), 200, "USD"), credit(cash.id(), 200, "USD"));

        assertThat(balance(cash)).isEqualTo(repository.debitsMinusCredits(cash.id())).isEqualTo(500);
        assertThat(repository.findBalanceDrift()).isEmpty();
    }

    @Test
    void auditFindsNoUnbalancedEntries() {
        assertThat(repository.findUnbalancedEntryIds()).isEmpty();
    }

    // ------------------------------------------------------------- helpers

    private Account account(String ownerType, String ownerId, String name, AccountKind kind) {
        return ledger.createAccount(ownerType, ownerId, name, kind, "USD");
    }

    private void post(String sourceType, PostingLine... lines) {
        ledger.post(entry(sourceType, unique(sourceType), lines));
    }

    private long balance(Account account) {
        return ledger.getBalance(account.id()).balance();
    }

    private static JournalEntry entry(String sourceType, String sourceId, PostingLine... lines) {
        return new JournalEntry(sourceType, sourceId, null, List.of(lines));
    }

    static String unique(String prefix) {
        return prefix + "_" + UUID.randomUUID();
    }
}
