package com.ledge.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import static com.ledge.Concurrency.runConcurrently;

import com.ledge.IntegrationTest;
import com.ledge.ledger.LedgerRepository;
import com.ledge.ledger.LedgerService;
import com.ledge.ledger.domain.Account;
import com.ledge.ledger.domain.InsufficientFundsException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The checkpoint for week 1: the ledger is correct under concurrency.
 *
 * <p>Each test releases all tasks at once from a start gate (CountDownLatch) so they really
 * do race, on 1,000 virtual threads competing for the 10-connection Hikari pool.
 */
@IntegrationTest
class TransferConcurrencyIntegrationTest {

    @Autowired
    LedgerService ledger;

    @Autowired
    LedgerRepository repository;

    @Autowired
    TransferService transfers;

    Wallets wallets;

    @BeforeEach
    void setUp() {
        wallets = new Wallets(ledger);
    }

    /**
     * 1,000 concurrent attempts to take 3 cents from a wallet holding 1,000 cents.
     * Exactly floor(1000 / 3) = 333 may succeed. Without locking, several transactions
     * would read the same balance, all pass the check, and the wallet would go negative.
     */
    @Test
    void thousandThreadsDrainingOneWalletNeverOverdrawIt() throws Exception {
        Account source = wallets.open(1_000);
        Account sink = wallets.open(0);

        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger declined = new AtomicInteger();
        ConcurrentLinkedQueue<Throwable> unexpected = new ConcurrentLinkedQueue<>();

        runConcurrently(1_000, i -> {
            try {
                transfers.transfer(source.id(), sink.id(), 3, "USD", "drain " + i);
                succeeded.incrementAndGet();
            } catch (InsufficientFundsException e) {
                declined.incrementAndGet();
            } catch (Throwable t) {
                unexpected.add(t);
            }
        });

        assertThat(unexpected).isEmpty();
        assertThat(succeeded.get()).isEqualTo(333);
        assertThat(declined.get()).isEqualTo(667);
        assertThat(wallets.balance(source)).isEqualTo(1);
        assertThat(wallets.balance(sink)).isEqualTo(999);
        assertLedgerConsistent();
    }

    /**
     * Opposite-direction transfers at the same time: A→B and B→A.
     * If each transaction locked "its from account first", T1 holds A and wants B while
     * T2 holds B and wants A: deadlock. Locking in account_id order makes that impossible,
     * so there must be zero failures of any kind.
     */
    @Test
    void oppositeTransfersDoNotDeadlock() throws Exception {
        Account a = wallets.open(10_000);
        Account b = wallets.open(10_000);
        ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();

        runConcurrently(1_000, i -> {
            try {
                if (i % 2 == 0) {
                    transfers.transfer(a.id(), b.id(), 7, "USD", null);
                } else {
                    transfers.transfer(b.id(), a.id(), 7, "USD", null);
                }
            } catch (Throwable t) {
                failures.add(t);
            }
        });

        assertThat(failures).isEmpty();                    // no deadlock aborts
        assertThat(wallets.balance(a)).isEqualTo(10_000);  // 500 out, 500 in
        assertThat(wallets.balance(b)).isEqualTo(10_000);
        assertLedgerConsistent();
    }

    /** A ring of transfers between 5 wallets: money moves around, the total never changes. */
    @Test
    void moneyIsConservedAcrossManyAccounts() throws Exception {
        List<Account> ring = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ring.add(wallets.open(1_000));
        }

        runConcurrently(1_000, i -> {
            Account from = ring.get(i % 5);
            Account to = ring.get((i + 1 + i % 3) % 5); // 1-3 steps around the ring, never itself
            try {
                transfers.transfer(from.id(), to.id(), 1 + (i % 50), "USD", null);
            } catch (InsufficientFundsException ignored) {
                // allowed: some wallets run dry
            }
        });

        long total = ring.stream().mapToLong(wallets::balance).sum();
        assertThat(total).isEqualTo(5_000);
        ring.forEach(w -> assertThat(wallets.balance(w)).isNotNegative());
        assertLedgerConsistent();
    }

    private void assertLedgerConsistent() {
        assertThat(repository.findUnbalancedEntryIds()).as("unbalanced entries").isEmpty();
        assertThat(repository.findBalanceDrift()).as("cached balance != SUM(postings)").isEmpty();
    }
}
