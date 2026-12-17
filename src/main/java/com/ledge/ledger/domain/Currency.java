package com.ledge.ledger.domain;

import java.util.regex.Pattern;

/** Validation for ISO-4217-shaped currency codes ("USD"). */
public final class Currency {
    private static final Pattern CODE = Pattern.compile("^[A-Z]{3}$");

    private Currency() {
    }

    public static String requireValid(String code) {
        if (code == null || !CODE.matcher(code).matches()) {
            throw new InvalidEntryException("currency must be a 3-letter upper-case code, got: " + code);
        }
        return code;
    }
}
