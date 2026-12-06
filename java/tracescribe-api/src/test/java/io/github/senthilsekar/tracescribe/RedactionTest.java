package io.github.senthilsekar.tracescribe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

// Same cases as the .NET RedactionAndClassifierTests, so both SDKs mask the same values.
class RedactionTest {
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "card     | paid with 4111 1111 1111 1111 | paid with [REDACTED:card]",
        "card     | ref 1234567890123456           | ref 1234567890123456",
        "note     | ssn 123-45-6789                | ssn [REDACTED:ssn]",
        "claim_id | CLM-2026-004211                | CLM-2026-004211",
        "vin      | 1HGCM82633A004352              | 1HGCM82633A004352",
        "note     | reach jane.doe@example.com     | reach [REDACTED:email]",
        "note     | call (555) 123-4567 today      | call [REDACTED:phone] today",
        "email    | anything                       | [REDACTED]",
        "EMAIL    | deny-list ignores case         | [REDACTED]",
    })
    void defaultRedactorMasksPiiShapes(String key, String input, String expected) {
        assertEquals(expected, new DefaultRedactor().redact(key, input));
    }

    @Test
    void unchangedValuesAreReturnedAsIs() {
        String value = "CLM-1";
        assertSame(value, new DefaultRedactor().redact("claim_id", value));
    }

    @Test
    void allowKeysSkipPatternsButNotTheDenyList() {
        RedactionOptions options = new RedactionOptions();
        options.allowKeys().add("adjuster_email");
        options.allowKeys().add("ssn");
        DefaultRedactor r = new DefaultRedactor(options);

        assertEquals("adj@insurer.com", r.redact("adjuster_email", "adj@insurer.com"));
        assertEquals("[REDACTED]", r.redact("ssn", "123-45-6789"));
    }

    @Test
    void patternDetectionCanBeTurnedOff() {
        DefaultRedactor r = new DefaultRedactor(new RedactionOptions().detectPatterns(false));
        assertEquals("jane@example.com", r.redact("note", "jane@example.com"));
        assertEquals("[REDACTED]", r.redact("password", "hunter2"));
    }
}
