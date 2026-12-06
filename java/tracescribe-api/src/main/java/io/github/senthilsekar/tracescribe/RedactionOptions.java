package io.github.senthilsekar.tracescribe;

import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;

/** Options for {@link DefaultRedactor}. */
public final class RedactionOptions {
    private final Set<String> denyKeys = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private final Set<String> allowKeys = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private boolean detectPatterns = true;

    /** Creates options with the default deny-list. */
    public RedactionOptions() {
        denyKeys.addAll(Arrays.asList(
            "ssn", "social_security_number", "tax_id", "dob", "date_of_birth", "driver_license",
            "drivers_license_number", "email", "phone", "phone_number", "address", "street_address",
            "card_number", "account_number", "routing_number", "bank_account", "password", "secret"));
    }

    /** Keys whose values are always masked. Matching ignores case. Mutable. */
    public Set<String> denyKeys() {
        return denyKeys;
    }

    /** Keys that skip pattern detection. The deny-list still wins. Mutable. */
    public Set<String> allowKeys() {
        return allowKeys;
    }

    /** Whether emails, phone numbers, card numbers and US SSNs inside values are masked. */
    public boolean detectPatterns() {
        return detectPatterns;
    }

    /** Turns pattern detection on or off. */
    public RedactionOptions detectPatterns(boolean value) {
        detectPatterns = value;
        return this;
    }
}
