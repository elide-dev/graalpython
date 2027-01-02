"""Run the TruffleCheck JVM rules and NullAway on GraalPy after mx python-jvm."""

import argparse
from collections import Counter
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import urllib.request
import zipfile


ROOT = Path(__file__).resolve().parents[2]
PROJECT = "com.oracle.graal.python"
SRC = Path("graalpython") / PROJECT / "src"
BASELINE = Path(__file__).with_name("trufflecheck.baseline")
MX = ["mx", "--java-home=lookup:default"]
TRUFFLECHECK = (
    "https://github.com/elide-dev/trufflecheck/releases/download/v0.2.0/trufflecheck-errorprone-0.2.0.jar",
    "5a2296d8cdad363e1f19991e3805feafc4d55930696e8680218b129fa10f4787",
)
ERROR_PRONE = (
    "https://repo.maven.apache.org/maven2/com/google/errorprone/error_prone_core/2.51.0/"
    "error_prone_core-2.51.0-with-dependencies.jar",
    "9a6aee2aa413500ac9314bfb22a30b6a4992aeb1156ddfd5f8d5c3dc280f1af1",
)
NULLAWAY = (
    "https://repo.maven.apache.org/maven2/com/uber/nullaway/nullaway/0.14.4/nullaway-0.14.4.jar",
    "98c2efffc689fe6061b62da5390f6bbd53ddd88445b22d46e8946665669044ed",
)
DATAFLOW_NULLAWAY = (
    "https://repo.maven.apache.org/maven2/org/checkerframework/dataflow-nullaway/4.3.1/"
    "dataflow-nullaway-4.3.1.jar",
    "dc7b9ceddc9a68a1ffa9d66b5d62967ca3843712a671127c5a6c184f23a4f940",
)
CHECKER_QUAL = (
    "https://repo.maven.apache.org/maven2/org/checkerframework/checker-qual/4.3.1/checker-qual-4.3.1.jar",
    "66c061a19e20fb005c173169534aba7bf78e904a8a6da6fe8c6e97d277f6d347",
)
JSPECIFY = (
    "https://repo.maven.apache.org/maven2/org/jspecify/jspecify/1.0.1/jspecify-1.0.1.jar",
    "070d75f261fe4c5b8202508366715f7f2d4660f88c8ef7e6d3575e48c9683b66",
)
# These are opt-in in the v0.2.0 JVM profile.
OPT_IN = {"TruffleCallWithoutLocation", "TruffleMutableNodeField"}
WARNING = re.compile(r"^(.+\.java):(\d+): warning: \[(Truffle\w+|NullAway|JSpecify\w+)\] (.*)$")


def artifact(url, expected):
    cache = Path(os.environ.get("XDG_CACHE_HOME", Path.home() / ".cache")) / "trufflecheck"
    cache = Path(os.environ.get("TRUFFLECHECK_CACHE", cache))
    cache.mkdir(parents=True, exist_ok=True)
    path = cache / url.rsplit("/", 1)[1]
    cached = path.exists()
    if cached:
        data = path.read_bytes()
    else:
        with urllib.request.urlopen(url, timeout=90) as response:
            data = response.read()
    if hashlib.sha256(data).hexdigest() != expected:
        sys.exit(f"SHA-256 mismatch for {path}")
    if not cached:
        with tempfile.NamedTemporaryFile(dir=cache, delete=False) as f:
            f.write(data)
        os.replace(f.name, path)
    return path


