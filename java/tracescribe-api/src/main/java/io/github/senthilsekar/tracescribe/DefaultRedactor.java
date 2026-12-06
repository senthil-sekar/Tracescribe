package io.github.senthilsekar.tracescribe;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The default redaction policy: masks deny-listed keys entirely and masks PII-shaped substrings in other values.
 * This is a safety net, not a compliance control. Prefer keeping PII out of telemetry altogether.
 */
public final class DefaultRedactor implements Redactor {
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}");
    private static final Pattern SSN = Pattern.compile("\\b\\d{3}-\\d{2}-\\d{4}\\b");
    private static final Pattern CARD = Pattern.compile("\\b(?:\\d[ \\-]?){12,18}\\d\\b");
    private static final Pattern PHONE = Pattern.compile("(?<!\\w)(?:\\+?1[ .\\-]?)?\\(?\\d{3}\\)?[ .\\-]\\d{3}[ .\\-]\\d{4}\\b");

    private final RedactionOptions options;

    /** Creates a redactor with the default options. */
    public DefaultRedactor() {
        this(new RedactionOptions());
    }

    /** Creates a redactor with the given options. */
    public DefaultRedactor(RedactionOptions options) {
        this.options = Objects.requireNonNull(options, "options");
    }

    @Override
    public String redact(String key, String value) {
        if (value == null) {
            return null;
        }
        if (options.denyKeys().contains(key)) {
            return "[REDACTED]";
        }
        if (!options.detectPatterns() || options.allowKeys().contains(key)) {
            return value;
        }
        String result = EMAIL.matcher(value).replaceAll("[REDACTED:email]");
        result = SSN.matcher(result).replaceAll("[REDACTED:ssn]");
        result = replaceCards(result);
        result = PHONE.matcher(result).replaceAll("[REDACTED:phone]");
        return result.equals(value) ? value : result;
    }

    private static String replaceCards(String text) {
        Matcher m = CARD.matcher(text);
        StringBuffer sb = new StringBuffer();
        boolean changed = false;
        while (m.find()) {
            if (luhnValid(m.group())) {
                m.appendReplacement(sb, Matcher.quoteReplacement("[REDACTED:card]"));
                changed = true;
            }
        }
        if (!changed) {
            return text;
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static boolean luhnValid(String candidate) {
        int[] digits = candidate.chars().filter(Character::isDigit).map(c -> c - '0').toArray();
        if (digits.length < 13 || digits.length > 19) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < digits.length; i++) {
            int d = digits[digits.length - 1 - i];
            if (i % 2 == 1) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
        }
        return sum % 10 == 0;
    }
}
