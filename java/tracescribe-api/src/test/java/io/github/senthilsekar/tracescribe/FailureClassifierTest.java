package io.github.senthilsekar.tracescribe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.github.senthilsekar.tracescribe.semconv.FailureClassValues;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FailureClassifierTest {
    @ParameterizedTest
    @CsvSource({
        "java.util.concurrent.TimeoutException, dependency.timeout",
        "java.net.SocketTimeoutException, dependency.timeout",
        "java.net.http.HttpTimeoutException, dependency.timeout",
        "java.net.ConnectException, dependency",
        "java.sql.SQLTransientConnectionException, dependency",
        "org.springframework.web.client.ResourceAccessException, dependency",
        "io.github.resilience4j.circuitbreaker.CallNotPermittedException, dependency",
        "java.lang.IllegalArgumentException, data",
        "java.lang.NumberFormatException, data",
        "com.fasterxml.jackson.core.JsonParseException, data",
        "jakarta.validation.ConstraintViolationException, validation",
        "org.springframework.security.access.AccessDeniedException, policy",
        "java.lang.NullPointerException, internal",
        "java.lang.IllegalStateException, internal",
        "com.example.GatewayTimeoutError, dependency.timeout",
        "com.example.Outer$NestedTimeoutException, dependency.timeout",
    })
    void classifiesExceptionTypes(String type, String expected) {
        assertEquals(expected, FailureClassifier.fromExceptionType(type).failureClass());
    }

    @Test
    void unknownExceptionTypeIsUnclassified() {
        assertNull(FailureClassifier.fromExceptionType("com.example.DomainException"));
        assertNull(FailureClassifier.fromExceptionType(" "));
        assertNull(FailureClassifier.fromException(new IOException("disk")));
    }

    @ParameterizedTest
    @CsvSource({
        "401, policy, false", "403, policy, false", "429, policy, true", "408, dependency.timeout, true",
        "504, dependency.timeout, true", "400, validation, false", "409, validation, false", "422, validation, false",
        "404, data, false", "500, dependency, false", "502, dependency, true", "503, dependency, true",
    })
    void classifiesHttpStatus(int status, String expectedClass, boolean retryable) {
        FailureClassification c = FailureClassifier.fromHttpStatus(status);
        assertEquals(expectedClass, c.failureClass());
        assertEquals(retryable, c.retryable());
    }

    @Test
    void successStatusesAreNotFailures() {
        assertNull(FailureClassifier.fromHttpStatus(200));
        assertNull(FailureClassifier.fromHttpStatus(302));
    }

    @ParameterizedTest
    @CsvSource({"timeout, dependency.timeout", "connection_error, dependency", "503, dependency",
        "java.net.SocketTimeoutException, dependency.timeout"})
    void classifiesErrorType(String errorType, String expected) {
        assertEquals(expected, FailureClassifier.fromErrorType(errorType).failureClass());
    }

    @Test
    void walksSuperclassesAndCauses() {
        assertEquals(FailureClassValues.DEPENDENCY_TIMEOUT,
            FailureClassifier.fromException(new ExecutionException(new SocketTimeoutException("read timed out"))).failureClass());
        assertEquals(FailureClassValues.DEPENDENCY,
            FailureClassifier.fromException(new CompletionException(new UncheckedIOException(new ConnectException("refused")))).failureClass());
        assertEquals(FailureClassValues.INTERNAL,
            FailureClassifier.fromException(new MySubclassOfIllegalState()).failureClass());
    }

    @Test
    void readsStatusCodesExposedByExceptions() {
        assertEquals(new FailureClassification(FailureClassValues.POLICY, true),
            FailureClassifier.fromException(new IntStatusException(429)));
        // Spring-style: getStatusCode() returns an object with value().
        assertEquals(new FailureClassification(FailureClassValues.DEPENDENCY_TIMEOUT, true),
            FailureClassifier.fromException(new ObjectStatusException(504)));
        // A status method returning something that isn't an HTTP code is ignored.
        assertNull(FailureClassifier.fromException(new IntStatusException(7)));
    }

    static final class MySubclassOfIllegalState extends IllegalStateException {
        private static final long serialVersionUID = 1L;
    }

    public static final class IntStatusException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int status;

        IntStatusException(int status) {
            this.status = status;
        }

        public int getStatus() {
            return status;
        }
    }

    public static final class ObjectStatusException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final transient StatusCode code;

        ObjectStatusException(int code) {
            this.code = new StatusCode(code);
        }

        public StatusCode getStatusCode() {
            return code;
        }
    }

    public static final class StatusCode {
        private final int value;

        StatusCode(int value) {
            this.value = value;
        }

        public int value() {
            return value;
        }
    }
}
