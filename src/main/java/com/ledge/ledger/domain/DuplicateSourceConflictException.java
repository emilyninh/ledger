package com.ledge.ledger.domain;

/**
 * The same (source_type, source_id) was posted before, but with different postings.
 * A replay must be identical; anything else is a bug in the caller, so we refuse it
 * instead of silently returning the old entry.
 */
public class DuplicateSourceConflictException extends RuntimeException {
    public DuplicateSourceConflictException(String sourceType, String sourceId) {
        super("journal entry for " + sourceType + "/" + sourceId
                + " already exists with different postings");
    }
}
