package io.github.senthilsekar.tracescribe;

/**
 * A body of work run inside an operation by {@link Scribe#call}. Checked exceptions pass through, typed.
 *
 * @param <T> the result type
 * @param <E> the checked exception the body may throw ({@link RuntimeException} when none)
 */
@FunctionalInterface
public interface ScribeCallable<T, E extends Exception> {
    /** Runs the work. Record a specific outcome on {@code op} if returning isn't simply success. */
    T call(ScribeOperation op) throws E;
}
