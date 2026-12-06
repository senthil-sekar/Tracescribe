package io.github.senthilsekar.tracescribe;

import io.github.senthilsekar.tracescribe.semconv.FailureClassValues;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * Infers {@code tracescribe.failure.class} from signals other code already produces: exception types, the
 * OpenTelemetry {@code error.type} attribute and HTTP status codes.
 */
public final class FailureClassifier {
    private static final Map<String, FailureClassification> BY_EXCEPTION_NAME = new HashMap<>();
    private static final String[] STATUS_METHODS = {"getRawStatusCode", "getStatusCode", "statusCode", "getStatus", "status"};

    static {
        timeout("TimeoutException", "SocketTimeoutException", "HttpTimeoutException", "HttpConnectTimeoutException",
            "InterruptedByTimeoutException", "SQLTimeoutException", "QueryTimeoutException");
        put(FailureClassValues.DEPENDENCY, true, "ConnectException", "UnknownHostException", "NoRouteToHostException",
            "PortUnreachableException", "SocketException", "SQLTransientException", "SQLTransientConnectionException",
            "SQLRecoverableException", "ResourceAccessException", "WebClientRequestException", "CallNotPermittedException",
            "BulkheadFullException", "ServiceUnavailableException");
        put(FailureClassValues.DEPENDENCY, null, "SQLException", "DataAccessException", "JDBCException");
        put(FailureClassValues.DATA, false, "NumberFormatException", "DateTimeParseException", "DateTimeException",
            "ParseException", "JsonProcessingException", "JsonParseException", "JsonMappingException",
            "MismatchedInputException", "NoSuchElementException", "MalformedURLException", "URISyntaxException");
        put(FailureClassValues.VALIDATION, false, "ValidationException", "ConstraintViolationException",
            "MethodArgumentNotValidException", "BindException");
        put(FailureClassValues.POLICY, false, "SecurityException", "AccessDeniedException", "AuthenticationException",
            "AuthorizationDeniedException", "NotAuthorizedException", "ForbiddenException");
        put(FailureClassValues.INTERNAL, false, "NullPointerException", "IllegalStateException",
            "IndexOutOfBoundsException", "ArrayIndexOutOfBoundsException", "StringIndexOutOfBoundsException",
            "ClassCastException", "UnsupportedOperationException", "ArithmeticException",
            "ConcurrentModificationException");
    }

    private FailureClassifier() {
    }

    private static void timeout(String... names) {
        put(FailureClassValues.DEPENDENCY_TIMEOUT, true, names);
    }

    private static void put(String failureClass, Boolean retryable, String... names) {
        for (String name : names) {
            BY_EXCEPTION_NAME.put(name, new FailureClassification(failureClass, retryable));
        }
    }

    /**
     * Classifies a live exception. Looks, in order, at an HTTP status code the exception exposes (a
     * {@code getStatusCode()}, {@code getRawStatusCode()} or {@code getStatus()} method, as on Spring, JAX-RS and
     * Azure SDK exceptions), then at the exception's class and superclasses, then at its causes.
     *
     * @return the classification, or null when nothing matched
     */
    public static FailureClassification fromException(Throwable exception) {
        int depth = 0;
        for (Throwable ex = exception; ex != null && depth < 8; ex = ex.getCause(), depth++) {
            Integer code = statusCodeOf(ex);
            if (code != null) {
                FailureClassification fromStatus = fromHttpStatus(code);
                if (fromStatus != null) {
                    return fromStatus;
                }
            }
            for (Class<?> t = ex.getClass(); t != null && !isRoot(t); t = t.getSuperclass()) {
                FailureClassification fromType = fromExceptionType(t.getSimpleName());
                if (fromType != null) {
                    return fromType;
                }
            }
            if (ex.getCause() == ex) {
                break;
            }
        }
        return null;
    }

    private static boolean isRoot(Class<?> t) {
        return t == Throwable.class || t == Exception.class || t == RuntimeException.class || t == Error.class
            || t == Object.class;
    }

    private static Integer statusCodeOf(Throwable ex) {
        for (String name : STATUS_METHODS) {
            Object value;
            try {
                Method m = ex.getClass().getMethod(name);
                if (m.getParameterCount() != 0) {
                    continue;
                }
                value = m.invoke(ex);
            } catch (ReflectiveOperationException | RuntimeException e) {
                continue;
            }
            Integer code = asStatusCode(value);
            if (code != null) {
                return code;
            }
        }
        return null;
    }

    private static Integer asStatusCode(Object value) {
        if (value instanceof Integer) {
            int i = (Integer) value;
            return i >= 100 && i <= 599 ? i : null;
        }
        if (value == null) {
            return null;
        }
        // Spring's HttpStatusCode / HttpStatus expose value().
        try {
            Method m = value.getClass().getMethod("value");
            Object inner = m.invoke(value);
            return inner instanceof Integer ? asStatusCode(inner) : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Classifies from a full or simple exception class name, such as the {@code exception.type} attribute.
     *
     * @return the classification, or null when nothing matched
     */
    public static FailureClassification fromExceptionType(String exceptionType) {
        if (exceptionType == null || exceptionType.trim().isEmpty()) {
            return null;
        }
        int dot = Math.max(exceptionType.lastIndexOf('.'), exceptionType.lastIndexOf('$'));
        String simple = exceptionType.substring(dot + 1);
        FailureClassification c = BY_EXCEPTION_NAME.get(simple);
        if (c != null) {
            return c;
        }
        if (simple.startsWith("IllegalArgument")) {
            return new FailureClassification(FailureClassValues.DATA, false);
        }
        if (simple.contains("Timeout")) {
            return new FailureClassification(FailureClassValues.DEPENDENCY_TIMEOUT, true);
        }
        return null;
    }

    /**
     * Classifies from an HTTP response status code.
     *
     * @return the classification, or null for codes that are not failures
     */
    public static FailureClassification fromHttpStatus(int statusCode) {
        switch (statusCode) {
            case 401:
            case 403:
                return new FailureClassification(FailureClassValues.POLICY, false);
            case 429:
                return new FailureClassification(FailureClassValues.POLICY, true);
            case 408:
            case 504:
                return new FailureClassification(FailureClassValues.DEPENDENCY_TIMEOUT, true);
            case 400:
            case 409:
            case 422:
                return new FailureClassification(FailureClassValues.VALIDATION, false);
            case 404:
                return new FailureClassification(FailureClassValues.DATA, false);
            default:
                if (statusCode >= 500 && statusCode <= 599) {
                    return new FailureClassification(FailureClassValues.DEPENDENCY, statusCode == 502 || statusCode == 503);
                }
                return null;
        }
    }

    /**
     * Classifies from the OpenTelemetry {@code error.type} attribute: an HTTP status code, a well-known value such
     * as {@code timeout}, or an exception class name.
     *
     * @return the classification, or null when nothing matched
     */
    public static FailureClassification fromErrorType(String errorType) {
        if (errorType == null || errorType.trim().isEmpty()) {
            return null;
        }
        if (errorType.chars().allMatch(Character::isDigit) && errorType.length() <= 3) {
            return fromHttpStatus(Integer.parseInt(errorType));
        }
        switch (errorType) {
            case "timeout":
                return new FailureClassification(FailureClassValues.DEPENDENCY_TIMEOUT, true);
            case "connection_error":
            case "name_resolution_error":
            case "secure_connection_error":
            case "http_protocol_error":
                return new FailureClassification(FailureClassValues.DEPENDENCY, true);
            default:
                return fromExceptionType(errorType);
        }
    }
}
