package io.github.senthilsekar.tracescribe;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;

/**
 * Entry point for triage-ready instrumentation. Wraps a business operation in a span that carries its intent,
 * expected outcome, decisions and final outcome.
 *
 * <pre>{@code
 * String number = Scribe.call("claim.fnol.submit", "claim accepted with a claim number", op -> {
 *     op.withContext("claim_id", claimId);
 *     String n = claims.submit(request);   // a thrown exception is recorded as an inferred failure
 *     op.succeed("claim number " + n + " issued");
 *     return n;
 * });
 * }</pre>
 *
 * <p>Uses {@link GlobalOpenTelemetry} unless {@link #setOpenTelemetry} is called, so with the OpenTelemetry Java
 * agent it needs no setup.
 */
public final class Scribe {
    /** Instrumentation scope name of the tracer and meter Tracescribe uses. */
    public static final String INSTRUMENTATION_NAME = "Tracescribe";

    static final ContextKey<String> INTENT_KEY = ContextKey.named("tracescribe.intent");

    private static volatile OpenTelemetry configured;

    private Scribe() {
    }

    /**
     * Uses {@code openTelemetry} instead of {@link GlobalOpenTelemetry}. Pass null to go back to the global
     * instance. Meant for applications that build their SDK by hand, and for tests.
     */
    public static void setOpenTelemetry(OpenTelemetry openTelemetry) {
        configured = openTelemetry;
    }

    /** The OpenTelemetry instance operations are recorded with. */
    public static OpenTelemetry openTelemetry() {
        OpenTelemetry o = configured;
        return o != null ? o : GlobalOpenTelemetry.get();
    }

    /**
     * Starts describing an operation. Finish with {@link ScribeOperation.Builder#call}, {@link
     * ScribeOperation.Builder#run} or {@link ScribeOperation.Builder#start}.
     *
     * @param intent stable, dotted, low-cardinality operation name, e.g. {@code claim.fnol.submit}
     */
    public static ScribeOperation.Builder operation(String intent) {
        return new ScribeOperation.Builder(intent);
    }

    /**
     * Starts an operation and makes it current. Close it with try-with-resources. Record the outcome inside the
     * {@code try} block: Java closes the resource before a {@code catch} block runs.
     */
    public static ScribeOperation begin(String intent) {
        return operation(intent).start();
    }

    /** Starts an operation with an expected outcome and makes it current. See {@link #begin(String)}. */
    public static ScribeOperation begin(String intent, String expected) {
        return operation(intent).expected(expected).start();
    }

    /**
     * Runs {@code body} inside an operation and returns its result. Returning records success unless the body
     * recorded another outcome; an exception is recorded as a failure with an inferred class, then rethrown.
     */
    public static <T, E extends Exception> T call(String intent, String expected, ScribeCallable<T, E> body) throws E {
        return operation(intent).expected(expected).call(body);
    }

    /** Runs {@code body} inside an operation. See {@link #call(String, String, ScribeCallable)}. */
    public static <E extends Exception> void run(String intent, String expected, ScribeRunnable<E> body) throws E {
        operation(intent).expected(expected).run(body);
    }

    /** The {@code tracescribe.intent} of the innermost operation in the current context, or null. */
    public static String currentIntent() {
        return intent(Context.current());
    }

    /** The {@code tracescribe.intent} of the innermost operation in {@code context}, or null. */
    public static String intent(Context context) {
        return context == null ? null : context.get(INTENT_KEY);
    }
}
