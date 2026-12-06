package io.github.senthilsekar.tracescribe.samples;

import io.github.senthilsekar.tracescribe.Scribe;
import io.github.senthilsekar.tracescribe.ScribeOperation;
import io.github.senthilsekar.tracescribe.semconv.FailureClassValues;
import io.opentelemetry.api.logs.Logger;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;

/**
 * First notice of loss (FNOL) claim intake, the same scenario as the .NET ClaimIntake sample: an AI agent's
 * VIN-decoding tool times out, the code falls back to the first vehicle on the policy, and the coverage check then
 * silently matches the wrong vehicle. No exception reaches the caller for that last step, so error-rate alerting
 * would miss it.
 *
 * <p>The SDK is autoconfigured, as in a real service, so the Tracescribe SDK integration is picked up from the
 * classpath. Traces and logs are written as OTLP/JSON lines, which the tracescribe-mcp CLI reads:
 *
 * <pre>
 * mvn -q -pl samples/claim-intake exec:java -Dexec.args="--export /tmp/java-claim.jsonl"
 * tracescribe-mcp failures --path /tmp/java-claim.jsonl
 * </pre>
 */
public final class ClaimIntake {
    private ClaimIntake() {
    }

    /** Runs the scenario. {@code --export <file>} writes the telemetry there instead of to standard output. */
    public static void main(String[] args) throws IOException {
        PrintStream console = System.out;
        if (args.length == 2 && args[0].equals("--export")) {
            // The OTLP stdout exporters write to System.out, so point it at the file before the SDK is built.
            System.setOut(new PrintStream(new FileOutputStream(args[1]), true, StandardCharsets.UTF_8.name()));
        }

        Map<String, String> config = new HashMap<>();
        config.put("otel.service.name", "claims-api");
        config.put("otel.traces.exporter", "experimental-otlp/stdout");
        config.put("otel.logs.exporter", "experimental-otlp/stdout");
        config.put("otel.metrics.exporter", "none");
        OpenTelemetrySdk sdk = AutoConfiguredOpenTelemetrySdk.builder()
            .addPropertiesSupplier(() -> config)
            .disableShutdownHook()
            .build()
            .getOpenTelemetrySdk();
        Scribe.setOpenTelemetry(sdk);

        String traceId;
        try {
            traceId = submitClaim(sdk.getTracer("claims-assistant"), sdk.getLogsBridge().get("claims"));
        } finally {
            sdk.close(); // flushes the exporters
        }
        System.out.flush();
        System.err.println("Trace " + traceId + (args.length == 2 ? " written to " + args[1] : ""));
        if (console != System.out) {
            System.setOut(console);
        }
    }

    @SuppressWarnings("try") // the agent span scope is only entered
    private static String submitClaim(Tracer agentTracer, Logger log) {
        try (ScribeOperation submit = Scribe.operation("claim.fnol.submit")
                .expected("claim accepted with a claim number")
                .kind(SpanKind.SERVER)
                .start()) {
            submit.withContext("claim_id", "CLM-2026-004211")
                .withContext("policy_id", "PA-7781203")
                .withContext("state", "CA")
                .withContext("reporter_email", "jane.doe@example.com");
            log.logRecordBuilder().setSeverity(Severity.INFO).setBody("Claim received from jane.doe@example.com").emit();

            List<String> vehicles = Scribe.call("policy.lookup", "active policy found", op -> {
                op.withContext("policy_id", "PA-7781203");
                return Arrays.asList("1HGCM82633A004352", "5YJ3E1EA7KF317000");
            });

            // An agent framework's spans, from other instrumentation: no Tracescribe attributes. The failure class
            // is inferred from the exception by TracescribeSpanExporter.
            Span agent = agentTracer.spanBuilder("invoke_agent claims-assistant")
                .setAttribute("gen_ai.operation.name", "invoke_agent")
                .setAttribute("gen_ai.agent.name", "claims-assistant")
                .startSpan();
            try (Scope ignored = agent.makeCurrent()) {
                Span tool = agentTracer.spanBuilder("execute_tool decode_vin")
                    .setAttribute("gen_ai.operation.name", "execute_tool")
                    .setAttribute("gen_ai.tool.name", "decode_vin")
                    .startSpan();
                TimeoutException timeout = new TimeoutException("VIN decoder did not respond within 30ms");
                tool.recordException(timeout);
                tool.setStatus(StatusCode.ERROR, timeout.getMessage());
                tool.end();
                log.logRecordBuilder().setSeverity(Severity.WARN)
                    .setBody("VIN decoder timed out, using first vehicle on policy").emit();
            } finally {
                agent.end();
            }

            String vin = vehicles.get(0);
            submit.decide("vin.fallback", "first_vehicle_on_policy", Arrays.asList("retry_decoder", "ask_claimant"),
                "decoder timed out; avoid blocking claimant");

            Scribe.run("coverage.check", "collision coverage active on the reported vehicle", coverage -> {
                coverage.withContext("vin", vin)
                    .hint("Mismatch here usually means the VIN fallback picked the wrong vehicle on a multi-vehicle policy");
                coverage.mismatch("collision coverage active on " + vin + "; reported vehicle was the second car",
                    "coverage evaluated against fallback VIN, not the damaged vehicle");
            });

            submit.fail(FailureClassValues.VALIDATION, "claim held for manual review: vehicle could not be verified",
                false, null, "claim held, no claim number issued");
            return submit.span().getSpanContext().getTraceId();
        }
    }
}
