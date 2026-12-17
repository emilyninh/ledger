package com.ledge.ledger.domain;

final class Text {
    private Text() {
    }

    static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new InvalidEntryException(field + " is required");
        }
        return value;
    }
}
