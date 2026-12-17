package com.ledge.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.From;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.LongRange;
import net.jqwik.api.constraints.Size;

/**
 * Property-based tests: instead of a few hand-picked examples, jqwik generates
 * a thousand random entries per property and tries to break the rule.
 * If one fails, it "shrinks" it to the smallest failing example.
 */
class JournalEntryPropertiesTest {

    private static final String USD = "USD";

    @Property
    void everyBalancedEntryIsAccepted(@ForAll("balancedLines") List<PostingLine> lines) {
        assertThatCode(() -> entry(lines)).doesNotThrowAnyException();
    }

    @Property
    void changingAnySingleAmountMakesItRejected(
            @ForAll("balancedLines") List<PostingLine> lines,
            @ForAll int index,
            @ForAll @LongRange(min = 1, max = 1_000_000) long delta) {
        List<PostingLine> tampered = new ArrayList<>(lines);
        int i = Math.floorMod(index, tampered.size());
        PostingLine original = tampered.get(i);
        tampered.set(i, new PostingLine(original.accountId(), original.direction(),
                original.amount() + delta, original.currency()));

        assertThatThrownBy(() -> entry(tampered)).isInstanceOf(InvalidEntryException.class);
    }

    @Property
    void flippingAnySingleDirectionMakesItRejected(
            @ForAll("balancedLines") List<PostingLine> lines, @ForAll int index) {
        List<PostingLine> tampered = new ArrayList<>(lines);
        int i = Math.floorMod(index, tampered.size());
        tampered.set(i, tampered.get(i).reversed());

        assertThatThrownBy(() -> entry(tampered)).isInstanceOf(InvalidEntryException.class);
    }

    @Property
    void reversalOfABalancedEntryIsBalanced(@ForAll("balancedLines") List<PostingLine> lines) {
        assertThatCode(() -> entry(lines).reversal("r", "r", null)).doesNotThrowAnyException();
    }

    /**
     * The ledger-wide version of the invariant: after ANY sequence of valid entries,
     * the sum of (debits - credits) across all accounts is exactly zero.
     * This is what "the books balance" means.
     */
    @Property
    void wholeLedgerAlwaysSumsToZero(@ForAll @Size(max = 30) List<@From("balancedLines") List<PostingLine>> entries) {
        Map<UUID, Long> netByAccount = new HashMap<>();
        for (List<PostingLine> lines : entries) {
            for (PostingLine line : entry(lines).lines()) {
                netByAccount.merge(line.accountId(), line.signedAmount(), Math::addExact);
            }
        }
        long total = netByAccount.values().stream().mapToLong(Long::longValue).sum();
        assertThat(total).isZero();
    }

    /**
     * Random balanced USD entries: 1-10 debits, and their total split into 1-10 credits
     * at random cut points. Accounts come from a small pool so they repeat across entries.
     */
    @Provide
    Arbitrary<List<PostingLine>> balancedLines() {
        Arbitrary<UUID> account = Arbitraries.of(accountPool());
        Arbitrary<List<Long>> debitAmounts =
                Arbitraries.longs().between(1, 1_000_000_000L).list().ofMinSize(1).ofMaxSize(10);

        return debitAmounts.flatMap(debits -> {
            long total = debits.stream().mapToLong(Long::longValue).sum();
            Arbitrary<List<Long>> credits = splitInto(total);
            return credits.flatMap(creditAmounts -> account.list().ofSize(debits.size() + creditAmounts.size())
                    .map(accounts -> {
                        List<PostingLine> lines = new ArrayList<>();
                        int a = 0;
                        for (long d : debits) {
                            lines.add(PostingLine.debit(accounts.get(a++), d, USD));
                        }
                        for (long c : creditAmounts) {
                            lines.add(PostingLine.credit(accounts.get(a++), c, USD));
                        }
                        return lines;
                    }));
        });
    }

    /** Splits {@code total} into 1-10 positive parts that add up to exactly {@code total}. */
    private static Arbitrary<List<Long>> splitInto(long total) {
        if (total == 1) {
            return Arbitraries.just(List.of(1L));
        }
        int maxCuts = (int) Math.min(9, total - 1);
        return Arbitraries.longs().between(1, total - 1).set().ofMaxSize(maxCuts).map(cutSet -> {
            List<Long> cuts = new ArrayList<>(cutSet);
            cuts.sort(null);
            List<Long> parts = new ArrayList<>();
            long previous = 0;
            for (long cut : cuts) {
                parts.add(cut - previous);
                previous = cut;
            }
            parts.add(total - previous);
            return parts;
        });
    }

    private static List<UUID> accountPool() {
        List<UUID> pool = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            pool.add(new UUID(0, i));
        }
        return pool;
    }

    private static JournalEntry entry(List<PostingLine> lines) {
        return new JournalEntry("test", "prop", null, lines);
    }
}
