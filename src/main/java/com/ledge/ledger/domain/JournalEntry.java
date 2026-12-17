package com.ledge.ledger.domain;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * A request to record one business event in the ledger.
 *
 * <p><b>The invariant:</b> you cannot construct an unbalanced JournalEntry. For every
 * currency in it, total debits equal total credits. The database checks the same
 * rule again at commit (V1__ledger_core.sql), so a bug on either side is caught.
 *
 * @param sourceType what kind of business event this is ("payment_capture", "refund", ...)
 * @param sourceId   the id of that event. (sourceType, sourceId) is unique in the ledger,
 *                   which makes posting the same event twice a safe no-op.
 */
public record JournalEntry(String sourceType, String sourceId, String description, List<PostingLine> lines) {

    public JournalEntry {
        sourceType = Text.require(sourceType, "source_type");
        sourceId = Text.require(sourceId, "source_id");
        Objects.requireNonNull(lines, "postings");
        lines = List.copyOf(lines); // immutable, and rejects null elements

        if (lines.size() < 2) {
            throw new InvalidEntryException(
                    "a journal entry needs at least 2 postings, got " + lines.size());
        }
        requireBalanced(lines);
    }

    private static void requireBalanced(List<PostingLine> lines) {
        // currency -> (debits - credits). TreeMap so error messages are deterministic.
        Map<String, Long> net = new TreeMap<>();
        try {
            for (PostingLine line : lines) {
                net.merge(line.currency(), line.signedAmount(), Math::addExact);
            }
        } catch (ArithmeticException overflow) {
            throw new InvalidEntryException("posting amounts overflow a 64-bit total");
        }
        net.forEach((currency, debitsMinusCredits) -> {
            if (debitsMinusCredits != 0) {
                throw new InvalidEntryException("journal entry is unbalanced in " + currency
                        + ": debits - credits = " + debitsMinusCredits);
            }
        });
    }

    /** The entry that exactly undoes this one (used later for voids and corrections). */
    public JournalEntry reversal(String sourceType, String sourceId, String description) {
        return new JournalEntry(sourceType, sourceId, description,
                lines.stream().map(PostingLine::reversed).toList());
    }
}
