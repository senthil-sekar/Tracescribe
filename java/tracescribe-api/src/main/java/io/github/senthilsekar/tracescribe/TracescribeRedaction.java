package io.github.senthilsekar.tracescribe;

import java.util.Objects;

/** Process-wide redaction default. */
public final class TracescribeRedaction {
    private static volatile Redactor defaultRedactor = new DefaultRedactor();

    private TracescribeRedaction() {
    }

    /**
     * The redactor used for context values and exception messages recorded by {@link Scribe}, and by the SDK
     * module's exporters when they are not given one. Set it once at startup.
     */
    public static Redactor getDefault() {
        return defaultRedactor;
    }

    /** Replaces the default redactor. */
    public static void setDefault(Redactor redactor) {
        defaultRedactor = Objects.requireNonNull(redactor, "redactor");
    }

    /** Applies {@code redactor}, or the default when it is null, to free text such as a message. */
    public static String redactText(String text, String key, Redactor redactor) {
        return (redactor != null ? redactor : defaultRedactor).redact(key, text);
    }
}
