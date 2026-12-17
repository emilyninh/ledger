package com.ledge.ledger.domain;

import java.util.Objects;
import java.util.UUID;

/**
 * A ledger account. Its balance is not part of this record: the truth is the postings,
 * and the cached running total lives on the database row (ADR 0006).
 *
 * @param overdraftAllowed false (the default) means the balance may never go below zero
 *                         on its normal side, e.g. a customer wallet. Platform accounts
 *                         that legitimately go negative set this to true.
 */
public record Account(UUID id, String ownerType, String ownerId, String name, AccountKind kind,
                      String currency, boolean overdraftAllowed) {
    public Account {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(kind, "kind");
        ownerType = Text.require(ownerType, "owner_type");
        ownerId = Text.require(ownerId, "owner_id");
        name = Text.require(name, "name");
        Currency.requireValid(currency);
    }
}
