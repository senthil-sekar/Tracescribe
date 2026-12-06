# Tracescribe for Java

The Java SDK for Tracescribe: the same triage-ready signals as the .NET SDK (intent, expected vs. actual outcome,
failure class, decisions and redacted business context) on top of OpenTelemetry Java. Java services emit the same
[conventions](../spec/SPEC.md), so the existing `tracescribe-mcp` server triages them with no changes.

> **Status: 0.1.0, preview.** Built from source for now; publishing to Maven Central is on the
> [roadmap](../README.md#roadmap). The conventions it emits are the stable 1.0 set.

| Artifact | Depends on | Use it for |
|---|---|---|
| `tracescribe-api` | `opentelemetry-api` | The `Scribe` API: operations, outcomes, decisions, failure inference, redaction, metrics |
| `tracescribe-sdk` | `opentelemetry-sdk` | Failure inference and redaction on spans from any instrumentation, intent on logs, SDK autoconfiguration |
| `tracescribe-semconv` | nothing | Attribute name constants, generated from [`spec/attributes.yaml`](../spec/attributes.yaml) |

Group id `io.github.senthil-sekar`, Java 11+, OpenTelemetry Java 1.67+.

## Install (from source)

```bash
cd java
mvn install -DskipTests
```

```xml
<dependency>
  <groupId>io.github.senthil-sekar</groupId>
  <artifactId>tracescribe-sdk</artifactId>   <!-- brings tracescribe-api and tracescribe-semconv -->
  <version>0.1.0-SNAPSHOT</version>
</dependency>
```

## Name your business operations

```java
import io.github.senthilsekar.tracescribe.Scribe;

String number = Scribe.call("claim.fnol.submit", "claim accepted with a claim number", op -> {
    op.withContext("claim_id", claimId);           // redacted if it looks like PII
    String n = claims.submit(request);              // a thrown exception is recorded as an inferred failure
    op.succeed("claim number " + n + " issued");
    return n;
});
```

`Scribe.call` (or `Scribe.run` for no result) records **success** when the body returns and a **failure with an
inferred class** when it throws: `SocketTimeoutException` → `dependency.timeout`, a 429 from Spring's
`WebClientResponseException` → `policy`, `ConstraintViolationException` → `validation`, and so on. The exception is
rethrown with its own type, checked exceptions included.

Inside the body, record what the code knows:

```java
op.mismatch("coverage on the first vehicle", "fallback VIN used");   // finished, but the result is wrong
op.decide("vin.fallback", "first_vehicle_on_policy",
    List.of("retry_decoder", "ask_claimant"), "decoder timed out");  // a branch that changes what happens next
op.hint("Mismatch here usually means the VIN fallback picked the wrong vehicle");
op.fail(FailureClassValues.VALIDATION, "claim held for manual review", false);
```

`mismatch` is the **semantic failure**: the span status stays OK, so error-rate alerting never sees it, but the digest
and the `tracescribe.operation.count` metric do.

More options (span kind, description, causal links, a parent context) go through the builder:

```java
Scribe.operation("claim.fnol.submit")
    .expected("claim accepted with a claim number")
    .kind(SpanKind.SERVER)
    .link(intakeSpanContext, LinkReasonValues.CAUSED_BY)
    .call(op -> submit(request));
```

### try-with-resources

`Scribe.begin` returns a `ScribeOperation` you close yourself. Java closes a try-with-resources resource **before**
its `catch` block runs, so record the outcome inside the `try`:

```java
try (ScribeOperation op = Scribe.begin("policy.lookup", "active policy found")) {
    try {
        Policy p = policies.find(id);
        op.succeed();
        return p;
    } catch (Exception e) {
        op.fail(e);
        throw e;
    }
}
```

An operation closed without an outcome is recorded as `unknown`.

## Register with OpenTelemetry

**Autoconfigured SDK** (`opentelemetry-sdk-extension-autoconfigure`, or a starter built on it): put
`tracescribe-sdk` on the classpath. That's all. It is found through `ServiceLoader`, wraps every configured span and
log exporter, and adds the log processor. Turn it off with `otel.tracescribe.enabled=false`.

**SDK built by hand:**

```java
OpenTelemetrySdk sdk = OpenTelemetrySdk.builder()
    .setTracerProvider(SdkTracerProvider.builder()
        .addSpanProcessor(BatchSpanProcessor.builder(
            TracescribeSpanExporter.wrap(OtlpGrpcSpanExporter.getDefault())).build())
        .build())
    .setLoggerProvider(SdkLoggerProvider.builder()
        .addLogRecordProcessorFirst(new TracescribeLogRecordProcessor())
        .addLogRecordProcessor(BatchLogRecordProcessor.builder(
            TracescribeLogRecordExporter.wrap(OtlpGrpcLogRecordExporter.getDefault())).build())
        .build())
    .setMeterProvider(...)
    .buildAndRegisterGlobal();
```

`Scribe` uses `GlobalOpenTelemetry` unless you call `Scribe.setOpenTelemetry(sdk)`.

What the SDK integration adds:

- **Spans from any instrumentation** (HTTP clients, JDBC, messaging, agent frameworks) that end in error get a
  `tracescribe.failure.class` inferred from their exception event, `error.type` or HTTP status code.
- **Logs** written inside an operation carry its `tracescribe.intent`, even from nested spans, so an agent can ask
  `find_logs` for every warning from `claim.fnol.submit`. Bodies and string attributes are redacted.
- `tracescribe.context.*` values set by hand are redacted too.

**OpenTelemetry Java agent:** the `Scribe` API works as is: operations, outcomes, decisions, redaction and metrics
all go through the agent. The SDK integration (inference on other spans, intent on logs) isn't packaged as an agent
extension yet; that's on the roadmap.

## Metrics

Every operation records `tracescribe.operation.count` (by intent, outcome and failure class) and
`tracescribe.operation.duration` (by intent and outcome) on the `Tracescribe` meter, whether or not its span is
sampled. Alert on `outcome.status = failure` with `failure.class = semantic` to catch wrong results.

## Redaction

`withContext` values, exception messages, log bodies and log attributes pass through `TracescribeRedaction.getDefault()`:
deny-listed keys (`email`, `ssn`, `card_number`, `password`, …) are masked entirely, and email addresses, phone
numbers, Luhn-valid card numbers and US SSNs are masked inside other values. Exception stack traces are recorded
without messages, since a standard Java stack trace repeats every message in the cause chain.

Add your own keys or replace the policy at startup:

```java
RedactionOptions options = new RedactionOptions();
options.denyKeys().add("vin");
TracescribeRedaction.setDefault(new DefaultRedactor(options));
```

It is a safety net, not a compliance control: see [SECURITY.md](../SECURITY.md).

## Try it

The [ClaimIntake sample](samples/claim-intake/src/main/java/io/github/senthilsekar/tracescribe/samples/ClaimIntake.java)
is the same scenario as the .NET one. It writes OTLP/JSON that the .NET `tracescribe-mcp` CLI reads:

```bash
cd java
mvn -q install -DskipTests
mvn -q -pl samples/claim-intake exec:java -Dexec.args="--export /tmp/java-claim.jsonl"
tracescribe-mcp failures --path /tmp/java-claim.jsonl
```

```
[FAIL] claim.fnol.submit 11ms svc=claims-api class=validation
│    decision: vin.fallback chose=first_vehicle_on_policy alts=[retry_decoder, ask_claimant] why: decoder timed out; avoid blocking claimant
│    context: claim_id=CLM-2026-004211, policy_id=PA-7781203, reporter_email=[REDACTED:email], state=CA
├─ [OK] policy.lookup 0ms
├─ [OK] invoke_agent claims-assistant 1ms gen_ai=invoke_agent
│  └─ [FAIL] execute_tool decode_vin 1ms gen_ai=execute_tool:decode_vin class=dependency.timeout(inferred)
│          exception: java.util.concurrent.TimeoutException: VIN decoder did not respond within 30ms
└─ [WRONG] coverage.check 2ms class=semantic
```

CI runs exactly this on every change: the Java sample's output goes through the .NET CLI, and the build fails if the
digest or `find_logs` result is wrong.

## Build and test

```bash
cd java
mvn verify                                   # built and tested with JDK 21; the jars target Java 11
python3 ../spec/tools/generate_java.py       # after editing spec/attributes.yaml
```
