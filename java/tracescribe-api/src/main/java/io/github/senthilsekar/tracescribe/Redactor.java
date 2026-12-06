package io.github.senthilsekar.tracescribe;

/** Decides whether a value must be masked before it leaves the process. */
@FunctionalInterface
public interface Redactor {
    /**
     * Returns the value to export: {@code value} itself when nothing needs masking, otherwise a masked copy.
     *
     * @param key the attribute key, without the {@code tracescribe.context.} prefix for context values
     * @param value the original value, rendered as a string
     */
    String redact(String key, String value);
}
