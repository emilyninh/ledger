package com.ledge.ledger.domain;

import java.util.Objects;
import java.util.UUID;

/** A ledger account. Its balance is never stored here; it is derived from postings. */
public record Account(UUID id, String ownerType, String ownerId, String name, AccountKind kind, String currency) {
    public Account {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(kind, "kind");
        ownerType = Text.require(ownerType, "owner_type");
        ownerId = Text.require(ownerId, "owner_id");
        name = Text.require(name, "name");
        Currency.requireValid(currency);
    }
}
