#!/usr/bin/env python3
"""Cross-language check: telemetry written by the Java SDK, triaged by the .NET tracescribe-mcp CLI.

Usage: python3 verify_with_dotnet.py <otlp-json-file> -- <command that runs tracescribe-mcp...>

Fails unless the CLI finds the Java sample's trace, renders a digest with the inferred failure class, the semantic
failure, the decision and redacted context, and finds its logs by intent.
"""
import re
import subprocess
import sys


def run(cli: list[str], *args: str) -> str:
    out = subprocess.run(cli + list(args), capture_output=True, text=True, check=True).stdout
    print(f"--- tracescribe-mcp {' '.join(args)}\n{out}")
    return out


def expect(text: str, *needles: str) -> None:
    missing = [n for n in needles if n not in text]
    if missing:
        sys.exit(f"Missing from output: {missing}")


def main() -> int:
    sep = sys.argv.index("--")
    path, cli = sys.argv[1], sys.argv[sep + 1:]

    failures = run(cli, "failures", "--kind", "semantic", "--path", path)
    match = re.search(r"- ([0-9a-f]{32}) \|", failures)
    if not match:
        sys.exit("No failing trace found")
    expect(failures, "claim.fnol.submit (claims-api)", "likely cause: execute_tool decode_vin [dependency.timeout]")

    digest = run(cli, "digest", match.group(1), "--path", path)
    expect(digest,
           "[FAIL] claim.fnol.submit",
           "class=dependency.timeout(inferred)",  # inferred by TracescribeSpanExporter on a plain span
           "exception: java.util.concurrent.TimeoutException",
           "[WRONG] coverage.check",
           "decision: vin.fallback chose=first_vehicle_on_policy alts=[retry_decoder, ask_claimant]",
           "hint: Mismatch here usually means",
           "reporter_email=[REDACTED:email]")
    if "jane.doe" in digest:
        sys.exit("Unredacted email in the digest")

    logs = run(cli, "logs", "--intent", "claim.fnol.submit", "--path", path)
    expect(logs, "2 log records for intent=claim.fnol.submit",
           "Claim received from [REDACTED:email]", "WARN claims-api")
    print("Java -> .NET cross-language check passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
