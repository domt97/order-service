package com.dotran.oms.order.application.support;

import lombok.experimental.UtilityClass;

/** The rule every text field of a contract follows (BR-ORD-15, BR-CRT-09). */
@UtilityClass
public class ContractText {

    /**
     * Absent only when optional (an optional field may also be empty); when required, not blank
     * ({@link String#isBlank()}, i.e. {@link Character#isWhitespace}); at most {@code max} code points, as JSON Schema
     * {@code maxLength} counts; no NUL and no unpaired surrogate ({@code codePoints()} yields a lone or reversed half as
     * its own surrogate value).
     */
    public static boolean valid(String value, int max, boolean required) {
        if (value == null) {
            return !required;
        }
        if (required && value.isBlank()) {
            return false;
        }
        if (value.codePointCount(0, value.length()) > max) {
            return false;
        }
        return value.codePoints().noneMatch(c -> c == 0 || (c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE));
    }
}