def analyze():
    checker = artifact(*TRUFFLECHECK)
    with zipfile.ZipFile(checker) as jar:
        services = jar.read("META-INF/services/com.google.errorprone.bugpatterns.BugChecker")
    rules = {name.split(".")[-1] for name in services.decode().splitlines()} - OPT_IN
    if len(rules) != 36:
        sys.exit("Unexpected TruffleCheck rule set")
    # Use one severity so javac completes the scan and the baseline can classify every finding.
    plugin = " ".join([
        "-Xplugin:ErrorProne -XepDisableAllChecks",
        *(f"-Xep:{name}:WARN" for name in sorted(rules)),
        "-Xep:NullAway:WARN",
        "-Xep:JSpecifyUnrecognizedAnnotationLocation:WARN",
        "-XepOpt:NullAway:OnlyNullMarked=true",
        "-XepOpt:NullAway:JSpecifyMode=true",
        "-XepOpt:NullAway:JSpecifyJDKModels=true",
        "-XepOpt:NullAway:TreatGeneratedAsUnannotated=true",
        f"-XepOpt:Trufflecheck:language.scope={PROJECT}",
        # TruffleProcessBuilder requires the host Redirect enum for pipe and inherit modes,
        # and TruffleLanguage.Env.getGuestClock() returns GuestClock.
        "-XepOpt:Trufflecheck:hostinterop.allow+=org.graalvm.polyglot.io.ProcessHandler.Redirect,org.graalvm.polyglot.GuestClock",
        f"-XepOpt:Trufflecheck:classinit.native-image={SRC}",
    ])
    cp = os.pathsep.join([
        subprocess.check_output([*MX, "classpath", PROJECT], text=True).strip(),
        str(artifact(*JSPECIFY)),
    ])
    processors = [
        artifact(*ERROR_PRONE),
        checker,
        artifact(*NULLAWAY),
        artifact(*DATAFLOW_NULLAWAY),
        artifact(*CHECKER_QUAL),
    ]
    jdk = subprocess.check_output([*MX, "get-jdk-path", "labsjdk-ce-latest"], text=True).strip()
    files = sorted(SRC.rglob("*.java"))
    print(f"Running {len(rules)} TruffleCheck rules + NullAway on {len(files)} GraalPy sources", flush=True)
    with tempfile.TemporaryDirectory() as tmp:
        sources = Path(tmp) / "sources"
        sources.write_text("".join(f'"{file.as_posix()}"\n' for file in files))
        exports = "api file main model parser processing tree util code comp jvm".split()
        cmd = [
            Path(jdk) / "bin/javac", "-J-Xmx8g", "-J-XX:ActiveProcessorCount=8",
            "-J-Duser.language=en", "-J-Duser.country=US",
            *(f"-J--add-exports=jdk.compiler/com.sun.tools.javac.{p}=ALL-UNNAMED" for p in exports),
            *(f"-J--add-opens=jdk.compiler/com.sun.tools.javac.{p}=ALL-UNNAMED" for p in ("code", "comp")),
            "-d", tmp, "-encoding", "UTF-8", "-classpath", cp, "-proc:none",
            "-processorpath", os.pathsep.join(map(str, processors)),
            "-XDcompilePolicy=simple", "--should-stop=ifError=FLOW", "-XDshould-stop.ifNoError=FLOW",
            "-Xmaxwarns", "0", plugin, f"@{sources}",
        ]
        result = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        if result.returncode:
            sys.stderr.write(result.stdout)
            sys.exit(result.returncode)
        if "trufflecheck policy:" in result.stdout:
            sys.exit("\n".join(line for line in result.stdout.splitlines() if "trufflecheck policy:" in line))
        return result.stdout


def findings(output):
    lines = output.splitlines()
    for i, line in enumerate(lines):
        match = WARNING.match(line)
        if match:
            path, number, rule, message = match.groups()
            # Track repeated sites independently, without churn when preceding lines move.
            source = lines[i + 1].strip()
            relative = Path(path).relative_to(SRC).as_posix()
            key = f"{rule}\t{relative}\t{source}"
            yield key, f"{path}:{number}: [{rule}] {message}\n    {source}"
        elif any(tag in line for tag in ("warning: [Truffle", "warning: [NullAway]", "warning: [JSpecify")):
            sys.exit(f"Unrecognized TruffleCheck/NullAway diagnostic: {line}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--update-baseline", action="store_true", help="record current diagnostics after review")
    parser.add_argument("--report", type=Path, help="write all TruffleCheck diagnostics including existing findings")
    args = parser.parse_args()
    if args.report:
        args.report = args.report.resolve()
    os.chdir(ROOT)
    current = list(findings(analyze()))
    if not current and BASELINE.exists() and BASELINE.stat().st_size:
        sys.exit("No diagnostics found. Check the plugin and javac output before changing the baseline.")
    for rule, count in sorted(Counter(key.split("\t", 1)[0] for key, _ in current).items()):
        print(f"{count:5}  {rule}")
    if args.report:
        args.report.write_text("".join(f"{diagnostic}\n" for _, diagnostic in current))
    if args.update_baseline:
        BASELINE.write_text("".join(f"{key}\n" for key in sorted(key for key, _ in current)))
    check(current, BASELINE.read_text().splitlines())


def check(current, baseline):
    remaining = Counter(baseline)
    new = 0
    for key, diagnostic in current:
        if remaining[key]:
            remaining[key] -= 1
        else:
            print(diagnostic)
            new += 1
    stale = sum(remaining.values())
    print(f"TruffleCheck found {len(current)} diagnostics, {new} new, {stale} stale baseline entries")
    if new or stale:
        sys.exit("Review findings and run python3 ci/elide/trufflecheck.py --update-baseline after fixes.")


if __name__ == "__main__":
    main()
