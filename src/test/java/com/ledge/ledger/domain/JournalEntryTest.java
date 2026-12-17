package com.ledge.ledger.domain;

import static com.ledge.ledger.domain.PostingLine.credit;
import static com.ledge.ledger.domain.PostingLine.debit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JournalEntryTest {

    private final UUID cash = UUID.randomUUID();
    private final UUID payable = UUID.randomUUID();
    private final UUID fees = UUID.randomUUID();

    // ---- adversarial cases first

    @Test
    void rejectsUnbalancedEntry() {
        assertThatThrownBy(() -> entry(debit(cash, 100, "USD"), credit(payable, 99, "USD")))
                .isInstanceOf(InvalidEntryException.class)
                .hasMessageContaining("unbalanced in USD")
                .hasMessageContaining("= 1");
    }

    @Test
    void rejectsSinglePosting() {
        assertThatThrownBy(() -> entry(debit(cash, 100, "USD")))
                .isInstanceOf(InvalidEntryException.class)
                .hasMessageContaining("at least 2");
    }

    @Test
    void rejectsEmptyEntry() {
        assertThatThrownBy(() -> new JournalEntry("t", "s", null, List.of()))
                .isInstanceOf(InvalidEntryException.class);
    }

    @Test
    void rejectsZeroAndNegativeAmounts() {
        assertThatThrownBy(() -> debit(cash, 0, "USD")).isInstanceOf(InvalidEntryException.class);
        assertThatThrownBy(() -> debit(cash, -5, "USD")).isInstanceOf(InvalidEntryException.class);
    }

    @Test
    void currenciesMustBalanceSeparately() {
        // 100 USD debit vs 100 EUR credit: totals "match" numerically but this is not balanced.
        assertThatThrownBy(() -> entry(debit(cash, 100, "USD"), credit(payable, 100, "EUR")))
                .isInstanceOf(InvalidEntryException.class)
                .hasMessageContaining("EUR");
    }

    @Test
    void rejectsBadCurrencyCodes() {
        assertThatThrownBy(() -> debit(cash, 1, "usd")).isInstanceOf(InvalidEntryException.class);
        assertThatThrownBy(() -> debit(cash, 1, "US")).isInstanceOf(InvalidEntryException.class);
        assertThatThrownBy(() -> debit(cash, 1, null)).isInstanceOf(InvalidEntryException.class);
    }

    @Test
    void rejectsOverflowInsteadOfWrappingAround() {
        // Two debits of Long.MAX_VALUE would wrap to -2 with plain +.
        assertThatThrownBy(() -> entry(
                debit(cash, Long.MAX_VALUE, "USD"),
                debit(cash, Long.MAX_VALUE, "USD"),
                credit(payable, 1, "USD")))
                .isInstanceOf(InvalidEntryException.class)
                .hasMessageContaining("overflow");
    }

    @Test
    void requiresSource() {
        assertThatThrownBy(() -> new JournalEntry(" ", "s", null,
                List.of(debit(cash, 1, "USD"), credit(payable, 1, "USD"))))
                .isInstanceOf(InvalidEntryException.class)
                .hasMessageContaining("source_type");
    }

    @Test
    void postingsListIsDefensivelyCopied() {
        List<PostingLine> lines = new ArrayList<>(List.of(debit(cash, 1, "USD"), credit(payable, 1, "USD")));
        JournalEntry entry = new JournalEntry("t", "s", null, lines);
        lines.add(debit(cash, 1_000_000, "USD")); // mutate the caller's list afterwards
        assertThat(entry.lines()).hasSize(2);
    }

    // ---- happy paths

    @Test
    void acceptsCaptureWithFeeSplit() {
        // From the design doc: capture $100, merchant gets $97, we keep $3.
        UUID receivable = UUID.randomUUID();
        JournalEntry capture = entry(
                debit(receivable, 10_000, "USD"),
                credit(payable, 9_700, "USD"),
                credit(fees, 300, "USD"));
        assertThat(capture.lines()).hasSize(3);
    }

    @Test
    void acceptsMultiCurrencyEntryWhenEachCurrencyBalances() {
        UUID eurCash = UUID.randomUUID();
        UUID eurPayable = UUID.randomUUID();
        entry(debit(cash, 100, "USD"), credit(payable, 100, "USD"),
              debit(eurCash, 90, "EUR"), credit(eurPayable, 90, "EUR"));
    }

    @Test
    void reversalFlipsEveryDirection() {
        JournalEntry original = entry(debit(cash, 500, "USD"), credit(payable, 500, "USD"));
        JournalEntry reversal = original.reversal("reversal", "r1", "undo");
        assertThat(reversal.lines()).containsExactly(credit(cash, 500, "USD"), debit(payable, 500, "USD"));
    }

    private static JournalEntry entry(PostingLine... lines) {
        return new JournalEntry("test", UUID.randomUUID().toString(), null, List.of(lines));
    }
}
