#!/usr/bin/env python3
"""Exercise the actual NuGet artifacts, not project references.

Usage: python tests/package_smoke.py <package-directory>
Builds the ClaimIntake sample as an external NuGet consumer for .NET 8 and 10,
then runs the MCP protocol smoke test using the freshly packaged global tool.
"""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from xml.sax.saxutils import escape

DOTNET = Path(__file__).resolve().parents[1]
LIBRARIES = (
    "Tracescribe",
    "Tracescribe.SemanticConventions",
    "Tracescribe.OpenTelemetry",
    "Tracescribe.Extensions.AI",
    "Tracescribe.Generators",
    "Tracescribe.Query",
)
TOOL = "Tracescribe.Mcp"


def main():
    packages = Path(sys.argv[1]).resolve()
    props = ET.parse(DOTNET / "Directory.Build.props").getroot()
    version = props.findtext(".//VersionPrefix")
    suffix = props.findtext(".//VersionSuffix")
    if suffix:
        version += "-" + suffix
    expected = {f"{name}.{version}.nupkg" for name in (*LIBRARIES, TOOL)}
    actual = {p.name for p in packages.glob("*.nupkg")}
    if actual != expected:
        raise RuntimeError(f"Unexpected package set: missing {expected - actual}; extra {actual - expected}")

    with tempfile.TemporaryDirectory(prefix="tracescribe-consumer-") as directory:
        root = Path(directory)
        # Source mapping and a clean cache make it impossible to silently use
        # an older published Tracescribe package in place of these artifacts.
        config = root / "NuGet.Config"
        config.write_text(f"""<configuration>
  <packageSources>
    <clear />
    <add key="release" value="{escape(str(packages), {'"': '&quot;'})}" />
    <add key="nuget.org" value="https://api.nuget.org/v3/index.json" />
  </packageSources>
  <packageSourceMapping>
    <packageSource key="release">
      <package pattern="Tracescribe" />
      <package pattern="Tracescribe.*" />
    </packageSource>
    <packageSource key="nuget.org"><package pattern="*" /></packageSource>
  </packageSourceMapping>
</configuration>
""", encoding="utf-8")
        env = dict(os.environ, NUGET_PACKAGES=str(root / "cache"))

        def run(*args):
            subprocess.run(args, cwd=root, env=env, check=True)

        for source in (DOTNET / "samples" / "ClaimIntake").glob("*.cs"):
            shutil.copy2(source, root)
        refs = "\n".join(f'    <PackageReference Include="{name}" Version="[{version}]" />' for name in LIBRARIES)
        (root / "Consumer.csproj").write_text(f"""<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup>
    <OutputType>Exe</OutputType>
    <TargetFrameworks>net8.0;net10.0</TargetFrameworks>
    <Nullable>enable</Nullable>
    <ImplicitUsings>enable</ImplicitUsings>
    <TreatWarningsAsErrors>true</TreatWarningsAsErrors>
    <NuGetAudit>true</NuGetAudit>
    <NuGetAuditMode>all</NuGetAuditMode>
    <NuGetAuditLevel>low</NuGetAuditLevel>
  </PropertyGroup>
  <ItemGroup>
{refs}
  </ItemGroup>
</Project>
""", encoding="utf-8")
        run("dotnet", "restore", "--configfile", str(config))
        run("dotnet", "build", "-c", "Release", "--no-restore")
        for framework in ("net8.0", "net10.0"):
            run("dotnet", "run", "-c", "Release", "-f", framework, "--no-build", "--", "--export",
                str(root / f"{framework}.json"))
        tool_path = root / "tool"
        run("dotnet", "tool", "install", TOOL, "--version", version, "--tool-path", str(tool_path),
            "--configfile", str(config))
        tool = tool_path / ("tracescribe-mcp.exe" if os.name == "nt" else "tracescribe-mcp")
        for framework in ("net8.0", "net10.0"):
            run(sys.executable, str(DOTNET / "tests" / "mcp_smoke.py"), str(root / f"{framework}.json"),
                "--", str(tool))
    print(f"Package consumer smoke test passed for all seven {version} packages.")


if __name__ == "__main__":
    main()
