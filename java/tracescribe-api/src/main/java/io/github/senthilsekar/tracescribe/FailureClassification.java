package io.github.senthilsekar.tracescribe;

import java.util.Objects;

/** Result of failure inference: a {@code tracescribe.failure.class} value and, when known, whether a retry could work. */
public final class FailureClassification {
    private final String failureClass;
    private final Boolean retryable;

    /**
     * Creates a classification.
     *
     * @param failureClass one of {@link io.github.senthilsekar.tracescribe.semconv.FailureClassValues}
     * @param retryable whether a retry could plausibly succeed, or null when unknown
     */
    public FailureClassification(String failureClass, Boolean retryable) {
        this.failureClass = Objects.requireNonNull(failureClass, "failureClass");
        this.retryable = retryable;
    }

    /** The failure class. */
    public String failureClass() {
        return failureClass;
    }

    /** Whether a retry could plausibly succeed, or null when unknown. */
    public Boolean retryable() {
        return retryable;
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof FailureClassification)) {
            return false;
        }
        FailureClassification other = (FailureClassification) o;
        return failureClass.equals(other.failureClass) && Objects.equals(retryable, other.retryable);
    }

    @Override
    public int hashCode() {
        return Objects.hash(failureClass, retryable);
    }

    @Override
    public String toString() {
        return failureClass + (retryable == null ? "" : retryable ? " (retryable)" : " (not retryable)");
    }
}
