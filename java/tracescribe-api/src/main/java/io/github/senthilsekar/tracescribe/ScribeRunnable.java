package io.github.senthilsekar.tracescribe;

/**
 * A body of work without a result, run inside an operation by {@link Scribe#run}.
 *
 * @param <E> the checked exception the body may throw ({@link RuntimeException} when none)
 */
@FunctionalInterface
public interface ScribeRunnable<E extends Exception> {
    /** Runs the work. Record a specific outcome on {@code op} if finishing isn't simply success. */
    void run(ScribeOperation op) throws E;
}
